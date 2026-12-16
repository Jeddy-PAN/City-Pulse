package hk.citypulse.core.api;

import hk.citypulse.shared.time.Grain;

/** 指标维度定义（core.dim_metric）。 */
public record MetricInfo(
        String metricId,
        String datasetId,
        String resourceId,
        String unit,
        Grain grain,
        String description) {
}
