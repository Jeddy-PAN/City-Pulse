package hk.citypulse.process.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.process.internal.CsvMapper.MappingResult;
import hk.citypulse.shared.id.Uuid7;
import hk.citypulse.shared.time.Grain;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 5 个真实天气资源映射配置与 CSV 解码单测（不需要 Docker）。 */
class WeatherMappingTests {

    private static final Path MAPPINGS_DIR = Path.of("../datasets/hko.regional_weather/mappings");
    private static final String DATASET_ID = "hko.regional_weather";

    @Test
    void mapsTemperatureAndSkipsMissingWithoutZeroFill() {
        MappingSpec spec = MappingLoader.load(MAPPINGS_DIR.resolve("temperature.yaml"));
        String csv = """
                Date time,Automatic Weather Station,Air Temperature(degree Celsius)
                202612160000,HK Observatory,20.6
                202612160000,Tai Mo Shan,N/A
                202612160000,Cheung Chau,-
                202612160000,Happy Valley,
                """;
        UUID fileId = Uuid7.next();

        MappingResult r = CsvMapper.map(DATASET_ID, "hko.regional_weather.temperature", "utf-8",
                spec, fileId, csv.getBytes(StandardCharsets.UTF_8));

        assertThat(r.rowsRead()).isEqualTo(4);
        assertThat(r.metrics()).singleElement().satisfies(m -> {
            assertThat(m.metricId()).isEqualTo("weather.temperature");
            assertThat(m.unit()).isEqualTo("degC");
            assertThat(m.grain()).isEqualTo(Grain.MIN_10);
        });
        assertThat(r.entities()).hasSize(4);
        assertThat(r.points()).singleElement().satisfies(p -> {
            assertThat(p.metricId()).isEqualTo("weather.temperature");
            assertThat(p.entityId()).isEqualTo("weather_station:HK Observatory");
            // 2026-12-16 00:00 HKT == 2026-12-15 16:00 UTC
            assertThat(p.ts()).isEqualTo(Instant.parse("2026-12-15T16:00:00Z"));
            assertThat(p.value()).isEqualTo(20.6);
            assertThat(p.sourceFileId()).isEqualTo(fileId);
        });
    }

    @Test
    void mapsHumidityAndPressure() {
        MappingSpec humSpec = MappingLoader.load(MAPPINGS_DIR.resolve("humidity.yaml"));
        String humCsv = """
                Date time,Automatic Weather Station,Relative Humidity(percent)
                202612160010,Chek Lap Kok,68
                202612160010,Kai Tak,N/A
                """;
        MappingResult humRes = CsvMapper.map(DATASET_ID, "hko.regional_weather.humidity", "utf-8",
                humSpec, Uuid7.next(), humCsv.getBytes(StandardCharsets.UTF_8));
        assertThat(humRes.points()).singleElement().satisfies(p -> {
            assertThat(p.metricId()).isEqualTo("weather.humidity");
            assertThat(p.value()).isEqualTo(68.0);
            assertThat(p.ts()).isEqualTo(Instant.parse("2026-12-15T16:10:00Z"));
        });

        MappingSpec presSpec = MappingLoader.load(MAPPINGS_DIR.resolve("pressure.yaml"));
        String presCsv = """
                Date time,Automatic Weather Station,Mean Sea Level Pressure(hPa)
                202612160010,HK Observatory,1021.1
                202612160010,Peng Chau,N/A
                """;
        MappingResult presRes = CsvMapper.map(DATASET_ID, "hko.regional_weather.pressure", "utf-8",
                presSpec, Uuid7.next(), presCsv.getBytes(StandardCharsets.UTF_8));
        assertThat(presRes.points()).singleElement().satisfies(p -> {
            assertThat(p.metricId()).isEqualTo("weather.pressure");
            assertThat(p.value()).isEqualTo(1021.1);
        });
    }

    @Test
    void mapsWindSplitsIntoTwoMetricsAndHandlesDirectionAttrs() {
        MappingSpec spec = MappingLoader.load(MAPPINGS_DIR.resolve("wind.yaml"));
        String csv = """
                Date time,Automatic Weather Station,10-Minute Mean Wind Direction(Compass points),10-Minute Mean Speed(km/hour),10-Minute Maximum Gust(km/hour)
                202612160000,Central Pier,East,24,40
                202612160000,Sha Tin,Calm,2, 
                202612160000,Tai Po,Variable,5,N/A
                202612160000,Waglan Island,N/A,12,18
                202612160000,Broken Station,N/A,N/A,N/A
                """;

        MappingResult r = CsvMapper.map(DATASET_ID, "hko.regional_weather.wind", "utf-8",
                spec, Uuid7.next(), csv.getBytes(StandardCharsets.UTF_8));

        assertThat(r.rowsRead()).isEqualTo(5);
        assertThat(r.points()).hasSize(6);

        ObservationPoint pierSpeed = r.points().get(0);
        assertThat(pierSpeed.metricId()).isEqualTo("weather.wind.speed");
        assertThat(pierSpeed.entityId()).isEqualTo("weather_station:Central Pier");
        assertThat(pierSpeed.value()).isEqualTo(24.0);
        assertThat(pierSpeed.attrs()).containsEntry("wind_direction", "East");

        ObservationPoint pierGust = r.points().get(1);
        assertThat(pierGust.metricId()).isEqualTo("weather.wind.gust");
        assertThat(pierGust.value()).isEqualTo(40.0);
        assertThat(pierGust.attrs()).containsEntry("wind_direction", "East");

        ObservationPoint shaTinSpeed = r.points().get(2);
        assertThat(shaTinSpeed.attrs()).containsEntry("wind_direction", "Calm");

        ObservationPoint taiPoSpeed = r.points().get(3);
        assertThat(taiPoSpeed.attrs()).containsEntry("wind_direction", "Variable");

        // 风向为 N/A 时不写入 attrs
        ObservationPoint waglanSpeed = r.points().get(4);
        assertThat(waglanSpeed.entityId()).isEqualTo("weather_station:Waglan Island");
        assertThat(waglanSpeed.attrs()).isEmpty();
    }

    @Test
    void mapsVisibilityWithBomQuotesAndKmSuffix() {
        MappingSpec spec = MappingLoader.load(MAPPINGS_DIR.resolve("visibility.yaml"));
        String csv = "\uFEFF\"Date time\",\"Automatic Weather Station\",\"10 minute mean visibility\"\r\n"
                + "202612170750,Central,\"28 km\"\r\n"
                + "202612170750,\"Chek Lap Kok\",\"30 km\"\r\n"
                + "202612170750,\"Waglan Island\",\"N/A\"\r\n";

        MappingResult r = CsvMapper.map(DATASET_ID, "hko.regional_weather.visibility", "utf-8",
                spec, Uuid7.next(), csv.getBytes(StandardCharsets.UTF_8));

        assertThat(r.rowsRead()).isEqualTo(3);
        assertThat(r.points()).hasSize(2);
        assertThat(r.points().get(0).metricId()).isEqualTo("weather.visibility");
        assertThat(r.points().get(0).entityId()).isEqualTo("weather_station:Central");
        assertThat(r.points().get(0).value()).isEqualTo(28.0);
        assertThat(r.points().get(1).entityId()).isEqualTo("weather_station:Chek Lap Kok");
        assertThat(r.points().get(1).value()).isEqualTo(30.0);
    }

    @Test
    void rejectsMissingRequiredColumnAndInvalidNumber() {
        MappingSpec spec = MappingLoader.load(MAPPINGS_DIR.resolve("temperature.yaml"));

        byte[] missingCol = "Date time,Automatic Weather Station,Wrong Col\n202612160000,HK Observatory,20.5\n"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> CsvMapper.map(DATASET_ID, "hko.regional_weather.temperature", "utf-8",
                spec, Uuid7.next(), missingCol))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少必需列");

        byte[] badNum = ("Date time,Automatic Weather Station,Air Temperature(degree Celsius)\n"
                + "202612160000,HK Observatory,not_a_number\n").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> CsvMapper.map(DATASET_ID, "hko.regional_weather.temperature", "utf-8",
                spec, Uuid7.next(), badNum))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无法解析");
    }
}
