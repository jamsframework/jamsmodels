package Isotopes;

import jams.data.*;
import jams.model.*;

/**
 * Volume-weighted mixture of several water parcels arriving at one pool in the
 * same time step, written to that pool's concentration.
 *
 * IsotopeMixer mixes ONE inflow into a store, weighting it against the store's
 * volume attribute. Chaining several IsotopeMixers into the same pool does not
 * add up: each one weights against the same, unchanged store volume, so the
 * last mixer largely overwrites the earlier ones. This component takes all
 * parcels at once, for example the water that infiltrates in J2K (ponded water
 * carried over, net rain, snowmelt, surface and lateral inflow from upslope),
 * and writes their flux-weighted concentration.
 *
 * result = sum(conc_i * vol_i) / sum(vol_i) over parcels with vol_i > 0 and a
 * concentration that is not the missing-data value. When nothing arrives the
 * result keeps its previous value, so an empty pool does not drift to 0.
 *
 * @author Andrew Watson
 */
@JAMSComponentDescription(
        title = "IsotopeFluxMix",
        author = "Andrew Watson",
        description = "Flux-weighted isotope composition of several parcels entering one "
        + "pool in the same time step (e.g. all water available for infiltration). Keeps "
        + "the previous value when no water arrives.",
        date = "2026-11-09",
        version = "1.0_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version")
})
public class IsotopeFluxMix extends JAMSComponent {

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Isotope composition of each parcel, in the same order as volumes",
            unit = "permil"
    )
    public Attribute.Double[] concentrations;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Volume of each parcel this time step (store volumes may be included "
            + "as a parcel to carry the existing pool over)",
            unit = "L"
    )
    public Attribute.Double[] volumes;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Concentration value that marks missing data; such parcels are skipped",
            defaultValue = "-9999"
    )
    public Attribute.Double missingDataValue;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READWRITE,
            description = "Mixed composition; left unchanged when no water arrives",
            unit = "permil"
    )
    public Attribute.Double result;

    @Override
    public void init() {
        if (concentrations.length != volumes.length) {
            getModel().getRuntime().sendHalt(getInstanceName() + ": " + concentrations.length
                    + " concentrations but " + volumes.length + " volumes.");
        }
    }

    @Override
    public void run() {
        double missing = missingDataValue.getValue();
        double sumCV = 0, sumV = 0;
        for (int i = 0; i < volumes.length; i++) {
            double v = volumes[i].getValue();
            double c = concentrations[i].getValue();
            if (v > 0 && c != missing && !Double.isNaN(c)) {
                sumCV += c * v;
                sumV += v;
            }
        }
        if (sumV > 0) {
            result.setValue(sumCV / sumV);
        }
    }
}
