package Reservoirs;

import jams.data.*;
import jams.model.*;
import jams.tools.FileTools;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Channel transmission loss ("deep sink"): water lost through the riverbed of a reach
 * to deep groundwater that does not return to the river network.
 *
 *   potential loss [L/day] = rate [mm/day] * length [m] * width [m]      (1 mm on 1 m2 = 1 L)
 *   loss = min(potential loss, reach inflow)
 *
 * The loss is taken from inRD1, inRD2, inRG1 and inRG2 in their proportions, before the
 * reach routing. The rate is set per zone (zoneFile, CSV reach_id,zone; reaches not in
 * the file are zone 1), so the losing Waterberg rivers can lose water while the
 * effluent-fed Gauteng rivers do not. A water-only form of the deep sink in
 * J2K_S_N J2KProcessReachRouting_N (leakage area x riverbed K), with the bed area taken
 * as length x width instead of the hydraulic radius.
 */
@JAMSComponentDescription(
        title = "ReachTransmissionLoss",
        author = "Andrew Watson",
        description = "Riverbed transmission loss per reach, rate in mm/day over length x width, set per zone",
        date = "2026-10-07",
        version = "1.0_0"
)
public class ReachTransmissionLoss extends JAMSComponent {

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Reach ID")
    public Attribute.Double id;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Reach length", unit = "m")
    public Attribute.Double length;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Reach width", unit = "m")
    public Attribute.Double width;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "CSV reach_id,zone (workspace relative); empty = every reach in zone 1", defaultValue = "")
    public Attribute.String zoneFile;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Loss rate in zone 1", unit = "mm/day", defaultValue = "0")
    public Attribute.Double rateZone1;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Loss rate in zone 2", unit = "mm/day", defaultValue = "0")
    public Attribute.Double rateZone2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RD1", unit = "L")
    public Attribute.Double inRD1;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RD2", unit = "L")
    public Attribute.Double inRD2;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RG1", unit = "L")
    public Attribute.Double inRG1;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Reach inflow RG2", unit = "L")
    public Attribute.Double inRG2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Transmission loss of the day", unit = "L")
    public Attribute.Double loss;

    private HashMap<Long, Integer> zone = new HashMap<>();   // serialisable: OPTAS clones the model for parallel jobs

    @Override
    public void init() {
        zone = new HashMap<>();
        String f = zoneFile.getValue();
        if (f == null || f.trim().isEmpty()) {
            return;
        }
        String path = FileTools.createAbsoluteFileName(getModel().getWorkspaceDirectory().getAbsolutePath(), f.trim());
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String line = r.readLine();   // header
            while ((line = r.readLine()) != null) {
                String[] t = line.split(",");
                if (t.length >= 2 && !t[0].trim().isEmpty()) {
                    zone.put(Math.round(Double.parseDouble(t[0].trim())), Integer.parseInt(t[1].trim()));
                }
            }
        } catch (IOException e) {
            getModel().getRuntime().sendHalt("ReachTransmissionLoss: " + e.getMessage());
        }
    }

    @Override
    public void run() {
        int z = zone.getOrDefault(Math.round(id.getValue()), 1);
        double rate = z == 2 ? rateZone2.getValue() : rateZone1.getValue();
        double rd1 = inRD1.getValue(), rd2 = inRD2.getValue(), rg1 = inRG1.getValue(), rg2 = inRG2.getValue();
        double in = rd1 + rd2 + rg1 + rg2;
        if (rate <= 0 || in <= 0) {
            loss.setValue(0);
            return;
        }
        double l = Math.min(rate * length.getValue() * width.getValue(), in);
        double keep = 1.0 - l / in;
        inRD1.setValue(rd1 * keep);
        inRD2.setValue(rd2 * keep);
        inRG1.setValue(rg1 * keep);
        inRG2.setValue(rg2 * keep);
        loss.setValue(l);
    }
}
