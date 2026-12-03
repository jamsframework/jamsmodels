package calc;

import jams.data.*;
import jams.model.*;

/**
 * Combines per-gauge efficiencies into one calibration objective.
 *
 * optas.efficiencies.UniversalEfficiencyCalculator sets its efficiencies in
 * cleanup(), so this component also works in cleanup() and must come after
 * the efficiency calculator in the same context. Values below lowerBound are
 * raised to it first, so one hopeless gauge (NSE -50) cannot dominate the mean.
 * NaN and the JAMS missing value are skipped. With absolute=true the absolute
 * values are averaged (for percent bias, 0 best).
 */
@JAMSComponentDescription(
        title = "ObjectiveAggregate",
        author = "Andrew Watson",
        description = "Mean (or median) of a list of per-gauge efficiencies, each clipped at a lower bound, "
        + "computed at cleanup after the efficiency calculators",
        date = "2026-10-03",
        version = "1.1_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version"),
    @VersionComments.Entry(version = "1.1_0", comment = "normalized output for minimisation")
})
public class ObjectiveAggregate extends JAMSComponent {

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Per-gauge efficiencies, e.g. kge_A2H012;kge_A2H044")
    public Attribute.Double[] values;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Values below this are raised to it before averaging", defaultValue = "-1.0")
    public Attribute.Double lowerBound;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Average absolute values (for bias)", defaultValue = "false")
    public Attribute.Boolean absolute;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "mean or median", defaultValue = "mean")
    public Attribute.String method;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.READ,
            description = "Count an undefined efficiency (NaN, e.g. KGE of a flat simulated series) as lowerBound "
            + "instead of skipping it, so the optimiser cannot drop a badly fitted gauge or dam by flattening it",
            defaultValue = "false")
    public Attribute.Boolean nanAsLowerBound;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "The objective")
    public Attribute.Double result;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "The objective to minimise (OPTAS): 1 - result, or result itself when absolute=true")
    public Attribute.Double normalized;

    @JAMSVarDescription(access = JAMSVarDescription.AccessType.WRITE,
            description = "Number of gauges that entered the objective")
    public Attribute.Double count;

    @Override
    public void run() {
    }

    @Override
    public void cleanup() {
        double lo = lowerBound.getValue();
        boolean abs = absolute.getValue();
        double[] v = new double[values.length];
        int n = 0;
        for (Attribute.Double a : values) {
            double x = a.getValue();
            if (Double.isNaN(x) || Double.isInfinite(x) || x == jams.JAMS.getMissingDataValue()) {
                if (!abs && nanAsLowerBound != null && nanAsLowerBound.getValue()) {
                    v[n++] = lo;
                }
                continue;
            }
            if (abs) {
                x = Math.abs(x);
            } else {
                x = Math.max(x, lo);
            }
            v[n++] = x;
        }
        double r;
        if (n == 0) {
            r = Double.NaN;
        } else if ("median".equals(method.getValue())) {
            java.util.Arrays.sort(v, 0, n);
            r = (n % 2 == 1) ? v[n / 2] : 0.5 * (v[n / 2 - 1] + v[n / 2]);
        } else {
            double s = 0;
            for (int i = 0; i < n; i++) {
                s += v[i];
            }
            r = s / n;
        }
        result.setValue(r);
        normalized.setValue(abs ? r : 1.0 - r);
        count.setValue(n);
        getModel().getRuntime().println(getInstanceName() + " = " + r + " (" + n + " gauges)");
    }
}
