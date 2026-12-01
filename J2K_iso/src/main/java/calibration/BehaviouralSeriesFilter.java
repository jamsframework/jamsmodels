/*
 * BehaviouralSeriesFilter.java
 * Part of the J2K-iso component library (Mataura round 2, 22 Nov 2026).
 */
package calibration;

import jams.data.*;
import jams.model.*;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Keeps the OPTAS time series of behavioural runs only.
 *
 * Place this component directly after the optimizer context, at the top level of the
 * model. When the optimizer has finished, OPTAS has written scalar_*.dat (every run's
 * parameters and efficiencies) and timeseries_*.dat (every run's daily series). In
 * cleanup() this component reads the scalar file, decides per run whether it is
 * behavioural, and rewrites each timeseries file of this model run so that only the
 * behavioural runs' blocks remain. The scalar file is not changed, so a Monte Carlo
 * sensitivity analysis still has every run.
 *
 * A run is behavioural when, for every group g, the mean raw efficiency of the columns
 * in g is at least minRaw[g]. Columns are OPTAS normalized efficiencies (0 best,
 * raw = 1 - normalized), e.g. J2K___EfficienciesCal_GoreHB_kge_prime_normalized.
 *
 * In the parallel worker copies the output folder holds no scalar/timeseries files, so
 * the component does nothing there.
 */
@JAMSComponentDescription(
        title = "BehaviouralSeriesFilter",
        author = "Andrew Watson",
        description = "After an OPTAS run, removes the time series of non-behavioural runs from "
        + "timeseries_*.dat (threshold on the mean raw efficiency of groups of scalar columns); "
        + "the scalar file keeps every run",
        date = "2026-11-22",
        version = "1.0_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version")
})
public class BehaviouralSeriesFilter extends JAMSComponent {

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Scalar-file columns (normalized efficiencies), separated by ;")
    public Attribute.String columns;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Group number of each column (1-based), separated by ;")
    public Attribute.String groups;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Minimum mean raw efficiency (1 - normalized) per group, separated by ;")
    public Attribute.String minRaw;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Do nothing if false", defaultValue = "true")
    public Attribute.Boolean enabled;

    private long started;

    @Override
    public void init() {
        started = System.currentTimeMillis() - 60_000L;
    }

    @Override
    public void run() {
    }

    @Override
    public void cleanup() {
        if (enabled != null && !enabled.getValue()) {
            return;
        }
        File dir = getModel().getWorkspace().getOutputDataDirectory();
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) {
            return;
        }
        File scalar = null;
        List<File> series = new ArrayList<>();
        for (File f : files) {
            if (f.lastModified() < started) {
                continue;
            }
            String n = f.getName();
            if (n.startsWith("scalar_") && n.endsWith(".dat")
                    && (scalar == null || f.length() > scalar.length())) {
                scalar = f;
            } else if (n.startsWith("timeseries_") && n.endsWith(".dat")) {
                series.add(f);
            }
        }
        if (scalar == null || series.isEmpty()) {
            return;                                    // parallel worker copy, or no series written
        }
        try {
            Set<String> keep = behaviouralIds(scalar);
            StringBuilder log = new StringBuilder();
            log.append(String.format(Locale.ROOT, "%s: %d behavioural runs (%s)%n",
                    scalar.getName(), keep.size(), describe()));
            for (File f : series) {
                int[] kept = filter(f, keep);
                log.append(String.format(Locale.ROOT, "%s: kept %d of %d runs%n", f.getName(), kept[0], kept[1]));
            }
            Files.write(new File(dir, "behavioural_filter.log").toPath(),
                    log.toString().getBytes(Charset.forName("ISO-8859-1")));
            getModel().getRuntime().println(log.toString());
        } catch (IOException e) {
            getModel().getRuntime().sendErrorMsg(getInstanceName() + ": " + e.getMessage());
        }
    }

    private String describe() {
        return "columns " + columns.getValue() + " | groups " + groups.getValue() + " | minRaw " + minRaw.getValue();
    }

    private static String[] split(String s) {
        List<String> out = new ArrayList<>();
        for (String x : s.split(";")) {
            if (!x.trim().isEmpty()) {
                out.add(x.trim());
            }
        }
        return out.toArray(new String[0]);
    }

    /** IDs (first column of the scalar file) of the behavioural runs. */
    private Set<String> behaviouralIds(File scalar) throws IOException {
        String[] cols = split(columns.getValue());
        String[] grp = split(groups.getValue());
        String[] mins = split(minRaw.getValue());
        if (cols.length != grp.length) {
            throw new IOException("columns and groups differ in length");
        }
        int nGroups = mins.length;
        double[] min = new double[nGroups];
        for (int g = 0; g < nGroups; g++) {
            min[g] = Double.parseDouble(mins[g]);
        }
        Set<String> keep = new HashSet<>();
        try (BufferedReader r = Files.newBufferedReader(scalar.toPath(), Charset.forName("ISO-8859-1"))) {
            String line;
            String[] header = null;
            int[] idx = new int[cols.length];
            while ((line = r.readLine()) != null) {
                if (line.startsWith("@attributes")) {
                    header = r.readLine().split("\t");
                    for (int i = 0; i < cols.length; i++) {
                        idx[i] = -1;
                        for (int j = 0; j < header.length; j++) {
                            if (header[j].trim().equals(cols[i])) {
                                idx[i] = j;
                            }
                        }
                        if (idx[i] < 0) {
                            throw new IOException("column " + cols[i] + " not in " + scalar.getName());
                        }
                    }
                    continue;
                }
                if (header == null || line.isEmpty() || !Character.isDigit(line.charAt(0))) {
                    continue;
                }
                String[] v = line.split("\t");
                double[] sum = new double[nGroups];
                int[] n = new int[nGroups];
                boolean ok = true;
                for (int i = 0; i < cols.length && ok; i++) {
                    int g = Integer.parseInt(grp[i]) - 1;
                    double x = idx[i] < v.length ? Double.parseDouble(v[idx[i]]) : Double.NaN;
                    if (Double.isNaN(x) || Double.isInfinite(x) || x > 1e300) {
                        ok = false;                    // a failed run is never behavioural
                    }
                    sum[g] += 1.0 - x;
                    n[g]++;
                }
                for (int g = 0; g < nGroups && ok; g++) {
                    ok = n[g] > 0 && sum[g] / n[g] >= min[g];
                }
                if (ok) {
                    keep.add(v[0].trim());
                }
            }
        }
        return keep;
    }

    /** Rewrites one OPTAS timeseries file keeping only the blocks of the given runs. */
    private static int[] filter(File f, Set<String> keep) throws IOException {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        int kept = 0, total = 0;
        Charset cs = Charset.forName("ISO-8859-1");
        try (BufferedReader r = Files.newBufferedReader(f.toPath(), cs);
             BufferedWriter w = Files.newBufferedWriter(tmp.toPath(), cs)) {
            String line;
            boolean inData = false, write = true;
            while ((line = r.readLine()) != null) {
                if (!inData) {
                    w.write(line);
                    w.newLine();
                    if (line.startsWith("@data")) {
                        inData = true;
                    }
                    continue;
                }
                int tab = line.indexOf('\t');
                if (tab > 0 && !line.startsWith("@") && !Character.isDigit(line.charAt(0))) {
                    // block header, e.g. "sampler<TAB>17"
                    total++;
                    write = keep.contains(line.substring(tab + 1).trim());
                    if (write) {
                        kept++;
                    }
                }
                if (write) {
                    w.write(line);
                    w.newLine();
                }
            }
        }
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return new int[]{kept, total};
    }
}
