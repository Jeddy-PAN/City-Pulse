import { useEffect, useMemo, useRef, useState } from 'react';
import {
  fetchBorderInsights,
  fetchEntities,
  fetchLatest,
  fetchObservations,
} from '../api/client';
import type {
  BorderInsightsResponse,
  BorderRange,
  EntityInfo,
  ObservationItem,
} from '../api/types';
import { lookupControlPoint, type ControlPointMeta } from '../data/hkControlPoints';
import type { BorderFlowCsvRow } from '../lib/csv';
import { echarts, type ECOption } from '../lib/echarts';
import { escapeHtml, formatHktDate, formatHktShort, stationName } from '../lib/format';

interface BorderFlowViewProps {
  range: BorderRange;
  selectedCp: string | null;
  onSelectCp: (entityId: string | null) => void;
  refreshTick: number;
  onLatestDayChange: (latestTs: string | null) => void;
  onCsvDataChange: (payload: {
    rows: BorderFlowCsvRow[];
    includeDemographics: boolean;
  }) => void;
  onLoadingChange: (loading: boolean) => void;
}

type DrillChartMode = 'total' | 'demographics';
type FlowDirection = 'arrival' | 'departure';

interface PortSnapshotRow {
  entityId: string;
  meta: ControlPointMeta;
  arrival: number;
  departure: number;
  total: number;
  sharePct: number;
}

interface DailyFlowPoint {
  ts: string;
  tsMs: number;
  dayHkt: string;
  arrivalTotal: number;
  departureTotal: number;
  netFlow: number;
  arrivalHk: number;
  arrivalMainland: number;
  arrivalOther: number;
  departureHk: number;
  departureMainland: number;
  departureOther: number;
}

const BORDER_METRIC_IDS = {
  arrivalTotal: 'border.passengers.arrival.total',
  departureTotal: 'border.passengers.departure.total',
  arrivalHk: 'border.passengers.arrival.hk_residents',
  arrivalMainland: 'border.passengers.arrival.mainland_visitors',
  arrivalOther: 'border.passengers.arrival.other_visitors',
  departureHk: 'border.passengers.departure.hk_residents',
  departureMainland: 'border.passengers.departure.mainland_visitors',
  departureOther: 'border.passengers.departure.other_visitors',
} as const;

const DAY_MS = 86_400_000;
const FIRST_HKT_DAY_UTC = '2020-12-31T16:00:00.000Z';

function formatInt(value: number): string {
  return Number.isFinite(value) ? Math.round(value).toLocaleString() : '—';
}

function formatSignedInt(value: number): string {
  if (!Number.isFinite(value)) return '—';
  const rounded = Math.round(value);
  const sign = rounded > 0 ? '+' : '';
  return `${sign}${rounded.toLocaleString()}`;
}

function formatCompactCount(value: number): string {
  const abs = Math.abs(value);
  if (abs >= 1_000_000) return `${(value / 1_000_000).toFixed(1)}M`;
  if (abs >= 10_000) return `${(value / 1_000).toFixed(0)}k`;
  if (abs >= 1_000) return `${(value / 1_000).toFixed(1)}k`;
  return String(Math.round(value));
}

function channelBadgeClass(channel: ControlPointMeta['channel']): string {
  switch (channel) {
    case '航空':
      return 'border-[#D7E3EC] bg-[#EEF4F8] text-[#1F5F8B]';
    case '高铁':
      return 'border-[#E2D6E6] bg-[#F5EFF7] text-[#7A447B]';
    case '港珠澳大桥':
      return 'border-[#EBD9C5] bg-[#FBF3E8] text-[#9E4722]';
    case '海路':
      return 'border-[#CFE0DC] bg-[#EDF5F3] text-[#28635A]';
    case '陆路':
      return 'border-[#E3E1DA] bg-[#F5F4F0] text-[#575652]';
    default:
      return 'border-[#E5E3DD] bg-white text-[#6E6D69]';
  }
}

function computeBorderBounds(
  latestTs: string,
  range: BorderRange,
): { from: string; to: string } {
  const latestMs = Date.parse(latestTs);
  const to = new Date(latestMs + 1_000).toISOString();
  if (range === 'all') {
    return { from: FIRST_HKT_DAY_UTC, to };
  }
  const days = range === '30d' ? 29 : range === '90d' ? 89 : 364;
  return {
    from: new Date(latestMs - days * DAY_MS).toISOString(),
    to,
  };
}

/**
 * Split the `all` (2021-present) overview window into HKT calendar-year slices so
 * each `/api/v1/observations` request stays well below the 10,000-row backend limit.
 */
function buildYearlySlices(latestTs: string): Array<{ from: string; to: string }> {
  const toMs = Date.parse(latestTs) + 1_000;
  const latestYearStr = formatHktDate(latestTs).slice(0, 4);
  const endYear = Number.parseInt(latestYearStr, 10) || new Date().getUTCFullYear();
  const slices: Array<{ from: string; to: string }> = [];
  for (let year = 2021; year <= endYear; year++) {
    const startMs = Date.UTC(year - 1, 11, 31, 16, 0, 0);
    const nextStartMs = Date.UTC(year, 11, 31, 16, 0, 0);
    const endMs = Math.min(nextStartMs, toMs);
    if (startMs < endMs) {
      slices.push({
        from: new Date(startMs).toISOString(),
        to: new Date(endMs).toISOString(),
      });
    }
  }
  return slices;
}

export function BorderFlowView({
  range,
  selectedCp,
  onSelectCp,
  refreshTick,
  onLatestDayChange,
  onCsvDataChange,
  onLoadingChange,
}: BorderFlowViewProps) {
  const [chartMode, setChartMode] = useState<DrillChartMode>('total');
  const [direction, setDirection] = useState<FlowDirection>('arrival');

  const [entities, setEntities] = useState<EntityInfo[]>([]);
  const [latestTs, setLatestTs] = useState<string | null>(null);
  const [arrLatestItems, setArrLatestItems] = useState<ObservationItem[]>([]);
  const [depLatestItems, setDepLatestItems] = useState<ObservationItem[]>([]);
  const [latestLoading, setLatestLoading] = useState(false);
  const [latestError, setLatestError] = useState<string | null>(null);

  const [seriesPoints, setSeriesPoints] = useState<DailyFlowPoint[]>([]);
  const [seriesLoading, setSeriesLoading] = useState(false);
  const [seriesError, setSeriesError] = useState<string | null>(null);

  const [insights, setInsights] = useState<BorderInsightsResponse | null>(null);
  const [insightsLoading, setInsightsLoading] = useState(false);
  const [insightsError, setInsightsError] = useState<string | null>(null);

  const chartContainerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);

  useEffect(() => {
    onLoadingChange(latestLoading || seriesLoading);
  }, [latestLoading, seriesLoading, onLoadingChange]);

  // Load Python border_flow derived insights
  useEffect(() => {
    const ac = new AbortController();
    setInsightsLoading(true);
    setInsightsError(null);

    fetchBorderInsights(90, ac.signal)
      .then((res) => {
        setInsights(res);
        setInsightsLoading(false);
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setInsightsLoading(false);
        setInsightsError(err instanceof Error ? err.message : '口岸洞察加载失败');
      });

    return () => ac.abort();
  }, [refreshTick]);

  // 1. Load latest day snapshots + control_point directory
  useEffect(() => {
    const ac = new AbortController();
    setLatestLoading(true);
    setLatestError(null);

    Promise.all([
      fetchLatest(BORDER_METRIC_IDS.arrivalTotal, 'DAY', ac.signal),
      fetchLatest(BORDER_METRIC_IDS.departureTotal, 'DAY', ac.signal),
      fetchEntities('control_point', ac.signal),
    ])
      .then(([arrRes, depRes, entRes]) => {
        const resolvedTs = arrRes.latestTs ?? depRes.latestTs ?? null;
        setArrLatestItems(arrRes.items);
        setDepLatestItems(depRes.items);
        setEntities(entRes.items);
        setLatestTs(resolvedTs);
        onLatestDayChange(resolvedTs);
        setLatestLoading(false);
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setLatestLoading(false);
        setLatestError(err instanceof Error ? err.message : '口岸最新快照加载失败');
      });

    return () => ac.abort();
  }, [refreshTick, onLatestDayChange]);

  // 2. Load daily trend series (overview uses yearly chunking for `all` to prevent 10k cap truncation)
  useEffect(() => {
    if (!latestTs) {
      setSeriesPoints([]);
      setSeriesLoading(false);
      setSeriesError(null);
      return;
    }

    const ac = new AbortController();
    setSeriesLoading(true);
    setSeriesError(null);

    const bounds = computeBorderBounds(latestTs, range);

    if (selectedCp === null) {
      const slices = range === 'all' ? buildYearlySlices(latestTs) : [bounds];
      Promise.all(
        slices.flatMap((slice) => [
          fetchObservations(
            {
              metric: BORDER_METRIC_IDS.arrivalTotal,
              entities: [],
              from: slice.from,
              to: slice.to,
              grain: 'DAY',
              limit: 10000,
            },
            ac.signal,
          ),
          fetchObservations(
            {
              metric: BORDER_METRIC_IDS.departureTotal,
              entities: [],
              from: slice.from,
              to: slice.to,
              grain: 'DAY',
              limit: 10000,
            },
            ac.signal,
          ),
        ]),
      )
        .then((responses) => {
          const byTs = new Map<number, DailyFlowPoint>();
          const ensure = (ts: string, tsMs: number): DailyFlowPoint => {
            let row = byTs.get(tsMs);
            if (!row) {
              row = {
                ts,
                tsMs,
                dayHkt: formatHktDate(tsMs),
                arrivalTotal: 0,
                departureTotal: 0,
                netFlow: 0,
                arrivalHk: 0,
                arrivalMainland: 0,
                arrivalOther: 0,
                departureHk: 0,
                departureMainland: 0,
                departureOther: 0,
              };
              byTs.set(tsMs, row);
            }
            return row;
          };

          for (const res of responses) {
            const isArrival = res.metricId === BORDER_METRIC_IDS.arrivalTotal;
            for (const item of res.items) {
              const tsMs = Date.parse(item.ts);
              const row = ensure(item.ts, tsMs);
              if (isArrival) {
                row.arrivalTotal += item.value;
              } else {
                row.departureTotal += item.value;
              }
            }
          }

          const merged = Array.from(byTs.values())
            .map((row) => ({
              ...row,
              netFlow: row.arrivalTotal - row.departureTotal,
            }))
            .sort((a, b) => a.tsMs - b.tsMs);

          setSeriesPoints(merged);
          setSeriesLoading(false);
        })
        .catch((err: unknown) => {
          if (ac.signal.aborted) return;
          setSeriesLoading(false);
          setSeriesError(err instanceof Error ? err.message : '全港口岸日度趋势加载失败');
        });
    } else {
      const metricIds = Object.values(BORDER_METRIC_IDS);
      Promise.all(
        metricIds.map((metricId) =>
          fetchObservations(
            {
              metric: metricId,
              entities: [selectedCp],
              from: bounds.from,
              to: bounds.to,
              grain: 'DAY',
              limit: 10000,
            },
            ac.signal,
          ),
        ),
      )
        .then((responses) => {
          const byTs = new Map<number, DailyFlowPoint>();
          const ensure = (ts: string, tsMs: number): DailyFlowPoint => {
            let row = byTs.get(tsMs);
            if (!row) {
              row = {
                ts,
                tsMs,
                dayHkt: formatHktDate(tsMs),
                arrivalTotal: 0,
                departureTotal: 0,
                netFlow: 0,
                arrivalHk: 0,
                arrivalMainland: 0,
                arrivalOther: 0,
                departureHk: 0,
                departureMainland: 0,
                departureOther: 0,
              };
              byTs.set(tsMs, row);
            }
            return row;
          };

          for (const res of responses) {
            for (const item of res.items) {
              const tsMs = Date.parse(item.ts);
              const row = ensure(item.ts, tsMs);
              switch (res.metricId) {
                case BORDER_METRIC_IDS.arrivalTotal:
                  row.arrivalTotal = item.value;
                  break;
                case BORDER_METRIC_IDS.departureTotal:
                  row.departureTotal = item.value;
                  break;
                case BORDER_METRIC_IDS.arrivalHk:
                  row.arrivalHk = item.value;
                  break;
                case BORDER_METRIC_IDS.arrivalMainland:
                  row.arrivalMainland = item.value;
                  break;
                case BORDER_METRIC_IDS.arrivalOther:
                  row.arrivalOther = item.value;
                  break;
                case BORDER_METRIC_IDS.departureHk:
                  row.departureHk = item.value;
                  break;
                case BORDER_METRIC_IDS.departureMainland:
                  row.departureMainland = item.value;
                  break;
                case BORDER_METRIC_IDS.departureOther:
                  row.departureOther = item.value;
                  break;
              }
            }
          }

          const merged = Array.from(byTs.values())
            .map((row) => ({
              ...row,
              netFlow: row.arrivalTotal - row.departureTotal,
            }))
            .sort((a, b) => a.tsMs - b.tsMs);

          setSeriesPoints(merged);
          setSeriesLoading(false);
        })
        .catch((err: unknown) => {
          if (ac.signal.aborted) return;
          setSeriesLoading(false);
          setSeriesError(err instanceof Error ? err.message : '单口岸趋势数据加载失败');
        });
    }

    return () => ac.abort();
  }, [range, selectedCp, latestTs, refreshTick]);

  // 3. Emit CSV export rows matching active overview vs single-port drill-down
  useEffect(() => {
    if (seriesPoints.length === 0) {
      onCsvDataChange({ rows: [], includeDemographics: selectedCp !== null });
      return;
    }

    if (selectedCp === null) {
      onCsvDataChange({
        includeDemographics: false,
        rows: seriesPoints.map((p) => ({
          dayHkt: p.dayHkt,
          scope: 'ALL',
          arrivalTotal: p.arrivalTotal,
          departureTotal: p.departureTotal,
          netFlow: p.netFlow,
        })),
      });
      return;
    }

    const cpShort = stationName(selectedCp);
    const scope =
      chartMode === 'demographics' ? `${cpShort} (${direction})` : cpShort;
    onCsvDataChange({
      includeDemographics: true,
      rows: seriesPoints.map((p) => ({
        dayHkt: p.dayHkt,
        scope,
        arrivalTotal: p.arrivalTotal,
        departureTotal: p.departureTotal,
        netFlow: p.netFlow,
        hkResidents:
          chartMode === 'demographics'
            ? direction === 'arrival'
              ? p.arrivalHk
              : p.departureHk
            : p.arrivalHk + p.departureHk,
        mainlandVisitors:
          chartMode === 'demographics'
            ? direction === 'arrival'
              ? p.arrivalMainland
              : p.departureMainland
            : p.arrivalMainland + p.departureMainland,
        otherVisitors:
          chartMode === 'demographics'
            ? direction === 'arrival'
              ? p.arrivalOther
              : p.departureOther
            : p.arrivalOther + p.departureOther,
      })),
    });
  }, [seriesPoints, selectedCp, chartMode, direction, onCsvDataChange]);

  // 4. Derive KPIs + 16-port latest day ranking
  const rankingRows = useMemo<PortSnapshotRow[]>(() => {
    const arrMap = new Map(arrLatestItems.map((i) => [i.entityId, i.value]));
    const depMap = new Map(depLatestItems.map((i) => [i.entityId, i.value]));
    const allIds = new Set<string>([
      ...entities.map((e) => e.entityId),
      ...arrMap.keys(),
      ...depMap.keys(),
    ]);

    const rawRows = Array.from(allIds).map((entityId) => {
      const arrival = arrMap.get(entityId) ?? 0;
      const departure = depMap.get(entityId) ?? 0;
      return {
        entityId,
        meta: lookupControlPoint(entityId),
        arrival,
        departure,
        total: arrival + departure,
      };
    });

    const grandTotal = rawRows.reduce((acc, r) => acc + r.total, 0);
    return rawRows
      .map((r) => ({
        ...r,
        sharePct: grandTotal > 0 ? (r.total / grandTotal) * 100 : 0,
      }))
      .sort((a, b) => b.total - a.total || a.entityId.localeCompare(b.entityId));
  }, [entities, arrLatestItems, depLatestItems]);

  const kpiSummary = useMemo(() => {
    const totalArrival = rankingRows.reduce((sum, r) => sum + r.arrival, 0);
    const totalDeparture = rankingRows.reduce((sum, r) => sum + r.departure, 0);
    const netFlow = totalArrival - totalDeparture;
    const busiest = rankingRows[0] ?? null;
    const activePorts = rankingRows.filter((r) => r.total > 0).length;
    return {
      latestDayHkt: formatHktDate(latestTs),
      totalArrival,
      totalDeparture,
      netFlow,
      busiest,
      activePorts,
    };
  }, [rankingRows, latestTs]);

  const selectedMeta = useMemo(
    () => (selectedCp ? lookupControlPoint(selectedCp) : null),
    [selectedCp],
  );

  // 5. ECharts lifecycle & ResizeObserver
  useEffect(() => {
    const el = chartContainerRef.current;
    if (!el) return;
    const instance = echarts.init(el, undefined, { renderer: 'canvas' });
    chartRef.current = instance;

    const ro = new ResizeObserver(() => {
      instance.resize();
    });
    ro.observe(el);

    return () => {
      ro.disconnect();
      instance.dispose();
      chartRef.current = null;
    };
  }, []);

  // 6. Update LineChart option cleanly
  useEffect(() => {
    const chart = chartRef.current;
    if (!chart) return;

    if (seriesPoints.length === 0) {
      chart.clear();
      return;
    }

    const showSymbol = seriesPoints.length <= 45;
    const isDemographics = selectedCp !== null && chartMode === 'demographics';

    if (isDemographics) {
      const hkData = seriesPoints.map((p) => ({
        value: [p.tsMs, direction === 'arrival' ? p.arrivalHk : p.departureHk] as [number, number],
        point: p,
      }));
      const mainlandData = seriesPoints.map((p) => ({
        value: [p.tsMs, direction === 'arrival' ? p.arrivalMainland : p.departureMainland] as [number, number],
        point: p,
      }));
      const otherData = seriesPoints.map((p) => ({
        value: [p.tsMs, direction === 'arrival' ? p.arrivalOther : p.departureOther] as [number, number],
        point: p,
      }));

      const option: ECOption = {
        animationDuration: 260,
        grid: { left: 60, right: 24, top: 56, bottom: 72 },
        legend: {
          top: 0,
          left: 0,
          data: ['香港居民', '内地访客', '其他访客'],
          textStyle: { color: '#4B4A46', fontSize: 12 },
          itemWidth: 16,
          itemHeight: 8,
        },
        tooltip: {
          trigger: 'axis',
          backgroundColor: 'rgba(29, 32, 34, 0.94)',
          borderColor: 'rgba(255, 255, 255, 0.1)',
          borderWidth: 1,
          padding: [10, 12],
          textStyle: { color: '#FBFBFA', fontSize: 12 },
          formatter: (params: unknown) => {
            const list = Array.isArray(params) ? params : [params];
            const first = list[0] as { data?: { point?: DailyFlowPoint } } | undefined;
            const p = first?.data?.point;
            if (!p) return '';
            const hk = direction === 'arrival' ? p.arrivalHk : p.departureHk;
            const ml = direction === 'arrival' ? p.arrivalMainland : p.departureMainland;
            const ot = direction === 'arrival' ? p.arrivalOther : p.departureOther;
            const tot = direction === 'arrival' ? p.arrivalTotal : p.departureTotal;
            const dirLabel = direction === 'arrival' ? '入境' : '出境';
            const title = selectedMeta
              ? `${escapeHtml(selectedMeta.nameZh)} · ${dirLabel}`
              : dirLabel;
            return [
              `<div style="font-family:ui-monospace,monospace;font-size:11px;color:#C8C7C2;margin-bottom:4px;">${escapeHtml(p.dayHkt)} HKT · ${title}</div>`,
              `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;"><span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#1F5F8B;margin-right:6px;"></span>香港居民</span><span style="font-family:ui-monospace,monospace;font-weight:600;">${escapeHtml(formatInt(hk))}</span></div>`,
              `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;"><span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#C45A2D;margin-right:6px;"></span>内地访客</span><span style="font-family:ui-monospace,monospace;font-weight:600;">${escapeHtml(formatInt(ml))}</span></div>`,
              `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;"><span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#8C5383;margin-right:6px;"></span>其他访客</span><span style="font-family:ui-monospace,monospace;font-weight:600;">${escapeHtml(formatInt(ot))}</span></div>`,
              `<div style="margin-top:6px;padding-top:5px;border-top:1px solid rgba(255,255,255,0.12);display:flex;justify-content:space-between;font-size:11px;color:#C8C7C2;"><span>${dirLabel}合计</span><span style="font-family:ui-monospace,monospace;font-weight:700;color:#fff;">${escapeHtml(formatInt(tot))} 人次</span></div>`,
            ].join('');
          },
        },
        xAxis: {
          type: 'time',
          axisLine: { lineStyle: { color: '#D8D6D0' } },
          axisTick: { show: false },
          axisLabel: {
            color: '#6E6D69',
            fontSize: 11,
            hideOverlap: true,
            formatter: (val: number) => formatHktDate(val),
          },
          splitLine: { show: false },
        },
        yAxis: {
          type: 'value',
          name: '人次',
          nameTextStyle: { color: '#6E6D69', fontSize: 11 },
          scale: false,
          axisLabel: {
            color: '#6E6D69',
            fontSize: 11,
            formatter: (v: number) => formatCompactCount(v),
          },
          splitLine: { lineStyle: { color: '#EFECE6', type: 'dashed' } },
        },
        dataZoom: [
          { type: 'inside', xAxisIndex: 0 },
          {
            type: 'slider',
            xAxisIndex: 0,
            height: 22,
            bottom: 12,
            borderColor: '#E5E3DD',
            backgroundColor: '#F6F5F1',
            fillerColor: 'rgba(31, 95, 139, 0.14)',
            handleStyle: { color: '#1D2022', borderColor: '#1D2022' },
            textStyle: { color: '#6E6D69', fontSize: 10 },
            labelFormatter: (val: number) => formatHktDate(val),
          },
        ],
        series: [
          {
            name: '香港居民',
            type: 'line',
            smooth: 0.15,
            showSymbol,
            symbolSize: 4,
            lineStyle: { width: 2.2, color: '#1F5F8B' },
            itemStyle: { color: '#1F5F8B' },
            data: hkData,
          },
          {
            name: '内地访客',
            type: 'line',
            smooth: 0.15,
            showSymbol,
            symbolSize: 4,
            lineStyle: { width: 2.2, color: '#C45A2D' },
            itemStyle: { color: '#C45A2D' },
            data: mainlandData,
          },
          {
            name: '其他访客',
            type: 'line',
            smooth: 0.15,
            showSymbol,
            symbolSize: 4,
            lineStyle: { width: 1.8, color: '#8C5383' },
            itemStyle: { color: '#8C5383' },
            data: otherData,
          },
        ],
      };

      chart.setOption(option, true);
      return;
    }

    const arrivalLabel = selectedCp ? '该口岸入境' : '全港总入境';
    const departureLabel = selectedCp ? '该口岸出境' : '全港总出境';
    const netLabel = '净流量 (入−出)';

    const arrData = seriesPoints.map((p) => ({
      value: [p.tsMs, p.arrivalTotal] as [number, number],
      point: p,
    }));
    const depData = seriesPoints.map((p) => ({
      value: [p.tsMs, p.departureTotal] as [number, number],
      point: p,
    }));
    const netData = seriesPoints.map((p) => ({
      value: [p.tsMs, p.netFlow] as [number, number],
      point: p,
    }));

    const option: ECOption = {
      animationDuration: 260,
      grid: { left: 60, right: 60, top: 56, bottom: 72 },
      legend: {
        top: 0,
        left: 0,
        data: [arrivalLabel, departureLabel, netLabel],
        textStyle: { color: '#4B4A46', fontSize: 12 },
        itemWidth: 16,
        itemHeight: 8,
      },
      tooltip: {
        trigger: 'axis',
        backgroundColor: 'rgba(29, 32, 34, 0.94)',
        borderColor: 'rgba(255, 255, 255, 0.1)',
        borderWidth: 1,
        padding: [10, 12],
        textStyle: { color: '#FBFBFA', fontSize: 12 },
        formatter: (params: unknown) => {
          const list = Array.isArray(params) ? params : [params];
          const first = list[0] as { data?: { point?: DailyFlowPoint } } | undefined;
          const p = first?.data?.point;
          if (!p) return '';
          const scopeLabel = selectedMeta ? escapeHtml(selectedMeta.nameZh) : '全港汇总';
          const netColor = p.netFlow >= 0 ? '#7ED492' : '#F4A29E';
          return [
            `<div style="font-family:ui-monospace,monospace;font-size:11px;color:#C8C7C2;margin-bottom:5px;">${escapeHtml(p.dayHkt)} HKT · ${scopeLabel}</div>`,
            `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;"><span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#1F5F8B;margin-right:6px;"></span>${escapeHtml(arrivalLabel)}</span><span style="font-family:ui-monospace,monospace;font-weight:600;">${escapeHtml(formatInt(p.arrivalTotal))}</span></div>`,
            `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;"><span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#C45A2D;margin-right:6px;"></span>${escapeHtml(departureLabel)}</span><span style="font-family:ui-monospace,monospace;font-weight:600;">${escapeHtml(formatInt(p.departureTotal))}</span></div>`,
            `<div style="margin-top:6px;padding-top:5px;border-top:1px solid rgba(255,255,255,0.12);display:flex;justify-content:space-between;gap:14px;font-size:11px;"><span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#2D7A56;margin-right:6px;"></span>净流量</span><span style="font-family:ui-monospace,monospace;font-weight:700;color:${netColor};">${escapeHtml(formatSignedInt(p.netFlow))}</span></div>`,
          ].join('');
        },
      },
      xAxis: {
        type: 'time',
        axisLine: { lineStyle: { color: '#D8D6D0' } },
        axisTick: { show: false },
        axisLabel: {
          color: '#6E6D69',
          fontSize: 11,
          hideOverlap: true,
          formatter: (val: number) => formatHktDate(val),
        },
        splitLine: { show: false },
      },
      yAxis: [
        {
          type: 'value',
          name: '人次',
          nameTextStyle: { color: '#4B5B68', fontSize: 11 },
          scale: false,
          axisLabel: {
            color: '#6E6D69',
            fontSize: 11,
            formatter: (v: number) => formatCompactCount(v),
          },
          splitLine: { lineStyle: { color: '#EFECE6', type: 'dashed' } },
        },
        {
          type: 'value',
          name: '净流量',
          nameTextStyle: { color: '#2D7A56', fontSize: 11 },
          scale: true,
          axisLabel: {
            color: '#6E6D69',
            fontSize: 11,
            formatter: (v: number) => formatCompactCount(v),
          },
          splitLine: { show: false },
        },
      ],
      dataZoom: [
        { type: 'inside', xAxisIndex: 0 },
        {
          type: 'slider',
          xAxisIndex: 0,
          height: 22,
          bottom: 12,
          borderColor: '#E5E3DD',
          backgroundColor: '#F6F5F1',
          fillerColor: 'rgba(31, 95, 139, 0.14)',
          handleStyle: { color: '#1D2022', borderColor: '#1D2022' },
          textStyle: { color: '#6E6D69', fontSize: 10 },
          labelFormatter: (val: number) => formatHktDate(val),
        },
      ],
      series: [
        {
          name: arrivalLabel,
          type: 'line',
          yAxisIndex: 0,
          smooth: 0.15,
          showSymbol,
          symbolSize: 4,
          lineStyle: { width: 2.2, color: '#1F5F8B' },
          itemStyle: { color: '#1F5F8B' },
          data: arrData,
        },
        {
          name: departureLabel,
          type: 'line',
          yAxisIndex: 0,
          smooth: 0.15,
          showSymbol,
          symbolSize: 4,
          lineStyle: { width: 2.2, color: '#C45A2D' },
          itemStyle: { color: '#C45A2D' },
          data: depData,
        },
        {
          name: netLabel,
          type: 'line',
          yAxisIndex: 1,
          smooth: 0.15,
          showSymbol: false,
          lineStyle: { width: 1.6, color: '#2D7A56', type: 'dashed' },
          itemStyle: { color: '#2D7A56' },
          data: netData,
        },
      ],
    };

    chart.setOption(option, true);
  }, [seriesPoints, selectedCp, selectedMeta, chartMode, direction]);

  const seriesRangeLabel = useMemo(() => {
    if (seriesPoints.length === 0) return range;
    return `${seriesPoints[0].dayHkt} → ${seriesPoints[seriesPoints.length - 1].dayHkt} HKT (${seriesPoints.length} 天)`;
  }, [seriesPoints, range]);

  return (
    <div className="space-y-4">
      {latestError && (
        <div className="rounded-[10px] border border-[#F2C6C6] bg-[#FDEBEC] px-4 py-3 text-xs text-[#9F2F2D]">
          口岸数据请求异常：{latestError}
        </div>
      )}

      {/* 1. 4 Border KPI Cards */}
      <section className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-[#6E6D69]">
            <span>全港日总入境</span>
            <span className="font-mono text-[10px] text-[#8C8B85]">
              {kpiSummary.latestDayHkt}
            </span>
          </div>
          {latestLoading && rankingRows.length === 0 ? (
            <div className="mt-2 h-7 w-28 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold tracking-tight text-[#1F5F8B]">
              {formatInt(kpiSummary.totalArrival)}
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            {kpiSummary.activePorts} 个活跃口岸当日入境总人次
          </div>
        </div>

        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-[#6E6D69]">
            <span>全港日总出境</span>
            <span className="font-mono text-[10px] text-[#8C8B85]">
              {kpiSummary.latestDayHkt}
            </span>
          </div>
          {latestLoading && rankingRows.length === 0 ? (
            <div className="mt-2 h-7 w-28 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold tracking-tight text-[#C45A2D]">
              {formatInt(kpiSummary.totalDeparture)}
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            含陆路、航空、高铁与海路全部管制站
          </div>
        </div>

        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="text-xs font-medium text-[#6E6D69]">当日净流入 / 净流出</div>
          {latestLoading && rankingRows.length === 0 ? (
            <div className="mt-2 h-7 w-28 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div
              className={`mt-1.5 font-mono text-2xl font-semibold tracking-tight ${
                kpiSummary.netFlow >= 0 ? 'text-[#2D7A56]' : 'text-[#9F2F2D]'
              }`}
            >
              {formatSignedInt(kpiSummary.netFlow)}
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            {kpiSummary.netFlow >= 0 ? '净入境（入境人数多于出境）' : '净出境（出境人数多于入境）'}
          </div>
        </div>

        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="text-xs font-medium text-[#6E6D69]">最繁忙口岸（入+出）</div>
          {latestLoading && rankingRows.length === 0 ? (
            <div className="mt-2 h-7 w-32 animate-pulse rounded bg-[#F0EFEA]" />
          ) : kpiSummary.busiest ? (
            <>
              <button
                type="button"
                onClick={() => onSelectCp(kpiSummary.busiest!.entityId)}
                className="mt-1.5 block truncate text-left text-lg font-semibold tracking-tight text-[#1D2022] hover:text-[#1F5F8B]"
                title={`${kpiSummary.busiest.meta.nameZh} (${kpiSummary.busiest.meta.nameEn})`}
              >
                {kpiSummary.busiest.meta.nameZh}
              </button>
              <div className="mt-1 font-mono text-[11px] text-[#787774]">
                {formatInt(kpiSummary.busiest.total)} 人次 · 占全港{' '}
                {kpiSummary.busiest.sharePct.toFixed(1)}%
              </div>
            </>
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold text-[#1D2022]">—</div>
          )}
        </div>
      </section>

      {/* 2. Daily Flow & Demographic Trend Chart */}
      <section className="rounded-[10px] border border-[#E6E4DE] bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            {selectedCp === null ? (
              <>
                <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
                  全港每日出入境客流趋势
                </h2>
                <p className="mt-0.5 text-xs text-[#6E6D69]">
                  汇总 16 个管制站每日总入境、总出境与净流量；点击下方任意口岸行可进入单口岸深挖
                </p>
              </>
            ) : (
              <>
                <div className="flex flex-wrap items-center gap-2">
                  <button
                    type="button"
                    onClick={() => onSelectCp(null)}
                    className="rounded border border-[#E2E0DA] bg-[#FAF9F6] px-2.5 py-1 text-xs font-medium text-[#1D2022] transition-colors hover:bg-[#F0EFEA]"
                  >
                    ← 返回全港总览
                  </button>
                  <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
                    {selectedMeta?.nameZh ?? stationName(selectedCp)}
                  </h2>
                  <span className="font-mono text-xs text-[#787774]">
                    {selectedMeta?.nameEn ?? stationName(selectedCp)}
                  </span>
                </div>
                <p className="mt-1 text-xs text-[#6E6D69]">
                  单口岸日度趋势与客群构成（香港居民 / 内地访客 / 其他访客）
                </p>
              </>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-2 text-xs">
            {selectedCp !== null && (
              <>
                <select
                  aria-label="切换口岸"
                  value={selectedCp}
                  onChange={(e) => onSelectCp(e.target.value)}
                  className="rounded-md border border-[#E2E0DA] bg-white px-2.5 py-1.5 text-xs text-[#1D2022]"
                >
                  {rankingRows.map((r) => (
                    <option key={r.entityId} value={r.entityId}>
                      {r.meta.nameZh} ({r.meta.nameEn})
                    </option>
                  ))}
                </select>

                <div
                  className="inline-flex rounded-md border border-[#E2E0DA] bg-white p-0.5"
                  role="group"
                  aria-label="单口岸图表模式"
                >
                  <button
                    type="button"
                    onClick={() => setChartMode('total')}
                    className={`rounded px-2 py-1 text-xs font-medium transition-colors ${
                      chartMode === 'total'
                        ? 'bg-[#1D2022] text-white'
                        : 'text-[#575652] hover:bg-[#F5F4F0]'
                    }`}
                  >
                    总人次对比
                  </button>
                  <button
                    type="button"
                    onClick={() => setChartMode('demographics')}
                    className={`rounded px-2 py-1 text-xs font-medium transition-colors ${
                      chartMode === 'demographics'
                        ? 'bg-[#1D2022] text-white'
                        : 'text-[#575652] hover:bg-[#F5F4F0]'
                    }`}
                  >
                    客群构成
                  </button>
                </div>

                {chartMode === 'demographics' && (
                  <div
                    className="inline-flex rounded-md border border-[#E2E0DA] bg-white p-0.5"
                    role="group"
                    aria-label="出入境方向"
                  >
                    <button
                      type="button"
                      onClick={() => setDirection('arrival')}
                      className={`rounded px-2 py-1 text-xs font-medium transition-colors ${
                        direction === 'arrival'
                          ? 'bg-[#1F5F8B] text-white'
                          : 'text-[#575652] hover:bg-[#F5F4F0]'
                      }`}
                    >
                      入境
                    </button>
                    <button
                      type="button"
                      onClick={() => setDirection('departure')}
                      className={`rounded px-2 py-1 text-xs font-medium transition-colors ${
                        direction === 'departure'
                          ? 'bg-[#C45A2D] text-white'
                          : 'text-[#575652] hover:bg-[#F5F4F0]'
                      }`}
                    >
                      出境
                    </button>
                  </div>
                )}
              </>
            )}

            <span className="font-mono text-[11px] text-[#787774]">{seriesRangeLabel}</span>
          </div>
        </div>

        <div className="relative mt-3 h-[330px] w-full sm:h-[380px]">
          <div ref={chartContainerRef} className="h-full w-full" />

          {seriesLoading && (
            <div className="absolute inset-0 flex items-center justify-center rounded-md bg-white/75 backdrop-blur-[1px]">
              <div className="flex items-center gap-2 rounded-md border border-[#E5E3DD] bg-white px-3 py-2 text-xs text-[#575652] shadow-xs">
                <span className="h-3 w-3 animate-spin rounded-full border-2 border-[#1F5F8B] border-t-transparent" />
                <span>正在加载 {range === 'all' ? '2021–2026 全量' : range} 客流序列…</span>
              </div>
            </div>
          )}

          {!seriesLoading && seriesError && (
            <div className="absolute inset-0 flex items-center justify-center rounded-md bg-[#FDEBEC]/80 p-4 text-center text-xs text-[#9F2F2D]">
              客流序列加载失败：{seriesError}
            </div>
          )}

          {!seriesLoading && !seriesError && seriesPoints.length === 0 && (
            <div className="absolute inset-0 flex items-center justify-center rounded-md border border-dashed border-[#DFDDD6] bg-[#FAF9F6] text-xs text-[#6E6D69]">
              暂无口岸客流时序数据
            </div>
          )}
        </div>
      </section>

      {/* 3. All 16 Control Points Latest Day Ranking & Share Table */}
      <section className="rounded-[10px] border border-[#E6E4DE] bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#EFECE6] pb-3">
          <div>
            <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
              各口岸最新一日排行与客流占比（{kpiSummary.latestDayHkt} HKT）
            </h2>
            <p className="mt-0.5 text-xs text-[#6E6D69]">
              已按历史口岸更名归并（皇岗 / 港澳客轮码头序列连续），点击任意口岸查看历史趋势与客群结构
            </p>
          </div>
          <span className="font-mono text-xs text-[#787774]">
            共 {rankingRows.length} 个口岸
          </span>
        </div>

        <div className="mt-3 overflow-x-auto rounded-md border border-[#EFECE6]">
          <table className="min-w-[640px] w-full border-collapse text-left text-xs">
            <thead>
              <tr className="border-b border-[#EFECE6] bg-[#FAF9F6] text-[11px] font-medium text-[#6E6D69]">
                <th className="w-10 px-3 py-2.5 text-center">#</th>
                <th className="px-3 py-2.5">口岸</th>
                <th className="px-3 py-2.5">通道</th>
                <th className="px-3 py-2.5 text-right">入境人次</th>
                <th className="px-3 py-2.5 text-right">出境人次</th>
                <th className="px-3 py-2.5 text-right">合计人次</th>
                <th className="w-44 px-3 py-2.5">全港占比</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[#F2F1EC]">
              {rankingRows.map((row, idx) => {
                const active = selectedCp === row.entityId;
                return (
                  <tr
                    key={row.entityId}
                    onClick={() => onSelectCp(active ? null : row.entityId)}
                    className={`cursor-pointer transition-colors ${
                      active ? 'bg-[#EEF4F8]' : 'hover:bg-[#F7F6F2]'
                    }`}
                  >
                    <td className="px-3 py-2 text-center font-mono text-[11px] text-[#8C8B85]">
                      {String(idx + 1).padStart(2, '0')}
                    </td>
                    <td className="px-3 py-2">
                      <div className="flex flex-wrap items-baseline gap-x-2">
                        <span
                          className={`font-medium ${
                            active ? 'text-[#1F5F8B]' : 'text-[#1D2022]'
                          }`}
                        >
                          {row.meta.nameZh}
                        </span>
                        <span className="text-[11px] text-[#787774]">{row.meta.nameEn}</span>
                      </div>
                    </td>
                    <td className="px-3 py-2">
                      <span
                        className={`inline-block rounded border px-1.5 py-0.5 text-[10px] font-medium ${channelBadgeClass(
                          row.meta.channel,
                        )}`}
                      >
                        {row.meta.channel}
                      </span>
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#1F5F8B]">
                      {formatInt(row.arrival)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#C45A2D]">
                      {formatInt(row.departure)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono font-semibold text-[#1D2022]">
                      {formatInt(row.total)}
                    </td>
                    <td className="px-3 py-2">
                      <div className="flex items-center gap-2">
                        <div className="h-2 flex-1 overflow-hidden rounded-full bg-[#EFECE6]">
                          <div
                            className={`h-full rounded-full ${
                              active ? 'bg-[#1F5F8B]' : 'bg-[#4D6475]'
                            }`}
                            style={{ width: `${Math.min(100, Math.max(row.total > 0 ? 2 : 0, row.sharePct))}%` }}
                          />
                        </div>
                        <span className="w-11 text-right font-mono text-[11px] text-[#575652]">
                          {row.sharePct.toFixed(1)}%
                        </span>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>

      {/* 4. Python Derived Border Insights (Pure HTML/Tailwind 3 Cards) */}
      <section className="rounded-[10px] border border-[#E6E4DE] bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#EFECE6] pb-3">
          <div>
            <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
              口岸深度洞察（Python 衍生分析）
            </h2>
            <p className="mt-0.5 text-xs text-[#6E6D69]">
              基于 mart.border_summary_metric 与 mart.border_daily_flow 的工作日节律、皇岗升级对照与天气跨领域联动
            </p>
          </div>
          {insights?.latestRun && (
            <span className="font-mono text-[11px] text-[#787774]">
              {insights.latestRun.algoVersion} ·{' '}
              {formatHktShort(insights.latestRun.finishedAt ?? insights.latestRun.startedAt)} HKT
            </span>
          )}
        </div>

        {insightsError && (
          <div className="mt-3 rounded-md border border-[#F2C6C6] bg-[#FDEBEC] px-3 py-2 text-xs text-[#9F2F2D]">
            口岸深度洞察加载失败：{insightsError}
          </div>
        )}

        {insightsLoading && !insights ? (
          <div className="mt-3 grid grid-cols-1 gap-3 lg:grid-cols-3">
            {[0, 1, 2].map((i) => (
              <div
                key={i}
                className="h-44 animate-pulse rounded-lg border border-[#EFECE6] bg-[#FAF9F6]"
              />
            ))}
          </div>
        ) : !insights || Object.keys(insights.summaries).length === 0 ? (
          <div className="mt-3 flex flex-col items-center justify-center gap-2 rounded-md border border-dashed border-[#DFDDD6] bg-[#FAF9F6] px-4 py-7 text-center">
            <p className="text-xs font-medium text-[#4B4A46]">
              尚未检测到口岸衍生分析记录，可运行以下 Python 命令计算：
            </p>
            <code className="rounded bg-[#EFECE5] px-2.5 py-1 font-mono text-[11px] text-[#3B3A36]">
              cd python &amp;&amp; uv run citypulse-analytics run --jobs border_flow
            </code>
          </div>
        ) : (
          <div className="mt-3 grid grid-cols-1 gap-3 lg:grid-cols-3">
            {/* Card 1: Weekday vs Weekend Rhythm */}
            {(() => {
              const s = insights.summaries.weekday_vs_weekend_90d;
              const wdAvg = s?.weekday?.avg_total ?? null;
              const weAvg = s?.weekend?.avg_total ?? null;
              const maxBar = Math.max(wdAvg ?? 0, weAvg ?? 0, 1);
              const uplift = s?.weekend_uplift_pct ?? null;
              return (
                <div className="flex flex-col justify-between rounded-lg border border-[#E6E4DE] bg-[#FAF9F6] p-4">
                  <div>
                    <div className="flex items-center justify-between gap-2">
                      <h3 className="text-xs font-semibold text-[#1D2022]">
                        工作日 vs 周末节律（近 90 天）
                      </h3>
                      {uplift !== null && uplift !== undefined && (
                        <span
                          className={`rounded border px-1.5 py-0.5 font-mono text-[10px] font-semibold ${
                            uplift >= 0
                              ? 'border-[#CFE3D2] bg-[#EDF6EE] text-[#2E6937]'
                              : 'border-[#F2C6C6] bg-[#FDEBEC] text-[#9F2F2D]'
                          }`}
                        >
                          周末 {uplift >= 0 ? '+' : ''}
                          {uplift.toFixed(1)}%
                        </span>
                      )}
                    </div>
                    <p className="mt-1 font-mono text-[11px] text-[#787774]">
                      {s?.from_day ?? '—'} → {s?.to_day ?? '—'}
                    </p>
                  </div>

                  <div className="mt-4 space-y-3 text-xs">
                    <div>
                      <div className="flex items-baseline justify-between">
                        <span className="text-[#575652]">
                          工作日日均（{s?.weekday?.days ?? 0} 天）
                        </span>
                        <span className="font-mono font-semibold text-[#1D2022]">
                          {wdAvg !== null ? formatInt(wdAvg) : '—'}
                        </span>
                      </div>
                      <div className="mt-1 h-2 overflow-hidden rounded-full bg-[#E8E5DC]">
                        <div
                          className="h-full rounded-full bg-[#4D6475]"
                          style={{
                            width: `${wdAvg ? Math.max(4, (wdAvg / maxBar) * 100) : 0}%`,
                          }}
                        />
                      </div>
                    </div>

                    <div>
                      <div className="flex items-baseline justify-between">
                        <span className="text-[#575652]">
                          周末日均（{s?.weekend?.days ?? 0} 天）
                        </span>
                        <span className="font-mono font-semibold text-[#1F5F8B]">
                          {weAvg !== null ? formatInt(weAvg) : '—'}
                        </span>
                      </div>
                      <div className="mt-1 h-2 overflow-hidden rounded-full bg-[#E8E5DC]">
                        <div
                          className="h-full rounded-full bg-[#1F5F8B]"
                          style={{
                            width: `${weAvg ? Math.max(4, (weAvg / maxBar) * 100) : 0}%`,
                          }}
                        />
                      </div>
                    </div>
                  </div>
                </div>
              );
            })()}

            {/* Card 2: Huanggang Upgrade Before/After */}
            {(() => {
              const s = insights.summaries.huanggang_upgrade;
              const pct = s?.pct_change ?? null;
              const hkPct = s?.hk_residents_pct_change ?? null;
              const mlPct = s?.mainland_visitors_pct_change ?? null;
              return (
                <div className="flex flex-col justify-between rounded-lg border border-[#E6E4DE] bg-[#FAF9F6] p-4">
                  <div>
                    <div className="flex items-center justify-between gap-2">
                      <h3 className="text-xs font-semibold text-[#1D2022]">
                        皇岗口岸升级前后对比（2026-10-12）
                      </h3>
                      {pct !== null && pct !== undefined && (
                        <span
                          className={`rounded border px-1.5 py-0.5 font-mono text-[10px] font-semibold ${
                            pct >= 0
                              ? 'border-[#CFE3D2] bg-[#EDF6EE] text-[#2E6937]'
                              : 'border-[#F2C6C6] bg-[#FDEBEC] text-[#9F2F2D]'
                          }`}
                        >
                          {pct >= 0 ? '+' : ''}
                          {pct.toFixed(1)}%
                        </span>
                      )}
                    </div>
                    <p className="mt-1 font-mono text-[11px] text-[#787774]">
                      升级前 {s?.before?.days ?? 0} 天 vs 升级后 {s?.after?.days ?? 0} 天
                    </p>
                  </div>

                  <div className="mt-3 space-y-2 text-xs">
                    <div className="flex items-baseline justify-between rounded border border-[#EAE8E1] bg-white px-2.5 py-1.5">
                      <span className="text-[#575652]">日均总客流</span>
                      <span className="font-mono text-[#1D2022]">
                        {s?.before?.avg_total != null ? formatInt(s.before.avg_total) : '—'} →{' '}
                        <strong className="text-[#1F5F8B]">
                          {s?.after?.avg_total != null ? formatInt(s.after.avg_total) : '—'}
                        </strong>
                      </span>
                    </div>
                    <div className="flex items-baseline justify-between rounded border border-[#EAE8E1] bg-white px-2.5 py-1.5">
                      <span className="text-[#575652]">香港居民日均</span>
                      <span className="font-mono text-[#1D2022]">
                        {s?.before?.avg_hk_residents != null
                          ? formatInt(s.before.avg_hk_residents)
                          : '—'}{' '}
                        → {s?.after?.avg_hk_residents != null ? formatInt(s.after.avg_hk_residents) : '—'}
                        {hkPct != null && (
                          <span className="ml-1 text-[10px] text-[#787774]">
                            ({hkPct >= 0 ? '+' : ''}
                            {hkPct.toFixed(1)}%)
                          </span>
                        )}
                      </span>
                    </div>
                    <div className="flex items-baseline justify-between rounded border border-[#EAE8E1] bg-white px-2.5 py-1.5">
                      <span className="text-[#575652]">内地访客日均</span>
                      <span className="font-mono text-[#1D2022]">
                        {s?.before?.avg_mainland_visitors != null
                          ? formatInt(s.before.avg_mainland_visitors)
                          : '—'}{' '}
                        →{' '}
                        {s?.after?.avg_mainland_visitors != null
                          ? formatInt(s.after.avg_mainland_visitors)
                          : '—'}
                        {mlPct != null && (
                          <span className="ml-1 text-[10px] text-[#787774]">
                            ({mlPct >= 0 ? '+' : ''}
                            {mlPct.toFixed(1)}%)
                          </span>
                        )}
                      </span>
                    </div>
                  </div>
                </div>
              );
            })()}

            {/* Card 3: Cross-Domain Weather x Border Impact */}
            {(() => {
              const s = insights.summaries.weather_impact;
              const overlap = s?.overlap_days ?? 0;
              const adverseDays = s?.adverse_days ?? 0;
              const deltaPct = s?.delta_pct ?? null;
              return (
                <div className="flex flex-col justify-between rounded-lg border border-[#E6E4DE] bg-[#FAF9F6] p-4">
                  <div>
                    <div className="flex items-center justify-between gap-2">
                      <h3 className="text-xs font-semibold text-[#1D2022]">
                        天气 × 口岸客流跨领域对照
                      </h3>
                      <span className="rounded border border-[#D7E3EC] bg-[#EEF4F8] px-1.5 py-0.5 font-mono text-[10px] font-medium text-[#1F5F8B]">
                        重叠 {overlap} 天
                      </span>
                    </div>
                    <p className="mt-1 text-[11px] text-[#787774]">
                      阈值：高温 ≥33°C / 强阵风 ≥63 km/h / 低能见度 ≤3 km
                    </p>
                  </div>

                  <div className="mt-3 space-y-2 text-xs">
                    <div className="flex items-baseline justify-between rounded border border-[#EAE8E1] bg-white px-2.5 py-1.5">
                      <span className="text-[#575652]">
                        正常天气全港日均（{s?.normal_days ?? 0} 天）
                      </span>
                      <span className="font-mono font-semibold text-[#1D2022]">
                        {s?.normal_avg_total != null ? formatInt(s.normal_avg_total) : '—'}
                      </span>
                    </div>
                    <div className="flex items-baseline justify-between rounded border border-[#EAE8E1] bg-white px-2.5 py-1.5">
                      <span className="text-[#575652]">正常天气机场日均</span>
                      <span className="font-mono font-semibold text-[#1F5F8B]">
                        {s?.normal_avg_airport != null ? formatInt(s.normal_avg_airport) : '—'}
                      </span>
                    </div>

                    {adverseDays > 0 ? (
                      <div className="rounded border border-[#EADDB8] bg-[#FBF3DB] px-2.5 py-1.5 text-[11px] text-[#7E5400]">
                        恶劣天气（{adverseDays} 天）全港日均{' '}
                        <span className="font-mono font-semibold">
                          {s?.adverse_avg_total != null ? formatInt(s.adverse_avg_total) : '—'}
                        </span>
                        {deltaPct != null && (
                          <span className="ml-1 font-mono">
                            ({deltaPct >= 0 ? '+' : ''}
                            {deltaPct.toFixed(1)}%)
                          </span>
                        )}
                      </div>
                    ) : (
                      <div className="rounded border border-[#E5E3DD] bg-white px-2.5 py-1.5 text-[11px] text-[#6E6D69]">
                        当前 {overlap} 天重叠观测均为正常天气（0 天恶劣天气），随每日采集将自动累积极端天气对照。
                      </div>
                    )}
                  </div>
                </div>
              );
            })()}
          </div>
        )}
      </section>
    </div>
  );
}
