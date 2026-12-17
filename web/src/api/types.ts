export type Grain = 'MIN_5' | 'MIN_10' | 'HOUR' | 'DAY' | 'MONTH';

export interface MetricInfo {
  metricId: string;
  datasetId: string;
  resourceId: string;
  unit: string;
  grain: Grain;
  description: string | null;
}

export interface MetricsResponse {
  count: number;
  items: MetricInfo[];
}

export interface EntityInfo {
  entityId: string;
  entityType: string;
  nameEn: string;
  nameTc: string | null;
  district: string | null;
  attrs: Record<string, string>;
}

export interface EntitiesResponse {
  count: number;
  items: EntityInfo[];
}

export interface ObservationItem {
  ts: string;
  entityId: string;
  value: number;
  attrs: Record<string, string>;
  sourceFileId: string;
}

export interface LatestResponse {
  metricId: string;
  grain: Grain;
  latestTs: string | null;
  count: number;
  items: ObservationItem[];
}

export interface ObservationsResponse {
  metricId: string;
  grain: Grain;
  from: string;
  to: string;
  count: number;
  items: ObservationItem[];
}

export type WindowRange = '24h' | '3d' | '7d';
