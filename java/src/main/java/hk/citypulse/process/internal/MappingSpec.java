package hk.citypulse.process.internal;

import hk.citypulse.shared.time.Grain;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 单个资源的 CSV 映射规范（对应 datasets/&lt;dataset&gt;/mappings/&lt;name&gt;.yaml）。
 */
record MappingSpec(
        String format,
        TimeSpec time,
        EntitySpec entity,
        Set<String> missingValuesUpper,
        List<MetricSpec> metrics) {

    record TimeSpec(String column, String pattern, ZoneId zone, Grain grain) {
    }

    record EntitySpec(String type, String column) {
    }

    record MetricSpec(
            String metricId,
            String column,
            String unit,
            String description,
            String stripSuffix,
            Map<String, String> attrs) {

        MetricSpec {
            attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
        }
    }

    MappingSpec {
        missingValuesUpper = missingValuesUpper == null ? Set.of() : Set.copyOf(missingValuesUpper);
        metrics = List.copyOf(metrics);
    }

    boolean isMissing(String trimmed) {
        return trimmed.isEmpty() || missingValuesUpper.contains(trimmed.toUpperCase(Locale.ROOT));
    }
}
