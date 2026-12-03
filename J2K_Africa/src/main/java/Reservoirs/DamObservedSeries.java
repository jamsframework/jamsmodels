package Reservoirs;

import jams.data.*;
import jams.model.*;
import java.util.HashMap;
import java.util.Map;

/**
 * Picks the current reach's value out of a TSDataStore array whose columns are
 * reach IDs (written by JAMS_WASA/reservoir_ML/02_build_jams_reservoir_inputs.py).
 * Reaches without a column, and missing values, get missingValue.
 */
@JAMSComponentDescription(
        title = "DamObservedSeries",
        author = "Andrew Watson",
        description = "Maps one column of a reach-ID keyed time series (dam storage, level, "
        + "spill) to the current reach entity",
        date = "2026-10-03",
        version = "1.0_0"
)
@VersionComments(entries = {
    @VersionComments.Entry(version = "1.0_0", comment = "Initial version")
})
public class DamObservedSeries extends JAMSComponent {

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Reach ID")
    public Attribute.Double id;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Values of the current time step, one per column of the data file")
    public Attribute.DoubleArray dataArray;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Reach IDs of the data columns in file order, separated by ';'")
    public Attribute.String columnIDs;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.READ,
            description = "Value written for missing data and for reaches without a column",
            defaultValue = "-9999")
    public Attribute.Double missingValue;

    @JAMSVarDescription(
            access = JAMSVarDescription.AccessType.WRITE,
            description = "Value of this reach at the current time step")
    public Attribute.Double value;

    private Map<Long, Integer> column;

    @Override
    public void init() {
        column = new HashMap<>();
        String[] ids = columnIDs.getValue().split(";");
        for (int i = 0; i < ids.length; i++) {
            String s = ids[i].trim();
            if (!s.isEmpty()) {
                column.put(Math.round(Double.parseDouble(s)), i);
            }
        }
    }

    @Override
    public void run() {
        double missing = missingValue.getValue();
        Integer c = column.get(Math.round(id.getValue()));
        double[] arr = dataArray.getValue();
        double v = missing;
        if (c != null && arr != null && c < arr.length) {
            v = arr[c];
            // TSDataStoreReader returns Infinity for a missing value
            if (!Double.isFinite(v) || v == missing) {
                v = missing;
            }
        }
        value.setValue(v);
    }
}
