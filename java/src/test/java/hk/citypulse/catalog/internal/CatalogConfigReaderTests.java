package hk.citypulse.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.catalog.api.Classification;
import hk.citypulse.catalog.api.ResourceConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 读取和校验注册表 YAML。不需要 Docker。 */
class CatalogConfigReaderTests {

    /** Maven 的工作目录是 java/，仓库根目录在上一级。 */
    static final Path REPO_DATASETS = Path.of("../datasets");
    static final Path CONTRACTS = Path.of("../contracts/catalog");

    final CatalogConfigReader reader = new CatalogConfigReader(CONTRACTS);

    // ---------------------------------------------------------------- 仓库里的真实配置

    @Test
    void readsRepositoryConfig() {
        CatalogSnapshot s = reader.read(REPO_DATASETS);

        assertThat(s.sources()).hasSize(6);
        assertThat(s.datasets()).extracting(CatalogSnapshot.DatasetEntry::id)
                .containsExactlyInAnyOrder("hko.regional_weather", "immd.daily_passenger");
        assertThat(s.resources()).hasSize(6);

        ResourceConfig temperature = resource(s, "hko.regional_weather.temperature");
        assertThat(temperature.sourceId()).isEqualTo("hko");
        assertThat(temperature.schedule().every()).isEqualTo(Duration.ofMinutes(10));
        assertThat(temperature.classification().backfill()).isEqualTo(Classification.Backfill.ARCHIVE);
        assertThat(temperature.backfill().via()).isEqualTo("datagovhk_archive");
        assertThat(temperature.primaryVariant()).isEqualTo("en");

        ResourceConfig visibility = resource(s, "hko.regional_weather.visibility");
        assertThat(visibility.classification().access()).isEqualTo(Classification.Access.STATIC_FILE);
        assertThat(visibility.classification().backfill()).isEqualTo(Classification.Backfill.NONE);
        assertThat(visibility.backfill()).isNull();

        ResourceConfig immd = resource(s, "immd.daily_passenger.main");
        assertThat(immd.sourceId()).isEqualTo("immd");
        assertThat(immd.classification().publication()).isEqualTo(Classification.Publication.CUMULATIVE);
        assertThat(immd.classification().backfill()).isEqualTo(Classification.Backfill.SELF_CONTAINED);
        assertThat(immd.primaryVariant()).isEqualTo("en");
        assertThat(immd.mappingFile()).isNotNull();
    }

    @Test
    void snapshotCsvDefaultsToOneRecord() {
        ResourceConfig temperature = resource(reader.read(REPO_DATASETS), "hko.regional_weather.temperature");

        assertThat(temperature.validators().expectContent()).isEqualTo("csv");
        assertThat(temperature.validators().minRecords()).isEqualTo(1);
    }

    @Test
    void rejectsEveryNotDividingHour(@TempDir Path root) throws IOException {
        write(root, VALID_SOURCES, dataset("hko", "{ every: 7m }", ""));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("every 必须能整除 1 小时");
    }

    @Test
    void sameConfigGivesSameHash() {
        assertThat(reader.read(REPO_DATASETS).contentHash()).isEqualTo(reader.read(REPO_DATASETS).contentHash());
    }

    // ---------------------------------------------------------------- 不合法的配置

    @Test
    void rejectsSchemaViolation(@TempDir Path root) throws IOException {
        // static_file 不允许有 url_template（D01 §7.2 约束表）
        write(root, VALID_SOURCES, dataset("hko", "{ every: 10m }",
                "    url_template: https://example.org/a.csv?d={date}\n"));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("test.sample/dataset.yaml");
    }

    @Test
    void rejectsUnknownKey(@TempDir Path root) throws IOException {
        write(root, VALID_SOURCES, dataset("hko", "{ every: 10m }", "    freshnes: { expected_interval: 10m }\n"));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("freshnes");
    }

    @Test
    void rejectsUnknownSource(@TempDir Path root) throws IOException {
        write(root, VALID_SOURCES, dataset("no_such_source", "{ every: 10m }", ""));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("未知的源站 'no_such_source'");
    }

    @Test
    void rejectsInvalidCron(@TempDir Path root) throws IOException {
        write(root, VALID_SOURCES, dataset("hko", "{ cron: \"0 99 6 * * *\" }", ""));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("cron 表达式无效");
    }

    @Test
    void rejectsDirectoryNameMismatch(@TempDir Path root) throws IOException {
        write(root, VALID_SOURCES, dataset("hko", "{ every: 10m }", ""));
        Files.move(root.resolve("test.sample"), root.resolve("test.other"));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("目录名 'test.other' 与 dataset.id 'test.sample' 不一致");
    }

    @Test
    void reportsAllProblemsAtOnce(@TempDir Path root) throws IOException {
        write(root, VALID_SOURCES, dataset("no_such_source", "{ cron: \"0 99 6 * * *\" }", ""));

        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOfSatisfying(CatalogConfigException.class,
                        e -> assertThat(e.problems()).hasSize(2));
    }

    @Test
    void rejectsMissingSourcesFile(@TempDir Path root) {
        assertThatThrownBy(() -> reader.read(root))
                .isInstanceOf(CatalogConfigException.class)
                .hasMessageContaining("sources.yaml: 文件不存在");
    }

    // ---------------------------------------------------------------- 工具

    static final String VALID_SOURCES = """
            sources:
              - id: hko
                hosts: [data.weather.gov.hk]
                rate_limit: { rps: 1, concurrency: 1 }
                tls_profile: default
            """;

    /** 一个最小的合法数据集；extra 会追加到唯一资源的末尾（每行 4 个空格缩进）。 */
    static String dataset(String source, String schedule, String extra) {
        return """
                dataset:
                  id: test.sample
                  provider: test
                  title_en: Sample
                  status: active
                resources:
                  - id: test.sample.main
                    source: %s
                    url: https://example.org/a.csv
                    format: csv
                    classification: { shape: snapshot, publication: overwrite, access: static_file, backfill: none }
                    schedule: %s
                    freshness: { expected_interval: 10m }
                """.formatted(source, schedule) + extra;
    }

    static void write(Path root, String sources, String dataset) throws IOException {
        Files.writeString(root.resolve("sources.yaml"), sources);
        Path dir = Files.createDirectories(root.resolve("test.sample"));
        Files.writeString(dir.resolve("dataset.yaml"), dataset);
    }

    static ResourceConfig resource(CatalogSnapshot s, String id) {
        return s.resources().stream().map(CatalogSnapshot.ResourceEntry::config)
                .filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }
}
