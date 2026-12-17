package hk.citypulse.catalog.internal;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import hk.citypulse.catalog.api.BackfillConfig;
import hk.citypulse.catalog.api.Classification;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.api.Schedule;
import hk.citypulse.catalog.api.SourceConfig;
import hk.citypulse.catalog.api.Validators;
import hk.citypulse.catalog.api.Variant;
import hk.citypulse.catalog.internal.CatalogSnapshot.DatasetEntry;
import hk.citypulse.catalog.internal.CatalogSnapshot.ResourceEntry;
import hk.citypulse.catalog.internal.CatalogSnapshot.SourceEntry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.scheduling.support.CronExpression;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * 读取并校验 {@code datasets/} 下的注册表 YAML（D01 §6）。
 * <ol>
 *   <li>每个文件按 {@code contracts/catalog/} 的 JSON Schema 校验；</li>
 *   <li>再做 Schema 表达不了的检查：ID 唯一、引用存在、cron / 时区 / 日期可解析、目录名与数据集 ID 一致等；</li>
 *   <li>收集全部问题后一次抛出 {@link CatalogConfigException}。</li>
 * </ol>
 * 只读文件，不访问数据库，可以在没有 Docker 的单元测试里用。
 */
public final class CatalogConfigReader {

    static final String SOURCES_FILE = "sources.yaml";
    static final String DATASET_FILE = "dataset.yaml";
    /** datasets/ 下不是数据集的目录。 */
    static final Set<String> NON_DATASET_DIRS = Set.of("reference");
    static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Hong_Kong");

    private final YAMLMapper yaml = new YAMLMapper();
    private final JsonMapper json = new JsonMapper();
    private final Schema sourcesSchema;
    private final Schema datasetSchema;

    public CatalogConfigReader(Path contractsRoot) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        this.sourcesSchema = loadSchema(registry, contractsRoot.resolve("sources.schema.json"));
        this.datasetSchema = loadSchema(registry, contractsRoot.resolve("dataset.schema.json"));
    }

    private Schema loadSchema(SchemaRegistry registry, Path file) {
        if (!Files.isRegularFile(file)) {
            throw new CatalogConfigException(List.of("找不到 JSON Schema: " + file.toAbsolutePath().normalize()));
        }
        JsonNode node = json.readTree(file);
        return registry.getSchema(SchemaLocation.of(file.toUri().toString()), node);
    }

    public CatalogSnapshot read(Path root) {
        if (!Files.isDirectory(root)) {
            throw new CatalogConfigException(List.of("注册表目录不存在: " + root.toAbsolutePath().normalize()));
        }
        List<String> problems = new ArrayList<>();
        List<SourceEntry> sources = readSources(root.resolve(SOURCES_FILE), problems);
        List<DatasetEntry> datasets = new ArrayList<>();
        List<ResourceEntry> resources = new ArrayList<>();
        for (Path dir : datasetDirs(root, problems)) {
            readDataset(dir, datasets, resources, problems);
        }
        checkReferences(sources, datasets, resources, problems);
        if (!problems.isEmpty()) {
            throw new CatalogConfigException(problems);
        }
        return new CatalogSnapshot(sources, datasets, resources, overallHash(sources, datasets, resources));
    }

    // ---------------------------------------------------------------- sources.yaml

    private List<SourceEntry> readSources(Path file, List<String> problems) {
        JsonNode root = readValidated(file, sourcesSchema, problems);
        if (root == null) {
            return List.of();
        }
        List<SourceEntry> out = new ArrayList<>();
        for (JsonNode n : root.path("sources").values()) {
            JsonNode rate = n.path("rate_limit");
            var config = new SourceConfig(
                    n.path("id").asString(),
                    strings(n.path("hosts")),
                    rate.path("rps").asDouble(),
                    rate.path("concurrency").asInt(),
                    n.path("tls_profile").asString(),
                    text(n, "user_agent"));
            String definition = json.writeValueAsString(n);
            out.add(new SourceEntry(config, definition, Hashing.sha256(definition)));
        }
        return out;
    }

    // ---------------------------------------------------------------- <dataset_id>/dataset.yaml

    private List<Path> datasetDirs(Path root, List<String> problems) {
        try (Stream<Path> children = Files.list(root)) {
            List<Path> dirs = children
                    .filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .filter(p -> !NON_DATASET_DIRS.contains(p.getFileName().toString()))
                    .sorted()
                    .toList();
            for (Path dir : dirs) {
                if (!Files.isRegularFile(dir.resolve(DATASET_FILE))) {
                    problems.add(label(dir) + ": 目录里没有 " + DATASET_FILE);
                }
            }
            return dirs.stream().filter(d -> Files.isRegularFile(d.resolve(DATASET_FILE))).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void readDataset(Path dir, List<DatasetEntry> datasets, List<ResourceEntry> resources,
                             List<String> problems) {
        Path file = dir.resolve(DATASET_FILE);
        JsonNode root = readValidated(file, datasetSchema, problems);
        if (root == null) {
            return;
        }
        String where = label(file);
        JsonNode ds = root.path("dataset");
        String datasetId = ds.path("id").asString();
        if (!dir.getFileName().toString().equals(datasetId)) {
            problems.add(where + ": 目录名 '" + dir.getFileName() + "' 与 dataset.id '" + datasetId + "' 不一致");
        }
        String dsDefinition = json.writeValueAsString(ds);
        datasets.add(new DatasetEntry(
                datasetId,
                text(ds, "ckan_id"),
                ds.path("provider").asString(),
                ds.path("title_en").asString(),
                ds.path("status").asString(),
                text(ds, "successor_id"),
                dsDefinition,
                Hashing.sha256(dsDefinition)));

        for (JsonNode r : root.path("resources").values()) {
            ResourceConfig config = toResource(r, datasetId, dir, where, problems);
            String definition = json.writeValueAsString(r);
            resources.add(new ResourceEntry(config, definition, Hashing.sha256(definition)));
        }
    }

    private ResourceConfig toResource(JsonNode r, String datasetId, Path dir, String where, List<String> problems) {
        String id = r.path("id").asString();
        String at = where + " 资源 " + id;
        if (!id.startsWith(datasetId + ".")) {
            problems.add(at + ": 资源 ID 必须以 '" + datasetId + ".' 开头（D01 §1.2）");
        }

        JsonNode c = r.path("classification");
        var classification = new Classification(
                enumOf(Classification.Shape.class, c.path("shape").asString()),
                enumOf(Classification.Publication.class, c.path("publication").asString()),
                enumOf(Classification.Access.class, c.path("access").asString()),
                enumOf(Classification.Backfill.class, c.path("backfill").asString()),
                c.has("revisions") ? enumOf(Classification.Revisions.class, c.path("revisions").asString()) : null);

        JsonNode s = r.path("schedule");
        String cron = text(s, "cron");
        if (cron != null && !CronExpression.isValidExpression(cron)) {
            problems.add(at + ": cron 表达式无效 '" + cron + "'（Spring 6 段格式：秒 分 时 日 月 周）");
        }
        var schedule = new Schedule(
                s.has("every") ? Durations.parse(s.path("every").asString()) : null,
                cron,
                zone(text(s, "tz"), at, problems),
                strings(s.path("partitions")),
                "daily".equals(text(s, "stop_after_new_content")));
        if (schedule.every() != null && !dividesHour(schedule.every())) {
            problems.add(at + ": every 必须能整除 1 小时（如 5m、10m、15m、30m、1h），当前 " + s.path("every").asString()
                    + "（P01 §2.8.1：计划时刻对齐网格）");
        }

        BackfillConfig backfill = null;
        if (r.has("backfill")) {
            JsonNode b = r.path("backfill");
            backfill = new BackfillConfig(text(b, "via"), date(text(b, "earliest"), at, problems), strings(b.path("window")));
        }

        List<Variant> variants = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : r.path("variants").properties()) {
            JsonNode v = e.getValue();
            variants.add(new Variant(e.getKey(), text(v, "url"), v.path("primary").asBoolean(false),
                    v.path("labels_only").asBoolean(false)));
        }
        long primaries = variants.stream().filter(Variant::primary).count();
        if (!variants.isEmpty() && primaries != 1) {
            problems.add(at + ": variants 里必须恰好有一个 primary（当前 " + primaries + " 个）");
        }

        Path mappingFile = null;
        String directMapping = text(r, "mapping");
        if (directMapping != null) {
            Path resolved = dir.resolve(directMapping).toAbsolutePath().normalize();
            if (!Files.isRegularFile(resolved)) {
                problems.add(at + ": 映射文件不存在 " + directMapping);
            } else {
                mappingFile = resolved;
            }
        }

        for (JsonNode sv : r.path("schema_versions").values()) {
            date(text(sv, "effective_from"), at, problems);
            String mapping = text(sv, "mapping");
            if (mapping != null && !Files.isRegularFile(dir.resolve(mapping))) {
                problems.add(at + ": 映射文件不存在 " + mapping);
            }
        }

        return new ResourceConfig(
                id,
                datasetId,
                r.path("source").asString(),
                text(r, "ckan_id"),
                text(r, "url"),
                text(r, "url_template"),
                r.path("format").asString(),
                text(r, "encoding"),
                classification,
                schedule,
                Durations.parse(r.path("freshness").path("expected_interval").asString()),
                backfill,
                variants,
                validators(r.path("validators"), classification.shape(), r.path("format").asString()),
                mappingFile);
    }

    /** 合并 validators 数组；snapshot 的 CSV 默认 min_records = 1（D02 §7）。 */
    private static Validators validators(JsonNode array, Classification.Shape shape, String format) {
        String expect = null;
        Integer minRecords = null;
        Long minSize = null;
        String recordsPath = null;
        for (JsonNode v : array.values()) {
            if (v.has("expect_content")) {
                expect = v.path("expect_content").asString();
            }
            if (v.has("min_records")) {
                minRecords = v.path("min_records").asInt();
            }
            if (v.has("min_size")) {
                minSize = (long) v.path("min_size").asInt();
            }
            if (v.has("records_path")) {
                recordsPath = v.path("records_path").asString();
            }
        }
        if (minRecords == null && shape == Classification.Shape.SNAPSHOT && "csv".equals(format)) {
            minRecords = 1;
        }
        return new Validators(expect, minRecords, minSize, recordsPath);
    }

    private static boolean dividesHour(java.time.Duration every) {
        long ms = every.toMillis();
        return ms > 0 && ms <= 3_600_000L && 3_600_000L % ms == 0;
    }

    // ---------------------------------------------------------------- 跨文件检查

    private void checkReferences(List<SourceEntry> sources, List<DatasetEntry> datasets,
                                 List<ResourceEntry> resources, List<String> problems) {
        Set<String> sourceIds = new HashSet<>();
        for (SourceEntry s : sources) {
            if (!sourceIds.add(s.config().id())) {
                problems.add(SOURCES_FILE + ": 源站 ID 重复 '" + s.config().id() + "'");
            }
        }
        Set<String> datasetIds = new HashSet<>();
        for (DatasetEntry d : datasets) {
            if (!datasetIds.add(d.id())) {
                problems.add("数据集 ID 重复 '" + d.id() + "'");
            }
        }
        for (DatasetEntry d : datasets) {
            if (d.successorId() != null && !datasetIds.contains(d.successorId())) {
                problems.add("数据集 " + d.id() + ": successor_id 指向不存在的数据集 '" + d.successorId() + "'");
            }
        }
        Set<String> resourceIds = new HashSet<>();
        for (ResourceEntry e : resources) {
            ResourceConfig r = e.config();
            if (!resourceIds.add(r.id())) {
                problems.add("资源 ID 重复 '" + r.id() + "'");
            }
            if (!sourceIds.contains(r.sourceId())) {
                problems.add("资源 " + r.id() + ": 未知的源站 '" + r.sourceId() + "'");
            }
            if (r.backfill() != null && r.backfill().via() != null && !sourceIds.contains(r.backfill().via())) {
                problems.add("资源 " + r.id() + ": backfill.via 是未知的源站 '" + r.backfill().via() + "'");
            }
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 读 YAML 并按 Schema 校验；有问题时记录并返回 null，不再往下解析这个文件。 */
    private JsonNode readValidated(Path file, Schema schema, List<String> problems) {
        String where = label(file);
        if (!Files.isRegularFile(file)) {
            problems.add(where + ": 文件不存在");
            return null;
        }
        JsonNode node;
        try {
            node = yaml.readTree(file);
        } catch (JacksonException e) {
            problems.add(where + ": YAML 无法解析：" + e.getMessage());
            return null;
        }
        if (node == null || !node.isObject()) {
            problems.add(where + ": 内容为空或不是对象");
            return null;
        }
        List<com.networknt.schema.Error> errors = schema.validate(node);
        for (com.networknt.schema.Error error : errors) {
            problems.add(where + " " + error.getInstanceLocation() + ": " + error.getMessage());
        }
        return errors.isEmpty() ? node : null;
    }

    private static String label(Path p) {
        Path parent = p.getParent();
        return parent == null ? p.toString() : parent.getFileName() + "/" + p.getFileName();
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static List<String> strings(JsonNode array) {
        return array.values().stream().map(JsonNode::asString).toList();
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
    }

    private static ZoneId zone(String tz, String at, List<String> problems) {
        if (tz == null) {
            return DEFAULT_ZONE;
        }
        try {
            return ZoneId.of(tz);
        } catch (DateTimeException e) {
            problems.add(at + ": 时区无效 '" + tz + "'");
            return DEFAULT_ZONE;
        }
    }

    private static LocalDate date(String text, String at, List<String> problems) {
        if (text == null) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException e) {
            problems.add(at + ": 日期无效 '" + text + "'");
            return null;
        }
    }

    private static String overallHash(List<SourceEntry> s, List<DatasetEntry> d, List<ResourceEntry> r) {
        String joined = Stream.of(
                        s.stream().map(e -> "S:" + e.config().id() + ":" + e.contentHash()),
                        d.stream().map(e -> "D:" + e.id() + ":" + e.contentHash()),
                        r.stream().map(e -> "R:" + e.config().id() + ":" + e.contentHash()))
                .flatMap(x -> x)
                .sorted()
                .collect(Collectors.joining("\n"));
        return Hashing.sha256(joined);
    }
}
