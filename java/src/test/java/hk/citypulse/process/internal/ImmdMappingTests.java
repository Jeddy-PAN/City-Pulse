package hk.citypulse.process.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.process.internal.CsvMapper.MappingResult;
import hk.citypulse.process.internal.MappingSpec.TimeType;
import hk.citypulse.shared.id.Uuid7;
import hk.citypulse.shared.time.Grain;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** immd.daily_passenger 映射配置与通用 date/aliases/split_by/千分位单测（不需要 Docker）。 */
class ImmdMappingTests {

    private static final Path IMMD_MAPPING = Path.of("../datasets/immd.daily_passenger/mappings/main.yaml");
    private static final String DATASET_ID = "immd.daily_passenger";
    private static final String RESOURCE_ID = "immd.daily_passenger.main";

    @Test
    void loadsRepositoryConfigAndMapsDateAliasesSplitByCommasAndTrailingColumns() {
        MappingSpec spec = MappingLoader.load(IMMD_MAPPING);
        assertThat(spec.time().type()).isEqualTo(TimeType.DATE);
        assertThat(spec.time().grain()).isEqualTo(Grain.DAY);
        assertThat(spec.entity().type()).isEqualTo("control_point");
        assertThat(spec.entity().aliases())
                .containsEntry("Macau Ferry Terminal", "Macao Ferry Terminal")
                .containsEntry("Lok Ma Chau", "Huanggang");
        assertThat(spec.splitBy()).isNotNull();
        assertThat(spec.splitBy().values())
                .containsEntry("Arrival", "arrival")
                .containsEntry("Departure", "departure");

        // 真实格式：UTF-8 BOM + CRLF + 行尾多余空逗号 + 逗号空白行 + 千分位逗号 + 缺测 + 别名 + 支线独立保留
        String csv = "\uFEFF"
                + "Date,Control Point,Arrival / Departure,Hong Kong Residents,Mainland Visitors,Other Visitors,Total,\r\n"
                + "01-01-2026,Airport,Arrival,\"12,345\",\"4,567\",890,\"17,802\",\r\n"
                + "01-01-2026,Macau Ferry Terminal,Departure,100,200,N/A,300,\r\n"
                + "01-01-2026,Lok Ma Chau,Arrival,500,-,,500,\r\n"
                + "01-01-2026,Lok Ma Chau Spur Line,Departure,\"1,000\",2000,300,\"3,300\",\r\n"
                + ",,,,,,,\r\n"
                + "\r\n";

        UUID fileId = Uuid7.next();
        MappingResult r = CsvMapper.map(DATASET_ID, RESOURCE_ID, "utf-8",
                spec, fileId, csv.getBytes(StandardCharsets.UTF_8));

        assertThat(r.rowsRead()).isEqualTo(4);
        assertThat(r.metrics()).extracting(MetricInfo::metricId).containsExactly(
                "border.passengers.arrival.hk_residents",
                "border.passengers.arrival.mainland_visitors",
                "border.passengers.arrival.other_visitors",
                "border.passengers.arrival.total",
                "border.passengers.departure.hk_residents",
                "border.passengers.departure.mainland_visitors",
                "border.passengers.departure.other_visitors",
                "border.passengers.departure.total");

        assertThat(r.entities()).extracting(EntityInfo::entityId).containsExactly(
                "control_point:Airport",
                "control_point:Macao Ferry Terminal",
                "control_point:Huanggang",
                "control_point:Lok Ma Chau Spur Line");

        // 2026-01-01 00:00:00 HKT == 2025-12-31T16:00:00Z
        Instant expectedTs = Instant.parse("2025-12-31T16:00:00Z");

        // Airport (4) + Macao Ferry Terminal (3, N/A skipped) + Huanggang (2, - and empty skipped) + Spur Line (4) = 13
        assertThat(r.points()).hasSize(13);

        ObservationPoint airportTotal = r.points().stream()
                .filter(p -> "control_point:Airport".equals(p.entityId())
                        && "border.passengers.arrival.total".equals(p.metricId()))
                .findFirst()
                .orElseThrow();
        assertThat(airportTotal.ts()).isEqualTo(expectedTs);
        assertThat(airportTotal.grain()).isEqualTo(Grain.DAY);
        assertThat(airportTotal.value()).isEqualTo(17802.0);
        assertThat(airportTotal.sourceFileId()).isEqualTo(fileId);

        assertThat(r.points().stream()
                .filter(p -> "control_point:Macao Ferry Terminal".equals(p.entityId()))
                .map(ObservationPoint::metricId))
                .containsExactlyInAnyOrder(
                        "border.passengers.departure.hk_residents",
                        "border.passengers.departure.mainland_visitors",
                        "border.passengers.departure.total");
    }

    @Test
    void rejectsUnknownSplitByValue() {
        MappingSpec spec = MappingLoader.load(IMMD_MAPPING);
        String csv = """
                Date,Control Point,Arrival / Departure,Hong Kong Residents,Mainland Visitors,Other Visitors,Total
                01-01-2026,Airport,Transit,10,20,30,60
                """;
        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> CsvMapper.map(DATASET_ID, RESOURCE_ID, "utf-8", spec, Uuid7.next(), bytes))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Transit");
    }

    @Test
    void rejectsInvalidTimeTypeAndMissingSplitPlaceholder(@TempDir Path dir) throws IOException {
        Path badTime = dir.resolve("bad-time.yaml");
        Files.writeString(badTime, """
                format: csv
                time:
                  type: epoch
                  column: Date
                  pattern: dd-MM-yyyy
                  grain: DAY
                entity:
                  type: control_point
                  column: Control Point
                metrics:
                  - metric_id: border.total
                    column: Total
                    unit: persons
                """);
        assertThatThrownBy(() -> MappingLoader.load(badTime))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("time.type");

        Path missingPlaceholder = dir.resolve("missing-split.yaml");
        Files.writeString(missingPlaceholder, """
                format: csv
                time:
                  type: date
                  column: Date
                  pattern: dd-MM-yyyy
                  grain: DAY
                entity:
                  type: control_point
                  column: Control Point
                split_by:
                  column: Direction
                  values:
                    Arrival: arrival
                metrics:
                  - metric_id: border.total
                    column: Total
                    unit: persons
                """);
        assertThatThrownBy(() -> MappingLoader.load(missingPlaceholder))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("{split}");
    }
}
