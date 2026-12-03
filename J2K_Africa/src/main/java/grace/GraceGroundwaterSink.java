/*
 * GraceGroundwaterSink.java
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

/**
 * Flow-gated GRACE groundwater sink, part 2 of 2 (per HRU).
 *
 * Multiplies RG1 and RG2 by the daily graceFactor from GraceFlowGate and writes
 * the water taken out. The water leaves the model (abstraction, deep or lateral
 * loss the model does not route), so the HRU water balance has a new sink term,
 * graceRemoved.
 *
 * Place it in the HRU loop directly after J2KProcessGroundwater.
 *
 * @author Andrew Watson
 */
@JAMSComponentDescription(
        title = "GraceGroundwaterSink",
        author = "Andrew Watson",
        description = "Removes groundwater from RG1 and RG2 with the daily factor of GraceFlowGate",
        date = "2026-11-19",
        version = "1.0_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version")
})
public class GraceGroundwaterSink extends JAMSComponent {

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Daily factor from GraceFlowGate (1 = no loss)"
    )
    public Attribute.Double graceFactor;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READWRITE,
            description = "RG1 storage",
            unit = "L"
    )
    public Attribute.Double actRG1;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READWRITE,
            description = "RG2 storage",
            unit = "L"
    )
    public Attribute.Double actRG2;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "Groundwater removed by the GRACE sink today",
            unit = "L"
    )
    public Attribute.Double graceRemoved;

    @Override
    public void init() {
    }

    @Override
    public void run() {
        double f = graceFactor.getValue();
        if (Double.isNaN(f) || f >= 1) {
            graceRemoved.setValue(0);
            return;
        }
        f = Math.max(0, f);
        double rg1 = actRG1.getValue(), rg2 = actRG2.getValue();
        actRG1.setValue(rg1 * f);
        actRG2.setValue(rg2 * f);
        graceRemoved.setValue((rg1 + rg2) * (1 - f));
    }

    @Override
    public void cleanup() {
    }
}
