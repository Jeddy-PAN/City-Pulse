package hk.citypulse.process.internal;

import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.process.internal.CsvParser.CsvTable;
import hk.citypulse.process.internal.MappingSpec.MetricSpec;
import hk.citypulse.process.internal.MappingSpec.SplitSpec;
import hk.citypulse.process.internal.MappingSpec.TimeType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** 纯映射函数：将 CSV 原始字节按 MappingSpec 转换为 Core 层的维度与观测点集合。 */
final class CsvMapper {

    private static final String SPLIT_PLACEHOLDER = "{split}";

    record MappingResult(
            List<MetricInfo> metrics,
            List<EntityInfo> entities,
            List<ObservationPoint> points,
            int rowsRead) {
    }

    private CsvMapper() {
    }

    static MappingResult map(String datasetId, String resourceId, String encoding,
                             MappingSpec spec, UUID fileId, byte[] bytes) {
        CsvTable table = CsvParser.parse(bytes, encoding);
        if (table.isEmpty() || table.rows().isEmpty()) {
            return new MappingResult(List.of(), List.of(), List.of(), 0);
        }

        Map<String, Integer> headerIndex = new LinkedHashMap<>();
        List<String> headers = table.headers();
        for (int i = 0; i < headers.size(); i++) {
            headerIndex.putIfAbsent(headers.get(i), i);
        }

        int timeIdx = requireColumn(headerIndex, spec.time().column(), headers);
        int entityIdx = requireColumn(headerIndex, spec.entity().column(), headers);
        SplitSpec splitBy = spec.splitBy();
        int splitIdx = splitBy == null ? -1 : requireColumn(headerIndex, splitBy.column(), headers);
        DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern(spec.time().pattern());

        List<MetricBinding> bindings = new ArrayList<>(spec.metrics().size());
        Map<String, MetricInfo> metricsById = new TreeMap<>();
        for (MetricSpec m : spec.metrics()) {
            int valIdx = requireColumn(headerIndex, m.column(), headers);
            Map<String, Integer> attrIndices = new LinkedHashMap<>();
            for (Map.Entry<String, String> attr : m.attrs().entrySet()) {
                attrIndices.put(attr.getKey(), requireColumn(headerIndex, attr.getValue(), headers));
            }
            bindings.add(new MetricBinding(m, valIdx, attrIndices));
            if (splitBy == null) {
                metricsById.put(m.metricId(), new MetricInfo(
                        m.metricId(), datasetId, resourceId, m.unit(),
                        spec.time().grain(), m.description()));
            } else {
                for (String suffix : splitBy.values().values()) {
                    String resolvedId = m.metricId().replace(SPLIT_PLACEHOLDER, suffix);
                    metricsById.putIfAbsent(resolvedId, new MetricInfo(
                            resolvedId, datasetId, resourceId, m.unit(),
                            spec.time().grain(), m.description()));
                }
            }
        }

        Map<String, EntityInfo> entities = new LinkedHashMap<>();
        List<ObservationPoint> points = new ArrayList<>(
                table.rows().size() * bindings.size());

        for (List<String> row : table.rows()) {
            String rawTime = table.cell(row, timeIdx).trim();
            if (rawTime.isEmpty()) {
                throw new IllegalArgumentException("时间列 '" + spec.time().column() + "' 为空");
            }
            Instant ts = parseInstant(rawTime, timeFmt, spec);

            String rawEntity = table.cell(row, entityIdx).trim();
            if (rawEntity.isEmpty()) {
                throw new IllegalArgumentException("实体列 '" + spec.entity().column() + "' 为空");
            }
            String canonicalName = spec.entity().aliases().getOrDefault(rawEntity, rawEntity);
            EntityInfo entity = EntityInfo.simple(spec.entity().type(), canonicalName);
            entities.putIfAbsent(entity.entityId(), entity);

            String splitSuffix = null;
            if (splitBy != null) {
                String rawSplit = table.cell(row, splitIdx).trim();
                splitSuffix = splitBy.values().get(rawSplit);
                if (splitSuffix == null) {
                    throw new IllegalArgumentException(
                            "split_by 列 '" + splitBy.column() + "' 遇到未映射取值: '" + rawSplit + "'");
                }
            }

            for (MetricBinding b : bindings) {
                String rawVal = table.cell(row, b.valueColIndex());
                Double parsed = parseValue(rawVal, b.spec(), spec);
                if (parsed == null) {
                    continue; // 缺测跳过，严禁填 0
                }
                Map<String, String> attrs = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> attr : b.attrColIndices().entrySet()) {
                    String attrVal = table.cell(row, attr.getValue()).trim();
                    if (!spec.isMissing(attrVal)) {
                        attrs.put(attr.getKey(), attrVal);
                    }
                }
                String resolvedMetricId = splitSuffix == null
                        ? b.spec().metricId()
                        : b.spec().metricId().replace(SPLIT_PLACEHOLDER, splitSuffix);
                points.add(new ObservationPoint(
                        resolvedMetricId,
                        entity.entityId(),
                        ts,
                        spec.time().grain(),
                        parsed,
                        attrs,
                        fileId));
            }
        }

        return new MappingResult(
                List.copyOf(metricsById.values()),
                List.copyOf(entities.values()),
                List.copyOf(points),
                table.rows().size());
    }

    private static Instant parseInstant(String rawTime, DateTimeFormatter fmt, MappingSpec spec) {
        if (spec.time().type() == TimeType.DATE) {
            return LocalDate.parse(rawTime, fmt).atStartOfDay(spec.time().zone()).toInstant();
        }
        return LocalDateTime.parse(rawTime, fmt).atZone(spec.time().zone()).toInstant();
    }

    private static Double parseValue(String raw, MetricSpec metric, MappingSpec spec) {
        String val = raw.trim();
        if (spec.isMissing(val)) {
            return null;
        }
        String suffix = metric.stripSuffix();
        if (suffix != null && !suffix.isEmpty()) {
            String trimmedSuffix = suffix.trim();
            if (val.endsWith(suffix)) {
                val = val.substring(0, val.length() - suffix.length()).trim();
            } else if (!trimmedSuffix.isEmpty() && val.endsWith(trimmedSuffix)) {
                val = val.substring(0, val.length() - trimmedSuffix.length()).trim();
            }
            if (spec.isMissing(val)) {
                return null;
            }
        }
        if (val.indexOf(',') >= 0) {
            val = val.replace(",", "");
        }
        double num;
        try {
            num = Double.parseDouble(val);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "指标 " + metric.metricId() + " 数值无法解析: '" + raw + "'", e);
        }
        if (!Double.isFinite(num)) {
            throw new IllegalArgumentException(
                    "指标 " + metric.metricId() + " 数值非有限数: '" + raw + "'");
        }
        return num;
    }

    private static int requireColumn(Map<String, Integer> headerIndex, String column, List<String> headers) {
        Integer idx = headerIndex.get(column);
        if (idx == null) {
            throw new IllegalArgumentException("CSV 缺少必需列 '" + column + "'，实际表头: " + headers);
        }
        return idx;
    }

    private record MetricBinding(MetricSpec spec, int valueColIndex, Map<String, Integer> attrColIndices) {
    }
}
