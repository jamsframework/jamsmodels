package Reservoirs;

import jams.data.*;
import jams.model.*;
import jams.tools.FileTools;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One reservoir per reach, placed in the reach loop before the reach routing.
 *
 * All river inflow of a dam reach (inRD1, inRD2, inRG1, inRG2) enters the dam.
 * Open-water evaporation, release and spill are taken from storage, and
 * release + spill are written back to inRD1..inRG2 in the inflow proportions,
 * and to damOutflow. In the model it sits in the dam branch of a
 * DoubleConditionalContext on dam_capacity (as in the Eerste model): the
 * normal branch runs J2KProcessReachRouting, the dam branch runs this
 * component followed by ManagedDam with releaseVol = damOutflow. Reaches with
 * damCapacity 0 are untouched.
 *
 *   E = potET [mm] * facET * area [m2]            (L)
 *   P = lakeRain [mm] * area [m2]                 (L, rain on the lake, 1.4_0)
 *   area = minArea + (maxArea - minArea) * S / capacity
 *
 * releaseMode
 *   rule      R = minRelease + (maxRelease - minRelease) * S / capacity when
 *             S > damReleaseAdapt * capacity, otherwise 0 (same as Dam_Outflow).
 *   observed  storage is forced to the observed series. Total outflow comes
 *             from the water balance S_obs(t-1) + inflow - E - S_obs(t), the
 *             observed spill is taken out of it and the remainder is the
 *             reconstructed release. When the balance is negative (simulated
 *             inflow too low) release and spill are 0 and the deficit is
 *             written to storageError. Reaches or days without observations
 *             fall back to the rule. With trainingOutputFile set, one row per
 *             dam reach and day is written for the GP (step 04/05 in
 *             JAMS_WASA/reservoir_ML).
 *   gp        R = gpWeight * capacity * GP(features), the GP built at init from
 *             gpModelFile; gpWeight only for capacity >= gpWeightMinCapacity, 1 below.
 *             The GP comes from
 *             gpModelFile (written by 05_fit_release_gp.py). Falls back to the
 *             rule for reaches outside the GP's training dams if
 *             gpOnlyTrainedDams is true.
 *
 * A negative obsDraft is a transfer into the dam (tunnel water, pumped
 * supplement), added to storage before the release, not scaled by draftFactor
 * (1.3_0; earlier versions ignored negative values).
 * Draft (obsDraft x draftFactor, WR2012 irrigation + town/industry) leaves
 * storage after evaporation and before release, and is not returned to the
 * river. In observed mode it is taken out of the reconstructed outflow first.
 * Spill in rule and gp modes is storage above capacity.
 * Level is h0 + (S/a)^(1/b) from stageStorageFile (03_fit_stage_storage.py).
 */
@JAMSComponentDescription(
        title = "DamManaged",
        author = "Andrew Watson",
        description = "Reach reservoir with inflow capture, area-scaled open-water evaporation, "
        + "rule, observation-forced or Gaussian-process release, and spill",
        date = "2026-10-05",
        version = "1.4_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version"),
    @VersionComments.Entry(version = "1.1_0", comment = "observed draft (obsDraft) taken from storage"),
    @VersionComments.Entry(version = "1.2_0", comment = "gpWeightMinCapacity: weight only on large dams"),
    @VersionComments.Entry(version = "1.3_0", comment = "negative obsDraft = transfer into the dam"),
    @VersionComments.Entry(version = "1.4_0", comment = "rain on the lake surface (lakeRain, damRain)")
})
public class DamManaged extends JAMSComponent {

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Current model time")
    public Attribute.Calendar time;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Reach ID")
    public Attribute.Double id;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Dam capacity", unit = "L")
    public Attribute.Double damCapacity;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Surface area at dead storage", unit = "m2")
    public Attribute.Double minArea;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Surface area at full supply", unit = "m2")
    public Attribute.Double maxArea;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Release when empty (rule mode)", unit = "L")
    public Attribute.Double minRelease;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Release when full (rule mode)", unit = "L")
    public Attribute.Double maxRelease;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Storage fraction of capacity below which the rule releases nothing", defaultValue = "0.1")
    public Attribute.Double damReleaseAdapt;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Potential ET, catchment mean (TimeLoop potET, area-divided)", unit = "mm")
    public Attribute.Double potET;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Open-water factor on potET", defaultValue = "1.0")
    public Attribute.Double facET;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Rain on the lake surface, catchment mean (TimeLoop precip, area-weighted); 0 or "
            + "unlinked = no rain on the lake (versions before 1.4_0)", unit = "mm", defaultValue = "0")
    public Attribute.Double lakeRain;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Rain on the lake surface added to storage (optional output)", unit = "L", defaultValue = "0")
    public Attribute.Double damRain;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Observed storage, -9999 if missing", unit = "L", defaultValue = "-9999")
    public Attribute.Double obsStorage;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Observed spill volume of the day, -9999 if missing", unit = "L", defaultValue = "-9999")
    public Attribute.Double obsSpill;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Observed draft of the day (irrigation, town and industry abstraction by canal or "
            + "pipeline), taken from storage and not returned to the river; negative = transfer into the dam (not "
            + "scaled by draftFactor), -9999 if missing", unit = "L",
            defaultValue = "-9999")
    public Attribute.Double obsDraft;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Factor on obsDraft", defaultValue = "1.0")
    public Attribute.Double draftFactor;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Storage fraction used when a dam starts without an observation", defaultValue = "0.5")
    public Attribute.Double initFraction;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "rule, observed or gp", defaultValue = "rule")
    public Attribute.String releaseMode;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "CSV reach_id,station,a,b,h0,fsc_L,h_min,h_max (workspace relative)", defaultValue = "")
    public Attribute.String stageStorageFile;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "observed mode: training rows written here (workspace relative), empty = none",
            defaultValue = "")
    public Attribute.String trainingOutputFile;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "gp mode: model file from 05_fit_release_gp.py (workspace relative)", defaultValue = "")
    public Attribute.String gpModelFile;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "gp mode: use the rule for reaches that were not in the GP training set",
            defaultValue = "true")
    public Attribute.Boolean gpOnlyTrainedDams;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "gp mode: global scalar on the GP release, release = gpWeight * capacity * GP(x). "
            + "Same role as correctionWeight (isoMLWeight) in the Eerste IsoMLBiasCorrection; intended for "
            + "the outer optimizer (damMLWeight, 0-1.5)", defaultValue = "1.0")
    public Attribute.Double gpWeight;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "gp mode: gpWeight applies only to dams with at least this capacity; smaller dams "
            + "take the GP release unscaled (weight 1). 0 = every dam", unit = "L", defaultValue = "0")
    public Attribute.Double gpWeightMinCapacity;

    // Daily dam series for calibration (simulated and observed storage and level),
    // written straight to TimeLoop attributes. DoubleSetters reading these reach
    // attributes from outside the dam branch saw 0 or stale values, so the
    // component that owns them writes them out itself.
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Observed level, -9999 if missing", unit = "m", defaultValue = "-9999")
    public Attribute.Double obsLevel;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Reach IDs of the series outputs, in order, separated by ';' (empty = none)",
            defaultValue = "")
    public Attribute.String seriesIDs;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Simulated storage per seriesIDs entry (TimeLoop attributes)", unit = "L")
    public Attribute.Double[] seriesSimStorage;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Observed storage per seriesIDs entry, -9999 if missing", unit = "L")
    public Attribute.Double[] seriesObsStorage;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Simulated level per seriesIDs entry, -9999 without a stage curve", unit = "m")
    public Attribute.Double[] seriesSimLevel;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Observed level per seriesIDs entry, -9999 if missing", unit = "m")
    public Attribute.Double[] seriesObsLevel;

    private Map<Long, Integer> seriesIndex = new HashMap<>();

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RD1", unit = "L")
    public Attribute.Double inRD1;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RD2", unit = "L")
    public Attribute.Double inRD2;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RG1", unit = "L")
    public Attribute.Double inRG1;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RG2", unit = "L")
    public Attribute.Double inRG2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Dam storage", unit = "L")
    public Attribute.Double damStorage;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Inflow into the dam", unit = "L")
    public Attribute.Double damInflow;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Open-water evaporation", unit = "L")
    public Attribute.Double damET;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Surface area", unit = "m2")
    public Attribute.Double damArea;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Release", unit = "L")
    public Attribute.Double damRelease;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Spill", unit = "L")
    public Attribute.Double damSpill;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Draft taken from storage, leaves the river system; negative = transfer into the dam", unit = "L")
    public Attribute.Double damDraft;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Release + spill of the day, the releaseVol of the ManagedDam routing in the dam branch", unit = "L")
    public Attribute.Double damOutflow;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Water level from the stage-storage curve, -9999 without a curve", unit = "m")
    public Attribute.Double damLevel;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "observed mode: inflow deficit when the balance is negative", unit = "L")
    public Attribute.Double storageError;

    static final double MISSING = -9999;
    static final String[] FEATURES = {"sfrac", "level_rel", "potet", "potet30", "doy_sin", "doy_cos", "logcap", "inflow7_frac", "regime"};

    // Serializable: OPTAS clones the initialised model for every parallel job by serialising it
    private static class Stage implements java.io.Serializable {
        double a, b, h0, hMin, hMax;
    }

    private static class State implements java.io.Serializable {
        double prevObs = MISSING;
        boolean started = false;
        double[] inflowBuf = new double[7];
        int inflowN = 0;
    }

    private Map<Long, Stage> stage;
    private Map<Long, State> state;
    private transient PrintWriter training;   // observed mode only; not serialisable

    // catchment potET is the same for all reaches: one 30-day buffer, advanced once per day
    private double[] potBuf = new double[30];
    private int potN = 0;
    private long potDay = Long.MIN_VALUE;

    // GP
    private String[] gpFeatures;
    private int[] gpFeatureIdx;
    private double[] gpCenter, gpScale, gpLen;
    private double gpSf2, gpMean;
    // "sqrt": the GP was fitted to sqrt(release fraction), so its prediction is squared
    private String gpTransform = "none";
    private double[][] gpX;
    private double[] gpAlpha;
    private java.util.Set<Long> gpDams = new java.util.HashSet<>();
    // per-dam release regime: log10 of the mean training release fraction
    private Map<Long, Double> gpRegime = new HashMap<>();

    private String abs(String f) {
        return FileTools.createAbsoluteFileName(getModel().getWorkspaceDirectory().getAbsolutePath(), f);
    }

    @Override
    public void init() {
        stage = new HashMap<>();
        seriesIndex = new HashMap<>();
        String sid = seriesIDs == null ? null : seriesIDs.getValue();
        if (sid != null && !sid.trim().isEmpty()) {
            String[] t = sid.split(";");
            for (int i = 0; i < t.length; i++) {
                if (!t[i].trim().isEmpty()) {
                    seriesIndex.put(Math.round(Double.parseDouble(t[i].trim())), i);
                }
            }
        }
        state = new HashMap<>();
        potN = 0;
        potDay = Long.MIN_VALUE;
        try {
            String sf = stageStorageFile.getValue();
            if (sf != null && !sf.trim().isEmpty()) {
                readStage(abs(sf.trim()));
            }
            String tf = trainingOutputFile.getValue();
            if ("observed".equals(releaseMode.getValue()) && tf != null && !tf.trim().isEmpty()) {
                training = new PrintWriter(new FileWriter(abs(tf.trim())));
                training.println("date,reach_id,capacity_L,obs_storage_prev_L,obs_storage_L,inflow_L,potet_mm,"
                        + "area_m2,evap_L,obs_spill_L,total_out_L,release_L,storage_error_L,level_m,"
                        + "sfrac,level_rel,potet30,doy_sin,doy_cos,logcap,inflow7_frac");
            }
            if ("gp".equals(releaseMode.getValue())) {
                readGp(abs(gpModelFile.getValue().trim()));
            }
        } catch (IOException e) {
            getModel().getRuntime().sendHalt("DamManaged: " + e.getMessage());
        }
    }

    private void readStage(String path) throws IOException {
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String[] head = r.readLine().split(",");
            Map<String, Integer> c = new HashMap<>();
            for (int i = 0; i < head.length; i++) {
                c.put(head[i].trim(), i);
            }
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) {
                    continue;
                }
                String[] t = line.split(",");
                Stage s = new Stage();
                s.a = Double.parseDouble(t[c.get("a")]);
                s.b = Double.parseDouble(t[c.get("b")]);
                s.h0 = Double.parseDouble(t[c.get("h0")]);
                s.hMin = Double.parseDouble(t[c.get("h_min")]);
                s.hMax = Double.parseDouble(t[c.get("h_max")]);
                stage.put(Math.round(Double.parseDouble(t[c.get("reach_id")])), s);
            }
        }
    }

    /**
     * Format (05_fit_release_gp.py):
     *   features  name1,name2,...
     *   center    c1,c2,...
     *   scale     s1,s2,...
     *   loglen    log l1,...      sklearn RBF length scales
     *   logsf2    value           log signal variance
     *   lognoise  value           log noise variance
     *   mean      value           constant mean of the target (release / capacity)
     *   transform none|sqrt       optional; sqrt = target was sqrt(release / capacity)
     *   dams      id1,id2,...
     *   regime    id1:value,id2:value,...   per-dam log10 mean release fraction (optional)
     *   @data
     *   x1,...,xd,y               standardised features, raw target
     */
    private void readGp(String path) throws IOException {
        Map<String, String> head = new HashMap<>();
        List<double[]> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String line;
            boolean data = false;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.equals("@data")) {
                    data = true;
                    continue;
                }
                if (data) {
                    String[] t = line.split(",");
                    double[] v = new double[t.length];
                    for (int i = 0; i < t.length; i++) {
                        v[i] = Double.parseDouble(t[i]);
                    }
                    rows.add(v);
                } else {
                    String[] kv = line.split("\\s+", 2);
                    head.put(kv[0], kv.length > 1 ? kv[1].trim() : "");
                }
            }
        }
        gpFeatures = head.get("features").split(",");
        int d = gpFeatures.length;
        gpFeatureIdx = new int[d];
        for (int j = 0; j < d; j++) {
            gpFeatureIdx[j] = -1;
            for (int k = 0; k < FEATURES.length; k++) {
                if (FEATURES[k].equals(gpFeatures[j].trim())) {
                    gpFeatureIdx[j] = k;
                }
            }
            if (gpFeatureIdx[j] < 0) {
                throw new IOException("unknown GP feature " + gpFeatures[j]);
            }
        }
        gpCenter = parse(head.get("center"));
        gpScale = parse(head.get("scale"));
        double[] logLen = parse(head.get("loglen"));
        gpLen = new double[d];
        for (int j = 0; j < d; j++) {
            gpLen[j] = Math.exp(logLen[j]);
        }
        gpSf2 = Math.exp(Double.parseDouble(head.get("logsf2")));
        double noise = Math.exp(Double.parseDouble(head.get("lognoise")));
        gpMean = Double.parseDouble(head.get("mean"));
        gpTransform = head.getOrDefault("transform", "none").trim();
        if (!gpTransform.equals("none") && !gpTransform.equals("sqrt")) {
            throw new IOException("unknown GP transform " + gpTransform);
        }
        for (double v : parse(head.get("dams"))) {
            gpDams.add(Math.round(v));
        }
        if (head.containsKey("regime")) {
            for (String kv : head.get("regime").split(",")) {
                String[] t = kv.split(":");
                gpRegime.put(Math.round(Double.parseDouble(t[0].trim())), Double.parseDouble(t[1].trim()));
            }
        }

        int n = rows.size();
        gpX = new double[n][d];
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(rows.get(i), 0, gpX[i], 0, d);
            y[i] = rows.get(i)[d] - gpMean;
        }
        double[][] K = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j <= i; j++) {
                K[i][j] = kernel(gpX[i], gpX[j]);
                K[j][i] = K[i][j];
            }
            K[i][i] += noise;
        }
        double[][] L = cholesky(K);
        gpAlpha = solveCholesky(L, y);
        getModel().getRuntime().println("DamManaged: GP built from " + n + " rows, "
                + d + " features, " + gpDams.size() + " dams");
    }

    private static double[] parse(String s) {
        String[] t = s.split(",");
        double[] v = new double[t.length];
        for (int i = 0; i < t.length; i++) {
            v[i] = Double.parseDouble(t[i].trim());
        }
        return v;
    }

    private double kernel(double[] a, double[] b) {
        double s = 0;
        for (int j = 0; j < a.length; j++) {
            double z = (a[j] - b[j]) / gpLen[j];
            s += z * z;
        }
        return gpSf2 * Math.exp(-0.5 * s);
    }

    private static double[][] cholesky(double[][] A) throws IOException {
        int n = A.length;
        double[][] L = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j <= i; j++) {
                double s = A[i][j];
                for (int k = 0; k < j; k++) {
                    s -= L[i][k] * L[j][k];
                }
                if (i == j) {
                    if (s <= 0) {
                        throw new IOException("GP kernel matrix not positive definite at row " + i);
                    }
                    L[i][i] = Math.sqrt(s);
                } else {
                    L[i][j] = s / L[j][j];
                }
            }
        }
        return L;
    }

    private static double[] solveCholesky(double[][] L, double[] y) {
        int n = y.length;
        double[] z = new double[n];
        for (int i = 0; i < n; i++) {
            double s = y[i];
            for (int k = 0; k < i; k++) {
                s -= L[i][k] * z[k];
            }
            z[i] = s / L[i][i];
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = z[i];
            for (int k = i + 1; k < n; k++) {
                s -= L[k][i] * x[k];
            }
            x[i] = s / L[i][i];
        }
        return x;
    }

    private double gpPredict(double[] all) {
        int d = gpFeatureIdx.length;
        double[] x = new double[d];
        for (int j = 0; j < d; j++) {
            x[j] = (all[gpFeatureIdx[j]] - gpCenter[j]) / gpScale[j];
        }
        double m = gpMean;
        for (int i = 0; i < gpX.length; i++) {
            m += kernel(x, gpX[i]) * gpAlpha[i];
        }
        return m;
    }

    /** NaN when a feature the GP uses is undefined for this reach (e.g. no regime). */
    private double gpPredictGuard(double[] all) {
        for (int k : gpFeatureIdx) {
            if (Double.isNaN(all[k]) || all[k] == MISSING) {
                return Double.NaN;
            }
        }
        return 0;
    }

    private double level(long rid, double S) {
        Stage s = stage.get(rid);
        if (s == null) {
            return MISSING;
        }
        if (S <= 0) {
            return s.h0;   // empty dam sits at the dead-storage level
        }
        double h = s.h0 + Math.pow(S / s.a, 1.0 / s.b);
        return Math.max(s.h0, Math.min(h, s.hMax + 1.0));
    }

    private double levelRel(long rid, double h) {
        Stage s = stage.get(rid);
        if (s == null || h == MISSING) {
            return MISSING;
        }
        double r = (h - s.hMin) / (s.hMax - s.hMin);
        return Math.max(-0.5, Math.min(1.5, r));
    }

    private void advancePotET() {
        long day = time.getTimeInMillis() / 86400000L;
        if (day != potDay) {
            potBuf[potN % potBuf.length] = potET.getValue();
            potN++;
            potDay = day;
        }
    }

    private double potET30() {
        int n = Math.min(potN, potBuf.length);
        double s = 0;
        for (int i = 0; i < n; i++) {
            s += potBuf[i];
        }
        return n > 0 ? s / n : potET.getValue();
    }

    @Override
    public void run() {
        advancePotET();
        double cap = damCapacity.getValue();
        if (cap <= 0) {
            damInflow.setValue(0);
            damET.setValue(0);
            damArea.setValue(0);
            damRelease.setValue(0);
            damSpill.setValue(0);
            setDraft(0);
            damOutflow.setValue(0);
            damLevel.setValue(MISSING);
            storageError.setValue(0);
            if (damRain != null) {
                damRain.setValue(0);
            }
            return;
        }
        long rid = Math.round(id.getValue());
        State st = state.computeIfAbsent(rid, k -> new State());
        double obsNow = obsStorage.getValue();
        boolean obsValid = Double.isFinite(obsNow) && obsNow != MISSING && obsNow >= 0;

        double rd1 = inRD1.getValue(), rd2 = inRD2.getValue(), rg1 = inRG1.getValue(), rg2 = inRG2.getValue();
        double inflow = rd1 + rd2 + rg1 + rg2;

        double S = damStorage.getValue();
        if (!st.started) {
            S = obsValid ? obsNow : initFraction.getValue() * cap;
            st.started = true;
        }
        String mode = releaseMode.getValue();
        boolean forced = "observed".equals(mode) && obsValid && st.prevObs != MISSING;
        if (forced) {
            S = st.prevObs;
        }

        st.inflowBuf[st.inflowN % 7] = inflow;
        st.inflowN++;
        double inflow7 = 0;
        int n7 = Math.min(st.inflowN, 7);
        for (int i = 0; i < n7; i++) {
            inflow7 += st.inflowBuf[i];
        }
        inflow7 /= n7;

        S += inflow;
        double frac = Math.max(0, Math.min(1, S / cap));
        double area = minArea.getValue() + (maxArea.getValue() - minArea.getValue()) * frac;
        // rain on the lake (1.4_0): mm x m2 = L, added before evaporation
        double rainVol = (lakeRain == null) ? 0 : Math.max(0, lakeRain.getValue()) * area;
        if (!Double.isFinite(rainVol)) {
            rainVol = 0;
        }
        S += rainVol;
        if (damRain != null) {
            damRain.setValue(rainVol);
        }
        double evap = Math.min(S, Math.max(0, potET.getValue()) * facET.getValue() * area);
        S -= evap;

        double hNow = level(rid, S);
        int doy = time.get(Attribute.Calendar.DAY_OF_YEAR);
        double[] feat = new double[FEATURES.length];
        feat[0] = S / cap;
        feat[1] = levelRel(rid, hNow);
        feat[2] = potET.getValue();
        feat[3] = potET30();
        feat[4] = Math.sin(2 * Math.PI * doy / 365.25);
        feat[5] = Math.cos(2 * Math.PI * doy / 365.25);
        feat[6] = Math.log10(cap);
        feat[7] = inflow7 / cap;
        feat[8] = gpRegime.getOrDefault(rid, Double.NaN);

        double draftWanted = 0, transferIn = 0;
        if (obsDraft != null) {
            double dr = obsDraft.getValue();
            if (Double.isFinite(dr) && dr != MISSING && dr > 0) {
                draftWanted = dr * (draftFactor == null ? 1.0 : draftFactor.getValue());
            } else if (Double.isFinite(dr) && dr != MISSING && dr < 0) {
                transferIn = -dr;
            }
        }

        double release, spill, draft, err = 0;
        if (forced) {
            // the observed storage change holds the draft too: take it out first
            double out = S + transferIn - obsNow;
            draft = Math.max(0, Math.min(out, draftWanted));
            out -= draft;
            double sp = obsSpill.getValue();
            sp = (!Double.isFinite(sp) || sp == MISSING || sp < 0) ? 0 : sp;
            if (out >= sp) {
                spill = sp;
                release = out - sp;
            } else if (out >= 0) {
                spill = out;
                release = 0;
            } else {
                spill = 0;
                release = 0;
                err = -out;
            }
            if (training != null) {
                training.printf(java.util.Locale.ROOT,
                        "%tF,%d,%.6g,%.6g,%.6g,%.6g,%.4f,%.6g,%.6g,%.6g,%.6g,%.6g,%.6g,%.4f,%.5f,%.5f,%.4f,%.5f,%.5f,%.4f,%.6g%n",
                        time.getTime(), rid, cap, st.prevObs, obsNow, inflow, potET.getValue(), area, evap,
                        obsSpill.getValue(), out, release, err, hNow, feat[0], feat[1], feat[3], feat[4],
                        feat[5], feat[6], feat[7]);
            }
            S = obsNow;
        } else {
            // draft before release: the GP was fitted to river release with the draft removed
            S += transferIn;
            draft = Math.min(S, draftWanted);
            S -= draft;
            boolean useGp = "gp".equals(mode) && (!gpOnlyTrainedDams.getValue() || gpDams.contains(rid));
            if (useGp && Double.isNaN(gpPredictGuard(feat))) {
                if (gpDams.contains(rid)) {
                    // a dam the GP was trained on must have every covariate
                    getModel().getRuntime().sendHalt("DamManaged: GP covariate undefined for trained dam "
                            + rid + " (check the regime line in gpModelFile and the stage-storage curve)");
                }
                useGp = false;
            }
            if (useGp) {
                double m = Math.max(0, gpPredict(feat));
                if (gpTransform.equals("sqrt")) {
                    m = m * m;
                }
                double minCap = gpWeightMinCapacity == null ? 0 : gpWeightMinCapacity.getValue();
                double w = cap >= minCap ? gpWeight.getValue() : 1.0;
                release = w * m * cap;
            } else if (S > damReleaseAdapt.getValue() * cap) {
                release = minRelease.getValue() + (maxRelease.getValue() - minRelease.getValue()) * S / cap;
            } else {
                release = 0;
            }
            release = Math.max(0, Math.min(release, S));
            S -= release;
            spill = Math.max(0, S - cap);
            S -= spill;
        }
        if (obsValid) {
            st.prevObs = obsNow;
        } else {
            st.prevObs = MISSING;
        }

        // release and spill go back to the river in the inflow proportions
        double out = release + spill;
        if (inflow > 0) {
            inRD1.setValue(out * rd1 / inflow);
            inRD2.setValue(out * rd2 / inflow);
            inRG1.setValue(out * rg1 / inflow);
            inRG2.setValue(out * rg2 / inflow);
        } else {
            inRD1.setValue(0);
            inRD2.setValue(0);
            inRG1.setValue(0);
            inRG2.setValue(out);
        }

        damStorage.setValue(S);
        damInflow.setValue(inflow);
        damET.setValue(evap);
        damArea.setValue(area);
        damRelease.setValue(release);
        damSpill.setValue(spill);
        setDraft(draft - transferIn);
        damOutflow.setValue(out);
        damLevel.setValue(level(rid, S));
        storageError.setValue(err);

        Integer k = seriesIndex.get(rid);
        if (k != null) {
            double ol = obsLevel.getValue();
            setSeries(seriesSimStorage, k, S);
            setSeries(seriesObsStorage, k, obsValid ? obsNow : MISSING);
            setSeries(seriesSimLevel, k, level(rid, S));
            setSeries(seriesObsLevel, k, (Double.isFinite(ol) && ol != MISSING) ? ol : MISSING);
        }
    }

    private void setDraft(double v) {
        if (damDraft != null) {
            damDraft.setValue(v);
        }
    }

    private static void setSeries(Attribute.Double[] a, int k, double v) {
        if (a != null && k < a.length && a[k] != null) {
            a[k].setValue(v);
        }
    }

    @Override
    public void cleanup() {
        if (training != null) {
            training.close();
            training = null;
        }
    }
}
