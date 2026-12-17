package hk.citypulse.process.internal;

import hk.citypulse.shared.time.Grain;
import java.time.ZoneId;
import java.util.Collections;
import java.util.LinkedHashMap;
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
        SplitSpec splitBy,
        Set<String> missingValuesUpper,
        List<MetricSpec> metrics) {

    enum TimeType {
        DATETIME,
        DATE
    }

    record TimeSpec(TimeType type, String column, String pattern, ZoneId zone, Grain grain) {

        TimeSpec {
            type = type == null ? TimeType.DATETIME : type;
        }

        TimeSpec(String column, String pattern, ZoneId zone, Grain grain) {
            this(TimeType.DATETIME, column, pattern, zone, grain);
        }
    }

    record EntitySpec(String type, String column, Map<String, String> aliases) {

        EntitySpec {
            aliases = aliases == null ? Map.of() : Map.copyOf(aliases);
        }

        EntitySpec(String type, String column) {
            this(type, column, Map.of());
        }
    }

    record SplitSpec(String column, Map<String, String> values) {

        SplitSpec {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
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
