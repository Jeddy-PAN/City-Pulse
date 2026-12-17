import type { ObservationItem, UhiItem } from '../api/types';
import { formatHktFull } from './format';

export interface CsvExportRow {
  ts: string;
  metricId: string;
  entityId: string;
  value: number;
  unit: string;
  attrs: Record<string, string>;
  sourceFileId: string;
}

const CSV_HEADER = [
  'ts_hkt',
  'ts_utc',
  'metric_id',
  'entity_id',
  'value',
  'unit',
  'wind_direction',
  'source_file_id',
];

export function escapeCsvCell(raw: string): string {
  if (/[",\r\n]/.test(raw)) {
    return `"${raw.replace(/"/g, '""')}"`;
  }
  return raw;
}

export function toCsvRows(
  metricId: string,
  unit: string,
  items: ObservationItem[],
): CsvExportRow[] {
  return items.map((item) => ({
    ts: item.ts,
    metricId,
    entityId: item.entityId,
    value: item.value,
    unit,
    attrs: item.attrs,
    sourceFileId: item.sourceFileId,
  }));
}

export function buildObservationsCsv(rows: CsvExportRow[]): string {
  const lines = [CSV_HEADER.join(',')];
  for (const r of rows) {
    const tsHkt = formatHktFull(r.ts).replace(/ HKT$/, '');
    const cells = [
      tsHkt,
      r.ts,
      r.metricId,
      r.entityId,
      String(r.value),
      r.unit,
      r.attrs?.wind_direction ?? '',
      r.sourceFileId,
    ].map(escapeCsvCell);
    lines.push(cells.join(','));
  }
  return `\uFEFF${lines.join('\r\n')}\r\n`;
}

const UHI_CSV_HEADER = [
  'ts_hkt',
  'ts_utc',
  'urban_mean',
  'rural_mean',
  'uhi_delta',
  'hottest_entity_id',
  'hottest_val',
  'coolest_entity_id',
  'coolest_val',
];

export function buildUhiCsv(items: UhiItem[]): string {
  const lines = [UHI_CSV_HEADER.join(',')];
  for (const item of items) {
    const tsHkt = formatHktFull(item.ts).replace(/ HKT$/, '');
    const cells = [
      tsHkt,
      item.ts,
      String(item.urbanMean),
      String(item.ruralMean),
      String(item.uhiDelta),
      item.hottestEntityId,
      String(item.hottestVal),
      item.coolestEntityId,
      String(item.coolestVal),
    ].map(escapeCsvCell);
    lines.push(cells.join(','));
  }
  return `\uFEFF${lines.join('\r\n')}\r\n`;
}

export interface BorderFlowCsvRow {
  dayHkt: string;
  scope: string;
  arrivalTotal: number;
  departureTotal: number;
  netFlow: number;
  hkResidents?: number;
  mainlandVisitors?: number;
  otherVisitors?: number;
}

const BORDER_OVERVIEW_HEADER = [
  'day_hkt',
  'scope',
  'arrival_total',
  'departure_total',
  'net_flow',
];

const BORDER_DETAIL_HEADER = [
  ...BORDER_OVERVIEW_HEADER,
  'hk_residents',
  'mainland_visitors',
  'other_visitors',
];

export function buildBorderFlowCsv(
  rows: BorderFlowCsvRow[],
  includeDemographics: boolean,
): string {
  const header = includeDemographics ? BORDER_DETAIL_HEADER : BORDER_OVERVIEW_HEADER;
  const lines = [header.join(',')];
  for (const r of rows) {
    const base = [
      r.dayHkt,
      r.scope,
      String(r.arrivalTotal),
      String(r.departureTotal),
      String(r.netFlow),
    ];
    if (includeDemographics) {
      base.push(
        String(r.hkResidents ?? 0),
        String(r.mainlandVisitors ?? 0),
        String(r.otherVisitors ?? 0),
      );
    }
    lines.push(base.map(escapeCsvCell).join(','));
  }
  return `\uFEFF${lines.join('\r\n')}\r\n`;
}

export function downloadCsv(filename: string, csvContent: string): void {
  const blob = new Blob([csvContent], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.style.display = 'none';
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}
