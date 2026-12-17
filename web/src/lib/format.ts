import type { MetricInfo, ObservationItem, WindowRange } from '../api/types';

export const HKT_TIMEZONE = 'Asia/Hong_Kong';

export interface MetricMeta {
  labelZh: string;
  labelEn: string;
  unitLabel: string;
  decimals: number;
}

const METRIC_META: Record<string, MetricMeta> = {
  'weather.temperature': {
    labelZh: '气温',
    labelEn: 'Temperature',
    unitLabel: '°C',
    decimals: 1,
  },
  'weather.humidity': {
    labelZh: '相对湿度',
    labelEn: 'Humidity',
    unitLabel: '%',
    decimals: 0,
  },
  'weather.wind.speed': {
    labelZh: '平均风速',
    labelEn: 'Wind Speed',
    unitLabel: 'km/h',
    decimals: 0,
  },
  'weather.wind.gust': {
    labelZh: '最大阵风',
    labelEn: 'Max Gust',
    unitLabel: 'km/h',
    decimals: 0,
  },
  'weather.pressure': {
    labelZh: '海平面气压',
    labelEn: 'Pressure',
    unitLabel: 'hPa',
    decimals: 1,
  },
  'weather.visibility': {
    labelZh: '能见度',
    labelEn: 'Visibility',
    unitLabel: 'km',
    decimals: 0,
  },
};

export const METRIC_ORDER = [
  'weather.temperature',
  'weather.humidity',
  'weather.wind.speed',
  'weather.wind.gust',
  'weather.pressure',
  'weather.visibility',
];

export const WINDOW_HOURS: Record<WindowRange, number> = {
  '24h': 24,
  '3d': 72,
  '7d': 168,
};

export const MAX_SELECTED_STATIONS = 8;

export const SERIES_PALETTE = [
  '#1F5F8B',
  '#C45A2D',
  '#2D7A56',
  '#8C5383',
  '#B5841F',
  '#4D6475',
  '#7A5C43',
  '#3F7D8C',
];

const DEFAULT_PRIORITY_STATIONS = [
  'HK Observatory',
  'Chek Lap Kok',
  'Sha Tin',
  'Tai Mo Shan',
  'Central Pier',
  'Central',
];

const hktFullFmt = new Intl.DateTimeFormat('en-CA', {
  timeZone: HKT_TIMEZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

const hktShortFmt = new Intl.DateTimeFormat('en-CA', {
  timeZone: HKT_TIMEZONE,
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

const hktTimeFmt = new Intl.DateTimeFormat('en-CA', {
  timeZone: HKT_TIMEZONE,
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

const hktDateFmt = new Intl.DateTimeFormat('en-CA', {
  timeZone: HKT_TIMEZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

export function getMetricMeta(metric: MetricInfo | undefined, fallbackId?: string): MetricMeta {
  const id = metric?.metricId ?? fallbackId ?? '';
  const preset = METRIC_META[id];
  if (preset) {
    return preset;
  }
  const unit = metric?.unit === 'degC' ? '°C' : (metric?.unit ?? '');
  return {
    labelZh: metric?.description || id,
    labelEn: id,
    unitLabel: unit,
    decimals: 1,
  };
}

export function sortMetrics(items: MetricInfo[]): MetricInfo[] {
  return [...items].sort((a, b) => {
    const ia = METRIC_ORDER.indexOf(a.metricId);
    const ib = METRIC_ORDER.indexOf(b.metricId);
    if (ia !== -1 && ib !== -1) return ia - ib;
    if (ia !== -1) return -1;
    if (ib !== -1) return 1;
    return a.metricId.localeCompare(b.metricId);
  });
}

export function stationName(entityId: string): string {
  const idx = entityId.indexOf(':');
  return idx >= 0 ? entityId.slice(idx + 1) : entityId;
}

export function formatValue(value: number, decimals: number): string {
  return Number.isFinite(value) ? value.toFixed(decimals) : '—';
}

export function formatHktFull(isoOrMs: string | number | null | undefined): string {
  if (isoOrMs === null || isoOrMs === undefined) return '—';
  const d = typeof isoOrMs === 'number' ? new Date(isoOrMs) : new Date(isoOrMs);
  if (Number.isNaN(d.getTime())) return '—';
  return `${hktFullFmt.format(d).replace(', ', ' ')} HKT`;
}

export function formatHktShort(isoOrMs: string | number): string {
  const d = typeof isoOrMs === 'number' ? new Date(isoOrMs) : new Date(isoOrMs);
  if (Number.isNaN(d.getTime())) return '—';
  return hktShortFmt.format(d).replace(', ', ' ');
}

export function formatHktTime(isoOrMs: string | number): string {
  const d = typeof isoOrMs === 'number' ? new Date(isoOrMs) : new Date(isoOrMs);
  if (Number.isNaN(d.getTime())) return '—';
  return hktTimeFmt.format(d);
}

export function formatHktDate(isoOrMs: string | number | null | undefined): string {
  if (isoOrMs === null || isoOrMs === undefined) return '—';
  const d = typeof isoOrMs === 'number' ? new Date(isoOrMs) : new Date(isoOrMs);
  if (Number.isNaN(d.getTime())) return '—';
  return hktDateFmt.format(d);
}

export function pickDefaultEntities(items: ObservationItem[]): string[] {
  if (items.length === 0) return [];
  const byName = new Map(items.map((item) => [stationName(item.entityId), item.entityId]));
  const picked: string[] = [];
  for (const name of DEFAULT_PRIORITY_STATIONS) {
    const id = byName.get(name);
    if (id && !picked.includes(id)) {
      picked.push(id);
      if (picked.length >= 4) break;
    }
  }
  if (picked.length < 3) {
    for (const item of items) {
      if (!picked.includes(item.entityId)) {
        picked.push(item.entityId);
        if (picked.length >= 3) break;
      }
    }
  }
  return picked;
}

export function computeWindowBounds(
  latestTs: string,
  range: WindowRange,
): { from: string; to: string } {
  const latestMs = Date.parse(latestTs);
  const hours = WINDOW_HOURS[range];
  return {
    from: new Date(latestMs - hours * 3_600_000).toISOString(),
    // Observations API uses half-open [from, to); +1s ensures latestTs itself is included.
    to: new Date(latestMs + 1_000).toISOString(),
  };
}

export function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}
