import type {
  AnomaliesResponse,
  BorderInsightsResponse,
  DailySummaryResponse,
  EntitiesResponse,
  Grain,
  LatestResponse,
  MetricsResponse,
  ObservationsResponse,
  RunsResponse,
  UhiResponse,
} from './types';

async function getJson<T>(url: string, signal?: AbortSignal): Promise<T> {
  const res = await fetch(url, { signal });
  if (!res.ok) {
    let message = `HTTP ${res.status}`;
    try {
      const payload = (await res.json()) as { error?: string };
      if (payload?.error) {
        message = payload.error;
      }
    } catch {
      // ignore non-JSON error body
    }
    throw new Error(message);
  }
  return (await res.json()) as T;
}

export function fetchMetrics(signal?: AbortSignal): Promise<MetricsResponse> {
  return getJson<MetricsResponse>('/api/v1/metrics', signal);
}

export function fetchEntities(
  type?: string,
  signal?: AbortSignal,
): Promise<EntitiesResponse> {
  const params = new URLSearchParams();
  if (type) {
    params.set('type', type);
  }
  const qs = params.toString();
  return getJson<EntitiesResponse>(qs ? `/api/v1/entities?${qs}` : '/api/v1/entities', signal);
}

export function fetchLatest(
  metric: string,
  grain?: Grain,
  signal?: AbortSignal,
): Promise<LatestResponse> {
  const params = new URLSearchParams({ metric });
  if (grain) {
    params.set('grain', grain);
  }
  return getJson<LatestResponse>(`/api/v1/latest?${params.toString()}`, signal);
}

export interface ObservationsQueryParams {
  metric: string;
  entities: string[];
  from: string;
  to: string;
  grain?: Grain;
  limit?: number;
}

export function fetchObservations(
  query: ObservationsQueryParams,
  signal?: AbortSignal,
): Promise<ObservationsResponse> {
  const params = new URLSearchParams({
    metric: query.metric,
    from: query.from,
    to: query.to,
    limit: String(query.limit ?? 10000),
  });
  if (query.entities.length > 0) {
    params.set('entity', query.entities.join(','));
  }
  if (query.grain) {
    params.set('grain', query.grain);
  }
  return getJson<ObservationsResponse>(`/api/v1/observations?${params.toString()}`, signal);
}

export interface UhiQueryParams {
  from?: string;
  to?: string;
  grain?: Grain;
  limit?: number;
}

export function fetchAnalyticsUhi(
  query: UhiQueryParams = {},
  signal?: AbortSignal,
): Promise<UhiResponse> {
  const params = new URLSearchParams();
  if (query.from && query.to) {
    params.set('from', query.from);
    params.set('to', query.to);
  }
  if (query.grain) {
    params.set('grain', query.grain);
  }
  if (query.limit) {
    params.set('limit', String(query.limit));
  }
  const qs = params.toString();
  return getJson<UhiResponse>(
    qs ? `/api/v1/analytics/uhi?${qs}` : '/api/v1/analytics/uhi',
    signal,
  );
}

export interface AnomaliesQueryParams {
  from?: string;
  to?: string;
  metric?: string;
  detector?: string;
  severity?: string;
  excludeMountain?: boolean;
  limit?: number;
}

export function fetchAnalyticsAnomalies(
  query: AnomaliesQueryParams = {},
  signal?: AbortSignal,
): Promise<AnomaliesResponse> {
  const params = new URLSearchParams();
  if (query.from && query.to) {
    params.set('from', query.from);
    params.set('to', query.to);
  }
  if (query.metric) {
    params.set('metric', query.metric);
  }
  if (query.detector) {
    params.set('detector', query.detector);
  }
  if (query.severity) {
    params.set('severity', query.severity);
  }
  if (query.excludeMountain !== undefined) {
    params.set('excludeMountain', String(query.excludeMountain));
  }
  if (query.limit) {
    params.set('limit', String(query.limit));
  }
  const qs = params.toString();
  return getJson<AnomaliesResponse>(
    qs ? `/api/v1/analytics/anomalies?${qs}` : '/api/v1/analytics/anomalies',
    signal,
  );
}

export interface DailySummaryQueryParams {
  metric: string;
  day?: string;
  limit?: number;
}

export function fetchAnalyticsDailySummary(
  query: DailySummaryQueryParams,
  signal?: AbortSignal,
): Promise<DailySummaryResponse> {
  const params = new URLSearchParams({ metric: query.metric });
  if (query.day) {
    params.set('day', query.day);
  }
  if (query.limit) {
    params.set('limit', String(query.limit));
  }
  return getJson<DailySummaryResponse>(
    `/api/v1/analytics/daily-summary?${params.toString()}`,
    signal,
  );
}

export function fetchAnalyticsRuns(
  limit = 10,
  signal?: AbortSignal,
): Promise<RunsResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return getJson<RunsResponse>(`/api/v1/analytics/runs?${params.toString()}`, signal);
}

export function fetchBorderInsights(
  days = 90,
  signal?: AbortSignal,
): Promise<BorderInsightsResponse> {
  const params = new URLSearchParams({ days: String(days) });
  return getJson<BorderInsightsResponse>(
    `/api/v1/analytics/border-insights?${params.toString()}`,
    signal,
  );
}
