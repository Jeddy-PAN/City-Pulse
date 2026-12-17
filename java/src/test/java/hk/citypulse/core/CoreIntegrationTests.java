package hk.citypulse.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hk.citypulse.TestcontainersConfiguration;
import hk.citypulse.core.api.CoreQuery;
import hk.citypulse.core.api.CoreWriter;
import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.core.api.ObservationQuery;
import hk.citypulse.core.api.ObservationRecord;
import hk.citypulse.shared.id.Uuid7;
import hk.citypulse.shared.time.Grain;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.DockerClientFactory;

/** Core 模块集成测试：维度注册、超表幂等 upsert 与过滤查询（P02 §1）。 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class CoreIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    CoreWriter writer;

    @Autowired
    CoreQuery query;

    @Test
    void upsertIsIdempotentAndQueryFiltersCorrectly() {
        MetricInfo temp = new MetricInfo("weather.temperature", "hko.regional_weather",
                "hko.regional_weather.temperature", "degC", Grain.MIN_10, "Air temperature");
        MetricInfo wind = new MetricInfo("weather.wind.speed", "hko.regional_weather",
                "hko.regional_weather.wind", "km/h", Grain.MIN_10, "10-minute mean wind speed");
        writer.ensureMetric(temp);
        writer.ensureMetric(wind);

        EntityInfo hko = EntityInfo.simple("weather_station", "HK Observatory");
        EntityInfo clk = EntityInfo.simple("weather_station", "Chek Lap Kok");
        writer.ensureEntities(List.of(hko, clk, hko));

        Instant t1 = Instant.parse("2026-12-15T15:40:00Z");
        Instant t2 = Instant.parse("2026-12-15T15:50:00Z");
        UUID file1 = Uuid7.next();
        UUID file2 = Uuid7.next();

        int written = writer.upsertObservations(List.of(
                new ObservationPoint(temp.metricId(), hko.entityId(), t1, Grain.MIN_10, 20.5, Map.of(), file1),
                new ObservationPoint(temp.metricId(), clk.entityId(), t1, Grain.MIN_10, 21.7, Map.of(), file1),
                new ObservationPoint(wind.metricId(), clk.entityId(), t1, Grain.MIN_10, 21.0,
                        Map.of("wind_direction", "East"), file1),
                new ObservationPoint(temp.metricId(), hko.entityId(), t2, Grain.MIN_10, 20.3, Map.of(), file1)));
        assertThat(written).isEqualTo(4);

        // 幂等覆盖同一主键
        writer.upsertObservations(List.of(
                new ObservationPoint(temp.metricId(), hko.entityId(), t1, Grain.MIN_10, 20.6, Map.of(), file2)));

        assertThat(query.listMetrics()).extracting(MetricInfo::metricId)
                .contains("weather.temperature", "weather.wind.speed");
        assertThat(query.listEntities("weather_station")).extracting(EntityInfo::entityId)
                .contains("weather_station:HK Observatory", "weather_station:Chek Lap Kok");
        assertThat(query.listEntities(null)).extracting(EntityInfo::entityId)
                .contains("weather_station:HK Observatory", "weather_station:Chek Lap Kok");

        // 半开区间 [t1, t2) 不包含 t2
        List<ObservationRecord> halfOpen = query.queryObservations(new ObservationQuery(
                "weather.temperature", List.of(hko.entityId()), t1, t2, Grain.MIN_10, 100));
        assertThat(halfOpen).hasSize(1);
        assertThat(halfOpen.get(0).value()).isEqualTo(20.6);
        assertThat(halfOpen.get(0).sourceFileId()).isEqualTo(file2);

        // 多站点 IN 查询 + 无时间/粒度过滤
        List<ObservationRecord> multiEntity = query.queryObservations(new ObservationQuery(
                "weather.temperature", List.of(hko.entityId(), clk.entityId()), null, null, null, 100));
        assertThat(multiEntity).hasSize(3);

        // 空 entityIds 查询全部站点
        List<ObservationRecord> allTemp = query.queryObservations(new ObservationQuery(
                "weather.temperature", List.of(), t1, t2.plusSeconds(1), Grain.MIN_10, 100));
        assertThat(allTemp).hasSize(3);

        List<ObservationRecord> clkWind = query.queryObservations(new ObservationQuery(
                "weather.wind.speed", List.of(clk.entityId()), t1, t2, Grain.MIN_10, 100));
        assertThat(clkWind).hasSize(1);
        assertThat(clkWind.get(0).attrs()).containsEntry("wind_direction", "East");

        // 各实体最新一条快照（DISTINCT ON）
        List<ObservationRecord> latestTemp = query.latestObservations("weather.temperature", Grain.MIN_10);
        assertThat(latestTemp).hasSize(2);
        assertThat(latestTemp).extracting(ObservationRecord::entityId)
                .containsExactly("weather_station:Chek Lap Kok", "weather_station:HK Observatory");
        assertThat(latestTemp.get(0).value()).isEqualTo(21.7);
        assertThat(latestTemp.get(1).ts()).isEqualTo(t2);
        assertThat(latestTemp.get(1).value()).isEqualTo(20.3);

        // 拒绝非有限数值
        assertThatThrownBy(() -> new ObservationPoint(
                temp.metricId(), hko.entityId(), t1, Grain.MIN_10, Double.NaN, Map.of(), file1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ObservationPoint(
                temp.metricId(), hko.entityId(), t1, Grain.MIN_10, Double.POSITIVE_INFINITY, Map.of(), file1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
