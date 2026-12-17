package hk.citypulse.process.internal;

import hk.citypulse.process.internal.MappingSpec.EntitySpec;
import hk.citypulse.process.internal.MappingSpec.MetricSpec;
import hk.citypulse.process.internal.MappingSpec.TimeSpec;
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
        String timeCol = requireText(timeNode, "column", file);
        String pattern = requireText(timeNode, "pattern", file);
        // 启动期即校验时间格式模式合法
        DateTimeFormatter.ofPattern(pattern);
        String tzText = text(timeNode, "timezone");
        ZoneId zone = tzText == null ? Hkt.ZONE : ZoneId.of(tzText);
        Grain grain = Grain.valueOf(requireText(timeNode, "grain", file).toUpperCase(Locale.ROOT));
        TimeSpec time = new TimeSpec(timeCol, pattern, zone, grain);

        JsonNode entityNode = root.path("entity");
        EntitySpec entity = new EntitySpec(
                requireText(entityNode, "type", file),
                requireText(entityNode, "column", file));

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
            metrics.add(new MetricSpec(
                    requireText(m, "metric_id", file),
                    requireText(m, "column", file),
                    requireText(m, "unit", file),
                    text(m, "description"),
                    text(m, "strip_suffix"),
                    attrs));
        }
        if (metrics.isEmpty()) {
            throw new IllegalArgumentException("映射文件缺少 metrics 定义: " + file);
        }

        return new MappingSpec(format, time, entity, missingUpper, metrics);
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
