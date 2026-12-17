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
export type BorderRange = '30d' | '90d' | '1y' | 'all';

export interface UhiItem {
  ts: string;
  grain: Grain;
  urbanMean: number;
  ruralMean: number;
  uhiDelta: number;
  hottestEntityId: string;
  hottestVal: number;
  coolestEntityId: string;
  coolestVal: number;
  urbanCount: number;
  ruralCount: number;
  runId: string;
  algoVersion: string;
}

export interface UhiResponse {
  grain: Grain;
  from: string;
  to: string;
  count: number;
  items: UhiItem[];
}

export type AnomalyDetector = 'spatial_mad' | 'temporal_jump';
export type AnomalySeverity = 'info' | 'warning' | 'critical';

export interface AnomalyItem {
  eventId: string;
  metricId: string;
  entityId: string;
  ts: string;
  detector: AnomalyDetector | string;
  observedVal: number;
  baselineVal: number;
  zScore: number;
  severity: AnomalySeverity | string;
  details: Record<string, unknown>;
  runId: string;
  algoVersion: string;
}

export interface AnomaliesResponse {
  from: string;
  to: string;
  count: number;
  items: AnomalyItem[];
}

export interface DailySummaryItem {
  dayHkt: string;
  metricId: string;
  entityId: string;
  sampleCount: number;
  meanVal: number;
  minVal: number;
  maxVal: number;
  p50Val: number;
  stddevVal: number | null;
  runId: string;
  algoVersion: string;
}

export interface DailySummaryResponse {
  metricId: string;
  dayHkt: string | null;
  availableDays: string[];
  count: number;
  items: DailySummaryItem[];
}

export interface AnalysisRunItem {
  runId: string;
  jobName: string;
  algoVersion: string;
  windowFrom: string;
  windowTo: string;
  status: string;
  summary: Record<string, unknown>;
  startedAt: string;
  finishedAt: string | null;
  errorMessage: string | null;
}

export interface RunsResponse {
  count: number;
  items: AnalysisRunItem[];
}

export interface BorderDailyFlowItem {
  dayHkt: string;
  dayType: 'weekday' | 'weekend' | string;
  activePorts: number;
  arrivalTotal: number;
  departureTotal: number;
  netFlow: number;
  totalTraffic: number;
  hkResidentsTotal: number;
  mainlandVisitorsTotal: number;
  otherVisitorsTotal: number;
  rolling7dTotal: number | null;
  topPortEntityId: string;
  topPortTotal: number;
  weatherMeanTemp: number | null;
  weatherMaxTemp: number | null;
  weatherMaxGust: number | null;
  weatherMinVisibility: number | null;
  weatherFlag: 'normal' | 'hot' | 'windy' | 'low_vis' | 'adverse' | 'unknown' | string;
  runId: string;
  algoVersion: string;
}

export interface WeekdayWeekendSummary {
  window_days?: number;
  from_day?: string;
  to_day?: string;
  weekday?: {
    days: number;
    avg_total: number | null;
    avg_arrival: number | null;
    avg_departure: number | null;
    avg_net_flow: number | null;
  };
  weekend?: {
    days: number;
    avg_total: number | null;
    avg_arrival: number | null;
    avg_departure: number | null;
    avg_net_flow: number | null;
  };
  weekend_uplift_pct?: number | null;
}

export interface HuanggangUpgradeSummary {
  entity_id?: string;
  upgrade_date?: string;
  before_start?: string;
  after_end?: string | null;
  before?: {
    days: number;
    avg_total: number | null;
    avg_hk_residents: number | null;
    avg_mainland_visitors: number | null;
    avg_other_visitors: number | null;
  };
  after?: {
    days: number;
    avg_total: number | null;
    avg_hk_residents: number | null;
    avg_mainland_visitors: number | null;
    avg_other_visitors: number | null;
  };
  pct_change?: number | null;
  hk_residents_pct_change?: number | null;
  mainland_visitors_pct_change?: number | null;
}

export interface WeatherImpactSummary {
  overlap_days?: number;
  normal_days?: number;
  adverse_days?: number;
  normal_avg_total?: number | null;
  adverse_avg_total?: number | null;
  delta_pct?: number | null;
  normal_avg_airport?: number | null;
  adverse_avg_airport?: number | null;
  airport_delta_pct?: number | null;
  by_flag?: Record<
    string,
    {
      days: number;
      avg_total: number | null;
      avg_airport: number | null;
    }
  >;
}

export interface BorderInsightsResponse {
  days: number;
  count: number;
  daily: BorderDailyFlowItem[];
  summaries: {
    weekday_vs_weekend_90d?: WeekdayWeekendSummary;
    huanggang_upgrade?: HuanggangUpgradeSummary;
    weather_impact?: WeatherImpactSummary;
    [key: string]: unknown;
  };
  latestRun: AnalysisRunItem | null;
}
