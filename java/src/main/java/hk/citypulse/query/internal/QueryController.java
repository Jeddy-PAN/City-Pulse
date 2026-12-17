package hk.citypulse.query.internal;

import hk.citypulse.core.api.CoreQuery;
import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationQuery;
import hk.citypulse.core.api.ObservationRecord;
import hk.citypulse.shared.time.Grain;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 对外只读查询接口（P02 §3.2）：指标目录、观测实体与单指标时序查询。
 */
@RestController
@RequestMapping("/api/v1")
class QueryController {

    private static final Duration DEFAULT_WINDOW = Duration.ofHours(24);

    private final CoreQuery coreQuery;
    private final Clock clock;

    @Autowired
    QueryController(CoreQuery coreQuery) {
        this(coreQuery, Clock.systemUTC());
    }

    QueryController(CoreQuery coreQuery, Clock clock) {
        this.coreQuery = coreQuery;
        this.clock = clock;
    }

    @GetMapping("/metrics")
    MetricsResponse listMetrics() {
        List<MetricInfo> items = coreQuery.listMetrics();
        return new MetricsResponse(items.size(), items);
    }

    @GetMapping("/entities")
    EntitiesResponse listEntities(@RequestParam(required = false) String type) {
        String normalizedType = (type == null || type.isBlank()) ? null : type.trim();
        List<EntityInfo> items = coreQuery.listEntities(normalizedType);
        return new EntitiesResponse(items.size(), items);
    }

    @GetMapping("/observations")
    ObservationsResponse queryObservations(
            @RequestParam String metric,
            @RequestParam(required = false) List<String> entity,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String grain,
            @RequestParam(required = false) Integer limit) {
        if (metric == null || metric.isBlank()) {
            throw new IllegalArgumentException("metric 不能为空");
        }
        Instant effectiveTo = to != null ? to : clock.instant();
        Instant effectiveFrom = from != null ? from : effectiveTo.minus(DEFAULT_WINDOW);
        if (!effectiveFrom.isBefore(effectiveTo)) {
            throw new IllegalArgumentException("from 必须早于 to");
        }

        Grain effectiveGrain = parseGrain(grain);
        int effectiveLimit = parseLimit(limit);
        List<String> entityIds = entity == null
                ? List.of()
                : entity.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();

        List<ObservationRecord> records = coreQuery.queryObservations(new ObservationQuery(
                metric.trim(), entityIds, effectiveFrom, effectiveTo, effectiveGrain, effectiveLimit));
        List<ObservationItem> items = toItems(records);
        return new ObservationsResponse(metric.trim(), effectiveGrain, effectiveFrom, effectiveTo, items.size(), items);
    }

    @GetMapping("/latest")
    LatestResponse latestObservations(
            @RequestParam String metric,
            @RequestParam(required = false) String grain) {
        if (metric == null || metric.isBlank()) {
            throw new IllegalArgumentException("metric 不能为空");
        }
        Grain effectiveGrain = parseGrain(grain);
        List<ObservationRecord> records = coreQuery.latestObservations(metric.trim(), effectiveGrain);
        Instant latestTs = records.stream()
                .map(ObservationRecord::ts)
                .max(Instant::compareTo)
                .orElse(null);
        List<ObservationItem> items = toItems(records);
        return new LatestResponse(metric.trim(), effectiveGrain, latestTs, items.size(), items);
    }

    private static List<ObservationItem> toItems(List<ObservationRecord> records) {
        return records.stream()
                .map(r -> new ObservationItem(r.ts(), r.entityId(), r.value(), r.attrs(), r.sourceFileId()))
                .toList();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<Map<String, String>> missingParam(MissingServletRequestParameterException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "缺少必填参数: " + e.getParameterName()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Map<String, String>> invalidParamType(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "参数格式无效: " + e.getName()));
    }

    private static Grain parseGrain(String grain) {
        if (grain == null || grain.isBlank()) {
            return Grain.MIN_10;
        }
        try {
            return Grain.valueOf(grain.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的 grain: " + grain);
        }
    }

    private static int parseLimit(Integer limit) {
        if (limit == null) {
            return ObservationQuery.DEFAULT_LIMIT;
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        return Math.min(limit, ObservationQuery.MAX_LIMIT);
    }

    record MetricsResponse(int count, List<MetricInfo> items) {
    }

    record EntitiesResponse(int count, List<EntityInfo> items) {
    }

    record ObservationsResponse(
            String metricId,
            Grain grain,
            Instant from,
            Instant to,
            int count,
            List<ObservationItem> items) {
    }

    record LatestResponse(
            String metricId,
            Grain grain,
            Instant latestTs,
            int count,
            List<ObservationItem> items) {
    }

    record ObservationItem(
            Instant ts,
            String entityId,
            double value,
            Map<String, String> attrs,
            UUID sourceFileId) {
    }
}
