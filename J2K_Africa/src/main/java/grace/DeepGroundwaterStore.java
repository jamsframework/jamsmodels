/*
 * DeepGroundwaterStore.java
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

import java.util.HashMap;

/**
 * Slow deep groundwater store per HRU, with multi-year memory and a river connection
 * that switches with the water level (a gaining river above the bed, a losing river
 * below it).
 *
 * Conceptual models with only fast linear stores (RG1, RG2) cannot let a multi-year
 * drought accumulate (Fowler et al. 2020, WRR). This store adds that memory. Its total
 * storage, with soil and RG1/RG2, is what GRACE sees, so GRACE constrains it through
 * calibration instead of forcing it.
 *
 * Storage S in mm over the HRU area. Each day, in this order:
 *   recharge     = deepFrac * outRG2                     (taken from the RG2 outflow)
 *   ET           = deepETFrac * (potET - actET) * min(1, S / deepBed)
 *                  (unmet demand met by deep roots; it falls as the water table drops)
 *   S >= deepBed: baseflow = (S - deepBed) / deepK, added to outRG2 (gaining river)
 *   S <  deepBed: leakage  = deepLeak * (1 - S / deepBed) of the HRU outflows
 *                  (outRD1, outRD2, outRG1, outRG2) goes back into the store (losing river)
 * Every term moves water between stores, so the HRU balance is closed; the ET term
 * is added to actET.
 *
 * The state is kept inside the component per HRU ID, so nothing needs to exist in the
 * entities beforehand. Each HRU starts at deepInit mm (negative = start at deepBed).
 *
 * Place it in the HRU loop directly after J2KProcessGroundwater, before the HRU
 * routing and before the spatial aggregators (add actDeep, deepRecharge, deepBaseflow,
 * deepLeakage, deepET to the area-weighted aggregator to get catchment mm).
 *
 * @author Andrew Watson
 */
@JAMSComponentDescription(
        title = "DeepGroundwaterStore",
        author = "Andrew Watson",
        description = "Slow deep groundwater store with level-switched river exchange and deep-root ET",
        date = "2026-11-19",
        version = "1.0_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version")
})
public class DeepGroundwaterStore extends JAMSComponent {

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "HRU ID")
    public Attribute.Double id;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "HRU area", unit = "m2")
    public Attribute.Double area;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Share of the RG2 outflow that recharges the deep store",
            lowerBound = 0, upperBound = 1, defaultValue = "0")
    public Attribute.Double deepFrac;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Recession constant of the deep store above the bed level",
            unit = "days", lowerBound = 30, upperBound = 20000, defaultValue = "1825")
    public Attribute.Double deepK;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Storage at which the river bed is reached; below it the river loses water",
            unit = "mm", lowerBound = 0, upperBound = 5000, defaultValue = "100")
    public Attribute.Double deepBed;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Largest share of the HRU outflows lost to the store when it is empty",
            lowerBound = 0, upperBound = 1, defaultValue = "0")
    public Attribute.Double deepLeak;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Share of unmet ET demand taken from the store at or above the bed level",
            lowerBound = 0, upperBound = 1, defaultValue = "0")
    public Attribute.Double deepETFrac;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Initial storage (negative = deepBed)", unit = "mm", defaultValue = "-1")
    public Attribute.Double deepInit;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ, description = "Potential ET", unit = "L")
    public Attribute.Double potET;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "Actual ET", unit = "L")
    public Attribute.Double actET;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "HRU outflow RD1", unit = "L")
    public Attribute.Double outRD1;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "HRU outflow RD2", unit = "L")
    public Attribute.Double outRD2;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "HRU outflow RG1", unit = "L")
    public Attribute.Double outRG1;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE, description = "HRU outflow RG2", unit = "L")
    public Attribute.Double outRG2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Deep store", unit = "L")
    public Attribute.Double actDeep;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Recharge into the deep store", unit = "L")
    public Attribute.Double deepRecharge;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "Baseflow from the deep store", unit = "L")
    public Attribute.Double deepBaseflow;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "River leakage into the deep store", unit = "L")
    public Attribute.Double deepLeakage;
    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE, description = "ET from the deep store", unit = "L")
    public Attribute.Double deepET;

    private HashMap<Long, Double> store = new HashMap<>();   // L per HRU; serialisable for OPTAS clones

    @Override
    public void init() {
        store = new HashMap<>();
    }

    @Override
    public void run() {
        long key = Math.round(id.getValue());
        double a = Math.max(area.getValue(), 1e-9);              // m2; 1 mm on 1 m2 = 1 L
        double bed = Math.max(deepBed.getValue(), 0) * a;        // L
        Double s0 = store.get(key);
        double s = s0 != null ? s0 : (deepInit.getValue() < 0 ? bed : deepInit.getValue() * a);

        // recharge from the RG2 outflow
        double rg2 = outRG2.getValue();
        double rec = Math.max(0, Math.min(1, deepFrac.getValue())) * Math.max(0, rg2);
        rg2 -= rec;
        s += rec;

        // deep-root ET, limited by the unmet demand and by the water level
        double unmet = Math.max(0, potET.getValue() - actET.getValue());
        double reach = bed > 0 ? Math.min(1, s / bed) : 1;
        double et = Math.min(s, Math.max(0, deepETFrac.getValue()) * unmet * reach);
        s -= et;
        actET.setValue(actET.getValue() + et);

        double base = 0, leak = 0;
        if (s >= bed) {   // gaining river
            double k = Math.max(deepK.getValue(), 1);
            base = (s - bed) / k;
            s -= base;
            rg2 += base;
        } else {          // losing river: part of today's HRU outflow sinks back into the store
            double f = Math.max(0, Math.min(1, deepLeak.getValue())) * (bed > 0 ? 1 - s / bed : 0);
            if (f > 0) {
                double rd1 = outRD1.getValue(), rd2 = outRD2.getValue(), rg1 = outRG1.getValue();
                leak = f * (Math.max(0, rd1) + Math.max(0, rd2) + Math.max(0, rg1) + Math.max(0, rg2));
                outRD1.setValue(rd1 > 0 ? rd1 * (1 - f) : rd1);
                outRD2.setValue(rd2 > 0 ? rd2 * (1 - f) : rd2);
                outRG1.setValue(rg1 > 0 ? rg1 * (1 - f) : rg1);
                rg2 = rg2 > 0 ? rg2 * (1 - f) : rg2;
                s += leak;
            }
        }
        outRG2.setValue(rg2);
        store.put(key, s);

        actDeep.setValue(s);
        deepRecharge.setValue(rec);
        deepBaseflow.setValue(base);
        deepLeakage.setValue(leak);
        deepET.setValue(et);
    }

    @Override
    public void cleanup() {
    }
}
