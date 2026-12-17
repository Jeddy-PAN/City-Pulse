package hk.citypulse.query.internal;

import hk.citypulse.query.internal.MartQuery.AnalysisRunItem;
import hk.citypulse.query.internal.MartQuery.AnomalyItem;
import hk.citypulse.query.internal.MartQuery.BorderDailyFlowItem;
import hk.citypulse.query.internal.MartQuery.DailySummaryItem;
import hk.citypulse.query.internal.MartQuery.UhiItem;
import hk.citypulse.shared.time.Grain;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 只读城市洞察分析 API（/api/v1/analytics/*，P05 §2.1）。 */
@RestController
@RequestMapping("/api/v1/analytics")
class AnalyticsController {

    private static final int DEFAULT_UHI_LIMIT = 2000;
    private static final int MAX_UHI_LIMIT = 10000;
    private static final int DEFAULT_ANOMALY_LIMIT = 200;
    private static final int MAX_ANOMALY_LIMIT = 2000;
    private static final int DEFAULT_SUMMARY_LIMIT = 200;
    private static final int MAX_SUMMARY_LIMIT = 1000;
    private static final int MAX_AVAILABLE_DAYS = 30;
    private static final int DEFAULT_RUNS_LIMIT = 10;
    private static final int MAX_RUNS_LIMIT = 50;
    private static final int DEFAULT_BORDER_DAYS = 90;
    private static final int MAX_BORDER_DAYS = 2500;

    private static final Set<String> ALLOWED_DETECTORS = Set.of("spatial_mad", "temporal_jump");
    private static final Set<String> ALLOWED_SEVERITIES = Set.of("info", "warning", "critical");

    private final MartQuery mart;
    private final Clock clock;

    @Autowired
    AnalyticsController(MartQuery mart) {
        this(mart, Clock.systemUTC());
    }

    AnalyticsController(MartQuery mart, Clock clock) {
        this.mart = mart;
        this.clock = clock;
    }

    @GetMapping("/uhi")
    UhiResponse uhi(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String grain,
            @RequestParam(required = false) Integer limit) {
        Grain parsedGrain = parseGrain(grain);
        int parsedLimit = parseLimit(limit, DEFAULT_UHI_LIMIT, MAX_UHI_LIMIT);
        Window window = resolveWindow(from, to, () -> mart.findLatestUhiTs(parsedGrain).orElse(null));
        List<UhiItem> items = mart.queryUhi(parsedGrain, window.from(), window.to(), parsedLimit);
        return new UhiResponse(parsedGrain, window.from(), window.to(), items.size(), items);
    }

    @GetMapping("/anomalies")
    AnomaliesResponse anomalies(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String detector,
            @RequestParam(required = false) String severity,
            @RequestParam(defaultValue = "false") boolean excludeMountain,
            @RequestParam(required = false) Integer limit) {
        String normalizedMetric = normalizeOptional(metric);
        String normalizedDetector = parseAllowed(detector, ALLOWED_DETECTORS, "detector");
        String normalizedSeverity = parseAllowed(severity, ALLOWED_SEVERITIES, "severity");
        int parsedLimit = parseLimit(limit, DEFAULT_ANOMALY_LIMIT, MAX_ANOMALY_LIMIT);
        Window window = resolveWindow(from, to, () -> mart.findLatestAnomalyTs().orElse(null));
        List<AnomalyItem> items = mart.queryAnomalies(
                window.from(),
                window.to(),
                normalizedMetric,
                normalizedDetector,
                normalizedSeverity,
                excludeMountain,
                parsedLimit);
        return new AnomaliesResponse(window.from(), window.to(), items.size(), items);
    }

    @GetMapping("/daily-summary")
    DailySummaryResponse dailySummary(
            @RequestParam String metric,
            @RequestParam(required = false) LocalDate day,
            @RequestParam(required = false) Integer limit) {
        if (metric == null || metric.isBlank()) {
            throw new IllegalArgumentException("metric 不能为空");
        }
        String metricId = metric.trim();
        int parsedLimit = parseLimit(limit, DEFAULT_SUMMARY_LIMIT, MAX_SUMMARY_LIMIT);
        List<LocalDate> availableDays = mart.findAvailableSummaryDays(metricId, MAX_AVAILABLE_DAYS);
        LocalDate targetDay = day != null
                ? day
                : (availableDays.isEmpty() ? null : availableDays.getFirst());
        List<DailySummaryItem> items = targetDay == null
                ? List.of()
                : mart.queryDailySummary(metricId, targetDay, parsedLimit);
        return new DailySummaryResponse(metricId, targetDay, availableDays, items.size(), items);
    }

    @GetMapping("/runs")
    RunsResponse runs(@RequestParam(required = false) Integer limit) {
        int parsedLimit = parseLimit(limit, DEFAULT_RUNS_LIMIT, MAX_RUNS_LIMIT);
        List<AnalysisRunItem> items = mart.queryRuns(parsedLimit);
        return new RunsResponse(items.size(), items);
    }

    @GetMapping("/border-insights")
    BorderInsightsResponse borderInsights(@RequestParam(required = false) Integer days) {
        int parsedDays = parsePositiveBounded(days, DEFAULT_BORDER_DAYS, MAX_BORDER_DAYS, "days");
        List<BorderDailyFlowItem> daily = mart.queryBorderDailyFlow(parsedDays);
        Map<String, Map<String, Object>> summaries = mart.queryBorderSummaries();
        AnalysisRunItem latestRun = mart.findLatestBorderRun().orElse(null);
        return new BorderInsightsResponse(parsedDays, daily.size(), daily, summaries, latestRun);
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

    private Window resolveWindow(Instant from, Instant to, Supplier<Instant> latestSupplier) {
        if ((from == null) != (to == null)) {
            throw new IllegalArgumentException("from 与 to 必须同时传入或同时省略");
        }
        if (from != null) {
            if (!from.isBefore(to)) {
                throw new IllegalArgumentException("from 必须早于 to");
            }
            return new Window(from, to);
        }
        Instant latestTs = latestSupplier.get();
        Instant resolvedTo = latestTs != null ? latestTs.plusSeconds(1) : clock.instant();
        Instant resolvedFrom = resolvedTo.minus(7, ChronoUnit.DAYS);
        return new Window(resolvedFrom, resolvedTo);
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

    private static int parseLimit(Integer limit, int defaultLimit, int maxLimit) {
        return parsePositiveBounded(limit, defaultLimit, maxLimit, "limit");
    }

    private static int parsePositiveBounded(
            Integer value, int defaultValue, int maxValue, String paramName) {
        if (value == null) {
            return defaultValue;
        }
        if (value <= 0) {
            throw new IllegalArgumentException(paramName + " 必须大于 0");
        }
        return Math.min(value, maxValue);
    }

    private static String normalizeOptional(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    private static String parseAllowed(String raw, Set<String> allowed, String paramName) {
        String normalized = normalizeOptional(raw);
        if (normalized == null) {
            return null;
        }
        if (!allowed.contains(normalized)) {
            throw new IllegalArgumentException("不支持的 " + paramName + ": " + raw);
        }
        return normalized;
    }

    private record Window(Instant from, Instant to) {
    }

    record UhiResponse(
            Grain grain,
            Instant from,
            Instant to,
            int count,
            List<UhiItem> items) {
    }

    record AnomaliesResponse(
            Instant from,
            Instant to,
            int count,
            List<AnomalyItem> items) {
    }

    record DailySummaryResponse(
            String metricId,
            LocalDate dayHkt,
            List<LocalDate> availableDays,
            int count,
            List<DailySummaryItem> items) {
    }

    record RunsResponse(int count, List<AnalysisRunItem> items) {
    }

    record BorderInsightsResponse(
            int days,
            int count,
            List<BorderDailyFlowItem> daily,
            Map<String, Map<String, Object>> summaries,
            AnalysisRunItem latestRun) {
    }
}
