import type {
  EntitiesResponse,
  Grain,
  LatestResponse,
  MetricsResponse,
  ObservationsResponse,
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
