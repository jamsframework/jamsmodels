/*
 * Copyright (C) 2026 Sven Kralisch.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston,
 * MA 02110-1301  USA
 */
package Reservoirs;

import jams.data.*;
import jams.model.*;

@JAMSComponentDescription(
        title = "LakeBalance",
        author = "Sven Kralisch",
        description = "Lake water balance considering inflow by runoff "
        + "components, precipitation and open-water evaporation",
        date = "2026-12-03",
        version = "1.0")
public class LakeBalance extends JAMSComponent {

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE,
            description = "RD1 inflow into the lake", unit = "L")
    public Attribute.Double inRD1;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE,
            description = "RD2 inflow into the lake", unit = "L")
    public Attribute.Double inRD2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE,
            description = "RG1 inflow into the lake", unit = "L")
    public Attribute.Double inRG1;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE,
            description = "RG2 inflow into the lake", unit = "L")
    public Attribute.Double inRG2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE,
            description = "Precipitation on the lake HRUs, sum P_L", unit = "L")
    public Attribute.Double inLakeP;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READWRITE,
            description = "Potential open-water evaporation of the lake HRUs, sum ETP_L", unit = "L")
    public Attribute.Double inLakeETP;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Initial lake volume V0", unit = "L")
    public Attribute.Double initVolume;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Lake volume V", unit = "L")
    public Attribute.Double lakeStorage;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Total inflow Q_in", unit = "L")
    public Attribute.Double lakeInflow;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "RD1 inflow", unit = "L")
    public Attribute.Double lakeInRD1;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "RD2 inflow", unit = "L")
    public Attribute.Double lakeInRD2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "RG1 inflow", unit = "L")
    public Attribute.Double lakeInRG1;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "RG2 inflow", unit = "L")
    public Attribute.Double lakeInRG2;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Precipitation on the lake, sum P_L", unit = "L")
    public Attribute.Double lakeRain;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Evaporation demand, sum ETP_L", unit = "L")
    public Attribute.Double lakeETdemand;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Actual lake evaporation ET_L", unit = "L")
    public Attribute.Double lakeET;

    private double storage;
    private boolean started;
    private int daysETLimited;

    @Override
    public void init() {
        started = false;
        daysETLimited = 0;
    }

    @Override
    public void run() {
        if (!started) {
            storage = initVolume.getValue();
            started = true;
        }
        double vOld = storage;

        double rd1 = inRD1.getValue();
        double rd2 = inRD2.getValue();
        double rg1 = inRG1.getValue();
        double rg2 = inRG2.getValue();
        double p = inLakeP.getValue();
        double etp = inLakeETP.getValue();

        inRD1.setValue(0);
        inRD2.setValue(0);
        inRG1.setValue(0);
        inRG2.setValue(0);
        inLakeP.setValue(0);
        inLakeETP.setValue(0);

        double qIn = rd1 + rd2 + rg1 + rg2 + p;
        double et = Math.min(etp, Math.max(vOld + qIn, 0));
        if (et < etp) {
            daysETLimited++;
        }

        storage = vOld + qIn - et;

        lakeStorage.setValue(storage);
        lakeInflow.setValue(qIn);
        lakeInRD1.setValue(rd1);
        lakeInRD2.setValue(rd2);
        lakeInRG1.setValue(rg1);
        lakeInRG2.setValue(rg2);
        lakeRain.setValue(p);
        lakeETdemand.setValue(etp);
        lakeET.setValue(et);
    }

    @Override
    public void cleanup() {
        if (daysETLimited > 0) {
            getModel().getRuntime().sendInfoMsg("LakeBalance: evaporation limited on " + daysETLimited + " days");
        }
    }
}
