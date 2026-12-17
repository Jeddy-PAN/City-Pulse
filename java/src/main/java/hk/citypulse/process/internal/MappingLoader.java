package hk.citypulse.process.internal;

import hk.citypulse.process.internal.MappingSpec.EntitySpec;
import hk.citypulse.process.internal.MappingSpec.MetricSpec;
import hk.citypulse.process.internal.MappingSpec.SplitSpec;
import hk.citypulse.process.internal.MappingSpec.TimeSpec;
import hk.citypulse.process.internal.MappingSpec.TimeType;
import hk.citypulse.shared.time.Grain;
import hk.citypulse.shared.time.Hkt;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** 读取并校验映射 YAML 文件（Jackson 3）。 */
final class MappingLoader {

    private static final String SPLIT_PLACEHOLDER = "{split}";
    private static final YAMLMapper YAML = new YAMLMapper();

    private MappingLoader() {
    }

    static MappingSpec load(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("映射文件不存在: " + file);
        }
        JsonNode root = YAML.readTree(file);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("映射 YAML 格式无效: " + file);
        }

        String format = requireText(root, "format", file);
        if (!"csv".equals(format)) {
            throw new IllegalArgumentException("当前仅支持 csv 映射，实际 format=" + format + " (" + file + ")");
        }

        JsonNode timeNode = root.path("time");
        TimeType timeType = parseTimeType(text(timeNode, "type"), file);
        String timeCol = requireText(timeNode, "column", file);
        String pattern = requireText(timeNode, "pattern", file);
        // 启动期即校验时间格式模式合法
        DateTimeFormatter.ofPattern(pattern);
        String tzText = text(timeNode, "timezone");
        ZoneId zone = tzText == null ? Hkt.ZONE : ZoneId.of(tzText);
        Grain grain = Grain.valueOf(requireText(timeNode, "grain", file).toUpperCase(Locale.ROOT));
        TimeSpec time = new TimeSpec(timeType, timeCol, pattern, zone, grain);

        JsonNode entityNode = root.path("entity");
        EntitySpec entity = new EntitySpec(
                requireText(entityNode, "type", file),
                requireText(entityNode, "column", file),
                parseAliases(entityNode.get("aliases"), file));

        SplitSpec splitBy = parseSplitBy(root.get("split_by"), file);

        Set<String> missingUpper = new LinkedHashSet<>();
        JsonNode missingNode = root.get("missing_values");
        if (missingNode != null && missingNode.isArray()) {
            for (JsonNode v : missingNode.values()) {
                missingUpper.add(v.asString().trim().toUpperCase(Locale.ROOT));
            }
        } else {
            missingUpper.add("N/A");
            missingUpper.add("-");
            missingUpper.add("");
        }

        List<MetricSpec> metrics = new ArrayList<>();
        for (JsonNode m : root.path("metrics").values()) {
            Map<String, String> attrs = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : m.path("attrs").properties()) {
                attrs.put(e.getKey(), e.getValue().asString());
            }
            MetricSpec metric = new MetricSpec(
                    requireText(m, "metric_id", file),
                    requireText(m, "column", file),
                    requireText(m, "unit", file),
                    text(m, "description"),
                    text(m, "strip_suffix"),
                    attrs);
            if (splitBy != null && !metric.metricId().contains(SPLIT_PLACEHOLDER)) {
                throw new IllegalArgumentException(
                        "配置了 split_by 时 metric_id 必须包含 '{split}': " + metric.metricId() + " (" + file + ")");
            }
            if (splitBy == null && metric.metricId().contains(SPLIT_PLACEHOLDER)) {
                throw new IllegalArgumentException(
                        "未配置 split_by 时 metric_id 不允许包含 '{split}': " + metric.metricId() + " (" + file + ")");
            }
            metrics.add(metric);
        }
        if (metrics.isEmpty()) {
            throw new IllegalArgumentException("映射文件缺少 metrics 定义: " + file);
        }

        return new MappingSpec(format, time, entity, splitBy, missingUpper, metrics);
    }

    private static TimeType parseTimeType(String raw, Path file) {
        if (raw == null || raw.isBlank()) {
            return TimeType.DATETIME;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "DATETIME" -> TimeType.DATETIME;
            case "DATE" -> TimeType.DATE;
            default -> throw new IllegalArgumentException(
                    "不支持的 time.type '" + raw + "'（仅支持 date/datetime）: " + file);
        };
    }

    private static Map<String, String> parseAliases(JsonNode node, Path file) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Map.of();
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("entity.aliases 必须为键值映射对象: " + file);
        }
        Map<String, String> aliases = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            String from = e.getKey() == null ? "" : e.getKey().trim();
            String to = e.getValue() == null || e.getValue().isNull() ? "" : e.getValue().asString().trim();
            if (from.isEmpty() || to.isEmpty()) {
                throw new IllegalArgumentException("entity.aliases 键值不能为空: " + file);
            }
            aliases.put(from, to);
        }
        return aliases;
    }

    private static SplitSpec parseSplitBy(JsonNode node, Path file) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("split_by 必须为对象: " + file);
        }
        String column = requireText(node, "column", file);
        JsonNode valuesNode = node.get("values");
        if (valuesNode == null || !valuesNode.isObject() || valuesNode.isEmpty()) {
            throw new IllegalArgumentException("split_by.values 必须为非空键值映射: " + file);
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : valuesNode.properties()) {
            String key = e.getKey() == null ? "" : e.getKey().trim();
            String suffix = e.getValue() == null || e.getValue().isNull() ? "" : e.getValue().asString().trim();
            if (key.isEmpty() || suffix.isEmpty()) {
                throw new IllegalArgumentException("split_by.values 键值不能为空: " + file);
            }
            values.put(key, suffix);
        }
        return new SplitSpec(column, values);
    }

    private static String requireText(JsonNode node, String field, Path file) {
        String v = text(node, field);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("映射文件缺少必填字段 '" + field + "': " + file);
        }
        return v;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
