/*
 * GraceFlowGate.java
 * Created on Nov 19, 2026
 *
 * This file is part of JAMS
 * Copyright (C) FSU Jena
 *
 * JAMS is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * JAMS is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with JAMS. If not, see <http://www.gnu.org/licenses/>.
 *
 */
package grace;

import jams.data.*;
import jams.model.*;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Flow-gated GRACE groundwater sink, part 1 of 2 (catchment scale, once per day).
 *
 * Like the episodic recharge gate, the GRACE signal only acts once a state crosses
 * a calibrated level. Here the state is the river: the running mean of simulated
 * flow at one gauge over gateWindow days. While that mean is above flowThreshold
 * the gate is shut and nothing happens. Below it, the GRACE drawdown z (monthly,
 * in standard deviations, 0 at the running maximum, negative below it) drives a
 * daily groundwater loss factor
 *
 *     graceFactor = exp(-graceRate * max(0, -z - graceThreshold) / 365.25)
 *
 * which GraceGroundwaterSink applies to RG1 and RG2 of every HRU.
 *
 * Wiring (JAMS links input attributes before run(), and a TimeLoop attribute
 * only exists once it has been written, so the order matters):
 *   - put this component LAST in the TimeLoop, after the gauge flow is computed;
 *     it reads today's flow and sets the factor for tomorrow
 *   - map graceFactor to context J2K and declare it at model level with value 1,
 *       <attribute class="jams.data.Attribute$Double" name="graceFactor" value="1"/>
 *     so GraceGroundwaterSink can read it on the first day
 * The sink therefore always acts on the flow of the previous day. The gate
 * stays shut until gateWindow days of flow have been seen, so the model start
 * does not open it.
 *
 * Simulated flow, not observed flow, drives the gate, so it also runs in
 * forecasts and does not feed observations back into the model.
 *
 * Signal file: text with a header line, then year,month,z per line.
 *
 * @author Andrew Watson
 */
@JAMSComponentDescription(
        title = "GraceFlowGate",
        author = "Andrew Watson",
        description = "Opens a GRACE groundwater sink when the running mean of simulated river flow drops below a calibrated level",
        date = "2026-11-19",
        version = "1.0_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version, Berg/Breede/Eerste GRACE cluster test")
})
public class GraceFlowGate extends JAMSComponent {

    /*
     *  Component attributes
     */
    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Current time"
    )
    public Attribute.Calendar time;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Simulated flow at the gate gauge (today; the component runs last in the TimeLoop)",
            unit = "m^3/s"
    )
    public Attribute.Double gateFlow;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Gate level: the sink acts while the running mean flow is below it",
            unit = "m^3/s",
            lowerBound = 0.0,
            upperBound = 1000.0,
            defaultValue = "0.0"
    )
    public Attribute.Double flowThreshold;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Days in the running mean of gateFlow",
            unit = "d",
            lowerBound = 1,
            upperBound = 365,
            defaultValue = "30"
    )
    public Attribute.Integer gateWindow;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Absolute path of the GRACE signal file (year,month,z)"
    )
    public Attribute.String signalFile;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Groundwater loss rate per year per unit of GRACE drawdown beyond graceThreshold",
            unit = "1/a",
            lowerBound = 0.0,
            upperBound = 20.0,
            defaultValue = "0.0"
    )
    public Attribute.Double graceRate;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "GRACE drawdown tolerated before water is removed (signal units, >= 0)",
            lowerBound = 0.0,
            upperBound = 5.0,
            defaultValue = "0.0"
    )
    public Attribute.Double graceThreshold;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "Factor on RG1 and RG2 for the next day (1 = no loss); map to context J2K"
    )
    public Attribute.Double graceFactor;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "1 while the gate is open, else 0"
    )
    public Attribute.Double graceGateOpen;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "Running mean of gateFlow",
            unit = "m^3/s"
    )
    public Attribute.Double graceMeanFlow;

    private Map<Integer, Double> z;
    private double[] ring;
    private int seen, pos;
    private double sum;

    @Override
    public void init() {
        z = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new FileReader(signalFile.getValue()))) {
            String line = r.readLine();
            while ((line = r.readLine()) != null) {
                String[] a = line.trim().split(",");
                if (a.length >= 3) {
                    z.put(Integer.parseInt(a[0].trim()) * 12 + Integer.parseInt(a[1].trim()), Double.parseDouble(a[2].trim()));
                }
            }
        } catch (IOException | NumberFormatException e) {
            getModel().getRuntime().sendHalt("GraceFlowGate cannot read " + signalFile.getValue() + ": " + e);
        }
        ring = new double[Math.max(1, gateWindow.getValue())];
        seen = 0;
        pos = 0;
        sum = 0;
    }

    @Override
    public void run() {
        // running mean of the gate flow; on the first day the reach loop has not
        // written the gauge attribute yet, so there is no flow to count
        double q;
        try {
            q = gateFlow.getValue();
        } catch (Attribute.Entity.NoSuchAttributeException e) {
            graceMeanFlow.setValue(0);
            graceGateOpen.setValue(0);
            graceFactor.setValue(1);
            return;
        }
        if (Double.isNaN(q) || q < 0) {
            q = 0;
        }
        sum += q - ring[pos];
        ring[pos] = q;
        pos = (pos + 1) % ring.length;
        seen++;
        double mean = sum / Math.min(seen, ring.length);
        graceMeanFlow.setValue(mean);

        boolean open = seen >= ring.length && mean < flowThreshold.getValue();
        graceGateOpen.setValue(open ? 1 : 0);

        Double v = z.get(time.get(Attribute.Calendar.YEAR) * 12 + time.get(Attribute.Calendar.MONTH) + 1);
        double excess = (open && v != null) ? Math.max(0, -v - graceThreshold.getValue()) : 0;
        graceFactor.setValue(Math.exp(-graceRate.getValue() * excess / 365.25));
    }

    @Override
    public void cleanup() {
    }
}
