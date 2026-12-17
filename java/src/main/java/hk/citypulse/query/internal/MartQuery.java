package hk.citypulse.query.internal;

import hk.citypulse.shared.time.Grain;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 只读访问 mart.* 衍生分析表（P05 §2.1）。 */
interface MartQuery {

    Optional<Instant> findLatestUhiTs(Grain grain);

    List<UhiItem> queryUhi(Grain grain, Instant from, Instant to, int limit);

    Optional<Instant> findLatestAnomalyTs();

    List<AnomalyItem> queryAnomalies(
            Instant from,
            Instant to,
            String metricId,
            String detector,
            String severity,
            boolean excludeMountain,
            int limit);

    List<LocalDate> findAvailableSummaryDays(String metricId, int maxDays);

    List<DailySummaryItem> queryDailySummary(String metricId, LocalDate dayHkt, int limit);

    List<AnalysisRunItem> queryRuns(int limit);

    List<BorderDailyFlowItem> queryBorderDailyFlow(int days);

    Map<String, Map<String, Object>> queryBorderSummaries();

    Optional<AnalysisRunItem> findLatestBorderRun();

    record UhiItem(
            Instant ts,
            Grain grain,
            double urbanMean,
            double ruralMean,
            double uhiDelta,
            String hottestEntityId,
            double hottestVal,
            String coolestEntityId,
            double coolestVal,
            int urbanCount,
            int ruralCount,
            UUID runId,
            String algoVersion) {
    }

    record AnomalyItem(
            UUID eventId,
            String metricId,
            String entityId,
            Instant ts,
            String detector,
            double observedVal,
            double baselineVal,
            double zScore,
            String severity,
            Map<String, Object> details,
            UUID runId,
            String algoVersion) {
    }

    record DailySummaryItem(
            LocalDate dayHkt,
            String metricId,
            String entityId,
            int sampleCount,
            double meanVal,
            double minVal,
            double maxVal,
            double p50Val,
            Double stddevVal,
            UUID runId,
            String algoVersion) {
    }

    record AnalysisRunItem(
            UUID runId,
            String jobName,
            String algoVersion,
            Instant windowFrom,
            Instant windowTo,
            String status,
            Map<String, Object> summary,
            Instant startedAt,
            Instant finishedAt,
            String errorMessage) {
    }

    record BorderDailyFlowItem(
            LocalDate dayHkt,
            String dayType,
            int activePorts,
            long arrivalTotal,
            long departureTotal,
            long netFlow,
            long totalTraffic,
            long hkResidentsTotal,
            long mainlandVisitorsTotal,
            long otherVisitorsTotal,
            Double rolling7dTotal,
            String topPortEntityId,
            long topPortTotal,
            Double weatherMeanTemp,
            Double weatherMaxTemp,
            Double weatherMaxGust,
            Double weatherMinVisibility,
            String weatherFlag,
            UUID runId,
            String algoVersion) {
    }
}
