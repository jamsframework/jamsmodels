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
package org.unijena.j2k.vegetation;

import jams.data.*;
import jams.model.*;

/**
 * Jolly, W.M., Nemani, R., Running, S.W. (2005): A generalized, bioclimatic
 * index to predict foliar phenology in response to climate. Global Change
 * Biology 11, 619-632.
 */
@JAMSComponentDescription(
        title = "DynamicLAI",
        author = "Sven Kralisch",
        description = "Calculates a dynamic leaf area index between a minimum and a maximum "
        + "value, driven by a smoothed growing season index of temperature, day length and "
        + "(optionally) relative soil moisture. Overwrites actLAI; must run after "
        + "J2KArrayGrabber. Works in daily, hourly and monthly resolution.",
        version = "1.1_0",
        date = "2026-12-03"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", date = "2026-12-03", comment = "Initial version"),
    @VersionComments.Entry(version = "1.1_0", date = "2026-12-03", comment = "Added photoWeight to weight or switch off the photoperiod indicator")
})
public class DynamicLAI extends JAMSComponent {

    /*
     *  Component variables
     */
    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Current time"
    )
    public Attribute.Calendar time;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "temporal resolution [d | h | m]",
            defaultValue = "d"
    )
    public Attribute.String tempRes;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Air temperature driving the temperature indicator. Default "
            + "thresholds (tLow, tHigh) refer to daily minimum temperature as in Jolly et al. (2005).",
            unit = "degC"
    )
    public Attribute.Double temperature;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Latitude of the modelling unit",
            lowerBound = -90,
            upperBound = 90,
            unit = "deg"
    )
    public Attribute.Double latitude;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Relative saturation of the middle pore storage (previous time step)",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "1.0"
    )
    public Attribute.Double satMPS;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Minimum LAI of the land use class (e.g. LAI_d1)"
    )
    public Attribute.Double laiMin;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Maximum LAI of the land use class (e.g. LAI_d2)"
    )
    public Attribute.Double laiMax;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Temperature below which the temperature indicator is 0",
            defaultValue = "-2.0",
            unit = "degC"
    )
    public Attribute.Double tLow;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Temperature above which the temperature indicator is 1",
            defaultValue = "5.0",
            unit = "degC"
    )
    public Attribute.Double tHigh;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Day length below which the photoperiod indicator is 0",
            lowerBound = 0,
            upperBound = 24,
            defaultValue = "10.0",
            unit = "h"
    )
    public Attribute.Double dayLengthLow;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Day length above which the photoperiod indicator is 1",
            lowerBound = 0,
            upperBound = 24,
            defaultValue = "11.0",
            unit = "h"
    )
    public Attribute.Double dayLengthHigh;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Weight of the photoperiod indicator (0 = ignored, 1 = full effect), "
            + "e.g. per land use class. Use 1 for temperate deciduous vegetation, 0 for "
            + "vegetation without photoperiod control (evergreens, annual grasses, winter "
            + "crops, vegetation of winter rainfall regions)",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "1.0"
    )
    public Attribute.Double photoWeight;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Switch for the soil moisture indicator",
            defaultValue = "true"
    )
    public Attribute.Boolean useMoisture;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Relative soil saturation below which the moisture indicator is 0",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "0.2"
    )
    public Attribute.Double satLow;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Relative soil saturation above which the moisture indicator is 1",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "0.5"
    )
    public Attribute.Double satHigh;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Weight of the moisture indicator (0 = ignored, 1 = full effect), "
            + "e.g. per land use class",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "1.0"
    )
    public Attribute.Double moistureWeight;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Time constant for smoothing the growing season index",
            lowerBound = 1,
            upperBound = 120,
            defaultValue = "21.0",
            unit = "d"
    )
    public Attribute.Double tau;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Daily rate at which LAI approaches a higher target value "
            + "(1 = immediately)",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "1.0",
            unit = "1/d"
    )
    public Attribute.Double kGrow;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Daily rate at which LAI approaches a lower target value "
            + "(1 = immediately)",
            lowerBound = 0,
            upperBound = 1,
            defaultValue = "1.0",
            unit = "1/d"
    )
    public Attribute.Double kSen;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READWRITE,
            description = "State variable: smoothed growing season index"
    )
    public Attribute.Double gsiSmooth;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READWRITE,
            description = "State variable: dynamic LAI (initialised with laiMin)"
    )
    public Attribute.Double dynLAI;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "Unsmoothed growing season index of the current time step"
    )
    public Attribute.Double gsi;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "Actual LAI"
    )
    public Attribute.Double actLAI;

    private static final double MEAN_MONTH_LENGTH = 365.25 / 12.0;

    /*
     *  Component run stages
     */
    @Override
    public void run() {

        double dt = timeStepDays();

        double lMin = laiMin.getValue();
        double lMax = Math.max(laiMax.getValue(), lMin);

        // indicators
        double fT = ramp(temperature.getValue(), tLow.getValue(), tHigh.getValue());
        double wPhoto = clamp(photoWeight.getValue(), 0, 1);
        double fPhoto = 1.0 - wPhoto * (1.0 - ramp(dayLength(latitude.getValue(), time.get(Attribute.Calendar.DAY_OF_YEAR)),
                dayLengthLow.getValue(), dayLengthHigh.getValue()));
        double fW = 1.0;
        if (useMoisture.getValue()) {
            double w = clamp(moistureWeight.getValue(), 0, 1);
            fW = 1.0 - w * (1.0 - ramp(satMPS.getValue(), satLow.getValue(), satHigh.getValue()));
        }
        double index = fT * fPhoto * fW;

        // smoothing (exact solution of the linear relaxation, stable for any dt)
        double alpha = 1.0 - Math.exp(-dt / tau.getValue());
        double gs = clamp(gsiSmooth.getValue(), 0, 1);
        gs += (index - gs) * alpha;

        // LAI relaxation towards target; clamping also initialises the state
        double target = lMin + gs * (lMax - lMin);
        double lai = clamp(dynLAI.getValue(), lMin, lMax);
        double k = clamp(target > lai ? kGrow.getValue() : kSen.getValue(), 0, 1);
        double frac = 1.0 - Math.pow(1.0 - k, dt);
        lai += (target - lai) * frac;

        gsi.setValue(index);
        gsiSmooth.setValue(gs);
        dynLAI.setValue(lai);
        actLAI.setValue(lai);
    }

    /**
     * Length of the current time step in days
     */
    private double timeStepDays() {
        if (tempRes == null || tempRes.getValue() == null) {
            return 1.0;
        }
        switch (tempRes.getValue()) {
            case "h":
                return 1.0 / 24.0;
            case "m":
                return MEAN_MONTH_LENGTH;
            default:
                return 1.0;
        }
    }

    /**
     * Astronomical day length (FAO-56 declination), valid also beyond the
     * polar circles
     *
     * @param latDeg latitude [deg]
     * @param julDay day of year
     * @return day length [h]
     */
    static double dayLength(double latDeg, int julDay) {
        double lat = Math.toRadians(latDeg);
        double decl = 0.409 * Math.sin(2.0 * Math.PI / 365.0 * julDay - 1.39);
        double x = clamp(-Math.tan(lat) * Math.tan(decl), -1, 1);
        return 24.0 / Math.PI * Math.acos(x);
    }

    /**
     * Linear ramp from 0 (at or below low) to 1 (at or above high)
     */
    static double ramp(double value, double low, double high) {
        if (high <= low) {
            return value >= high ? 1.0 : 0.0;
        }
        return clamp((value - low) / (high - low), 0, 1);
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
