import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  fetchAnalyticsRuns,
  fetchAnalyticsUhi,
  fetchEntities,
  fetchLatest,
  fetchMetrics,
  fetchObservations,
} from './api/client';
import type {
  AnalysisRunItem,
  BorderRange,
  EntityInfo,
  LatestResponse,
  MetricInfo,
  ObservationItem,
  UhiItem,
  WindowRange,
} from './api/types';
import { BorderFlowView } from './components/BorderFlowView';
import { InsightsView } from './components/InsightsView';
import { KpiGrid } from './components/KpiGrid';
import { StationMapView } from './components/StationMapView';
import { StationPulseView } from './components/StationPulseView';
import { StationRanking } from './components/StationRanking';
import { WeatherChart } from './components/WeatherChart';
import {
  buildBorderFlowCsv,
  buildObservationsCsv,
  buildUhiCsv,
  downloadCsv,
  toCsvRows,
  type BorderFlowCsvRow,
  type CsvExportRow,
} from './lib/csv';
import {
  computeWindowBounds,
  formatHktDate,
  formatHktFull,
  getMetricMeta,
  MAX_SELECTED_STATIONS,
  METRIC_ORDER,
  pickDefaultEntities,
  sortMetrics,
  stationName,
} from './lib/format';
import {
  parseUrlState,
  syncUrlState,
  type DomainMode,
  type ViewMode,
} from './lib/urlState';

const WINDOWS: WindowRange[] = ['24h', '3d', '7d'];
const BORDER_WINDOWS: BorderRange[] = ['30d', '90d', '1y', 'all'];

function resolveStationId(
  token: string | null,
  entities: EntityInfo[],
): string | null {
  if (!token) return null;
  const exact = entities.find((e) => e.entityId === token);
  if (exact) return exact.entityId;
  const byName = entities.find((e) => e.nameEn === token);
  return byName ? byName.entityId : null;
}

export function App() {
  const [initialUrl] = useState(() => parseUrlState(window.location.search));
  const pendingUrlMetricRef = useRef<string | null>(initialUrl.metric);
  const pendingUrlStationsRef = useRef<string[]>(initialUrl.stations);
  const pendingUrlStationRef = useRef<string | null>(initialUrl.station);

  const [domain, setDomain] = useState<DomainMode>(initialUrl.domain);
  const [view, setView] = useState<ViewMode>(initialUrl.view);
  const [range, setRange] = useState<WindowRange>(initialUrl.window);
  const [borderRange, setBorderRange] = useState<BorderRange>(initialUrl.brange);
  const [selectedCp, setSelectedCp] = useState<string | null>(initialUrl.cp);
  const [borderLatestTs, setBorderLatestTs] = useState<string | null>(null);
  const [borderCsvPayload, setBorderCsvPayload] = useState<{
    rows: BorderFlowCsvRow[];
    includeDemographics: boolean;
  }>({ rows: [], includeDemographics: false });
  const [borderLoading, setBorderLoading] = useState(false);
  const [refreshTick, setRefreshTick] = useState(0);

  const [metrics, setMetrics] = useState<MetricInfo[]>([]);
  const [metricsError, setMetricsError] = useState<string | null>(null);
  const [selectedMetricId, setSelectedMetricId] = useState<string>('');

  const [entities, setEntities] = useState<EntityInfo[]>([]);
  const [entitiesLoading, setEntitiesLoading] = useState(false);
  const [selectedStationId, setSelectedStationId] = useState<string>('');

  const [latest, setLatest] = useState<LatestResponse | null>(null);
  const [latestLoading, setLatestLoading] = useState(false);
  const [latestError, setLatestError] = useState<string | null>(null);

  const [selectedEntities, setSelectedEntities] = useState<string[]>([]);
  const [observations, setObservations] = useState<ObservationItem[]>([]);
  const [obsLoading, setObsLoading] = useState(false);
  const [obsError, setObsError] = useState<string | null>(null);
  const [selectionHint, setSelectionHint] = useState<string | null>(null);

  const [stationSeries, setStationSeries] = useState<Record<string, ObservationItem[]>>({});
  const [stationLoading, setStationLoading] = useState(false);
  const [stationError, setStationError] = useState<string | null>(null);

  const [uhiItems, setUhiItems] = useState<UhiItem[]>([]);
  const [uhiFrom, setUhiFrom] = useState<string | null>(null);
  const [uhiTo, setUhiTo] = useState<string | null>(null);
  const [uhiLoading, setUhiLoading] = useState(false);
  const [uhiError, setUhiError] = useState<string | null>(null);
  const [runs, setRuns] = useState<AnalysisRunItem[]>([]);
  const [runsLoading, setRunsLoading] = useState(false);

  // Load metric catalog (strictly isolate weather metrics by datasetId)
  useEffect(() => {
    const ac = new AbortController();
    fetchMetrics(ac.signal)
      .then((res) => {
        const weatherOnly = res.items.filter(
          (m) => m.datasetId === 'hko.regional_weather',
        );
        const sorted = sortMetrics(weatherOnly);
        setMetrics(sorted);
        setMetricsError(null);
        const urlMetric = pendingUrlMetricRef.current;
        pendingUrlMetricRef.current = null;
        setSelectedMetricId((prev) => {
          if (prev && sorted.some((m) => m.metricId === prev)) return prev;
          if (urlMetric && sorted.some((m) => m.metricId === urlMetric)) {
            return urlMetric;
          }
          const temp = sorted.find((m) => m.metricId === 'weather.temperature');
          return temp?.metricId ?? sorted[0]?.metricId ?? '';
        });
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setMetricsError(err instanceof Error ? err.message : '指标目录加载失败');
      });
    return () => ac.abort();
  }, [refreshTick]);

  // Load weather station directory
  useEffect(() => {
    if (domain !== 'weather') return;
    const ac = new AbortController();
    setEntitiesLoading(true);
    fetchEntities('weather_station', ac.signal)
      .then((res) => {
        const sorted = [...res.items].sort((a, b) => a.nameEn.localeCompare(b.nameEn));
        setEntities(sorted);
        setEntitiesLoading(false);
        const urlStation = pendingUrlStationRef.current;
        pendingUrlStationRef.current = null;
        const matchedUrl = resolveStationId(urlStation, sorted);
        setSelectedStationId((prev) => {
          if (prev && sorted.some((e) => e.entityId === prev)) return prev;
          if (matchedUrl) return matchedUrl;
          return (
            resolveStationId('HK Observatory', sorted) ??
            resolveStationId('Chek Lap Kok', sorted) ??
            sorted[0]?.entityId ??
            ''
          );
        });
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setEntitiesLoading(false);
        setMetricsError((prev) => prev ?? (err instanceof Error ? err.message : '监测站列表加载失败'));
      });
    return () => ac.abort();
  }, [domain, refreshTick]);

  const metricMap = useMemo(
    () => new Map(metrics.map((m) => [m.metricId, m])),
    [metrics],
  );

  const currentMetric = useMemo(
    () => metricMap.get(selectedMetricId),
    [metricMap, selectedMetricId],
  );
  const meta = useMemo(
    () => getMetricMeta(currentMetric, selectedMetricId),
    [currentMetric, selectedMetricId],
  );

  // Load latest snapshot (also supplies latestTs anchor for weather views)
  useEffect(() => {
    if (domain !== 'weather' || !selectedMetricId) return;
    const ac = new AbortController();
    setLatestLoading(true);
    setLatestError(null);
    setSelectionHint(null);

    fetchLatest(selectedMetricId, currentMetric?.grain, ac.signal)
      .then((res) => {
        setLatest(res);
        setLatestLoading(false);
        const available = new Set(res.items.map((item) => item.entityId));
        const byShortName = new Map(
          res.items.map((item) => [stationName(item.entityId), item.entityId]),
        );

        const urlStations = pendingUrlStationsRef.current;
        pendingUrlStationsRef.current = [];
        if (urlStations.length > 0) {
          const resolved = urlStations
            .map((token) =>
              available.has(token) ? token : byShortName.get(token) ?? null,
            )
            .filter((id): id is string => id !== null)
            .slice(0, MAX_SELECTED_STATIONS);
          if (resolved.length > 0) {
            setSelectedEntities(resolved);
            return;
          }
        }

        setSelectedEntities((prev) => {
          const retained = prev.filter((id) => available.has(id));
          if (retained.length > 0) return retained;
          return pickDefaultEntities(res.items);
        });
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setLatestLoading(false);
        setLatestError(err instanceof Error ? err.message : '最新快照加载失败');
      });

    return () => ac.abort();
  }, [domain, selectedMetricId, currentMetric?.grain, refreshTick]);

  const windowBounds = useMemo(() => {
    if (!latest?.latestTs) return null;
    return computeWindowBounds(latest.latestTs, range);
  }, [latest?.latestTs, range]);

  // Overview mode: load selected stations time series
  useEffect(() => {
    if (domain !== 'weather' || view !== 'overview') return;
    if (!selectedMetricId || !windowBounds || selectedEntities.length === 0) {
      setObservations([]);
      setObsLoading(false);
      setObsError(null);
      return;
    }
    const ac = new AbortController();
    setObsLoading(true);
    setObsError(null);

    fetchObservations(
      {
        metric: selectedMetricId,
        entities: selectedEntities,
        from: windowBounds.from,
        to: windowBounds.to,
        grain: currentMetric?.grain,
        limit: 10000,
      },
      ac.signal,
    )
      .then((res) => {
        setObservations(res.items);
        setObsLoading(false);
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setObsLoading(false);
        setObsError(err instanceof Error ? err.message : '时序数据加载失败');
      });

    return () => ac.abort();
  }, [domain, view, selectedMetricId, currentMetric?.grain, windowBounds, selectedEntities, refreshTick]);

  // Station mode: parallel fetch all 6 metrics for the selected station
  useEffect(() => {
    if (domain !== 'weather' || view !== 'station') return;
    if (!selectedStationId || !windowBounds) {
      setStationSeries({});
      setStationLoading(false);
      setStationError(null);
      return;
    }
    const targetMetrics = metrics.length > 0 ? metrics.map((m) => m.metricId) : METRIC_ORDER;
    const ac = new AbortController();
    setStationSeries({});
    setStationLoading(true);
    setStationError(null);

    Promise.all(
      targetMetrics.map((metricId) =>
        fetchObservations(
          {
            metric: metricId,
            entities: [selectedStationId],
            from: windowBounds.from,
            to: windowBounds.to,
            grain: metricMap.get(metricId)?.grain,
            limit: 10000,
          },
          ac.signal,
        ).then((res) => [metricId, res.items] as const),
      ),
    )
      .then((entries) => {
        const next: Record<string, ObservationItem[]> = {};
        for (const [metricId, items] of entries) {
          next[metricId] = items;
        }
        setStationSeries(next);
        setStationLoading(false);
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setStationLoading(false);
        setStationError(err instanceof Error ? err.message : '单站多维数据加载失败');
      });

    return () => ac.abort();
  }, [domain, view, selectedStationId, windowBounds, metrics, metricMap, refreshTick]);

  // Insights mode: load UHI series and recent Python analytics runs
  useEffect(() => {
    if (domain !== 'weather' || view !== 'insights') return;
    const ac = new AbortController();

    setRunsLoading(true);
    fetchAnalyticsRuns(10, ac.signal)
      .then((res) => {
        setRuns(res.items);
        setRunsLoading(false);
      })
      .catch(() => {
        if (ac.signal.aborted) return;
        setRunsLoading(false);
      });

    return () => ac.abort();
  }, [domain, view, refreshTick]);

  useEffect(() => {
    if (domain !== 'weather' || view !== 'insights') return;
    if (range !== '7d' && latestLoading) return;
    const ac = new AbortController();
    setUhiLoading(true);
    setUhiError(null);

    const queryWindow =
      range !== '7d' && windowBounds
        ? { from: windowBounds.from, to: windowBounds.to }
        : {};

    fetchAnalyticsUhi(queryWindow, ac.signal)
      .then((res) => {
        setUhiItems(res.items);
        setUhiFrom(res.from);
        setUhiTo(res.to);
        setUhiLoading(false);
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setUhiLoading(false);
        setUhiError(err instanceof Error ? err.message : '城市热岛数据加载失败');
      });

    return () => ac.abort();
  }, [domain, view, range, windowBounds, latestLoading, refreshTick]);

  // Sync URL query parameters once active selections are initialized
  useEffect(() => {
    if (domain === 'border') {
      syncUrlState({
        domain,
        view,
        metric: selectedMetricId || null,
        window: range,
        stations: selectedEntities.map(stationName),
        station: selectedStationId || null,
        brange: borderRange,
        cp: selectedCp,
      });
      return;
    }

    if (view === 'overview') {
      if (!selectedMetricId || latest === null) return;
      syncUrlState({
        domain,
        view,
        metric: selectedMetricId,
        window: range,
        stations: selectedEntities.map(stationName),
        station: selectedStationId || null,
        brange: borderRange,
        cp: selectedCp,
      });
    } else if (view === 'map') {
      if (!selectedMetricId) return;
      syncUrlState({
        domain,
        view,
        metric: selectedMetricId,
        window: range,
        stations: selectedEntities.map(stationName),
        station: selectedStationId || null,
        brange: borderRange,
        cp: selectedCp,
      });
    } else if (view === 'insights') {
      syncUrlState({
        domain,
        view,
        metric: selectedMetricId || null,
        window: range,
        stations: selectedEntities.map(stationName),
        station: selectedStationId || null,
        brange: borderRange,
        cp: selectedCp,
      });
    } else {
      if (!selectedStationId) return;
      syncUrlState({
        domain,
        view,
        metric: selectedMetricId || null,
        window: range,
        stations: selectedEntities.map(stationName),
        station: selectedStationId,
        brange: borderRange,
        cp: selectedCp,
      });
    }
  }, [
    domain,
    view,
    selectedMetricId,
    range,
    selectedEntities,
    selectedStationId,
    latest,
    borderRange,
    selectedCp,
  ]);

  const handleToggleStation = useCallback((entityId: string) => {
    setSelectionHint(null);
    setSelectedEntities((prev) => {
      if (prev.includes(entityId)) {
        return prev.filter((id) => id !== entityId);
      }
      if (prev.length >= MAX_SELECTED_STATIONS) {
        setSelectionHint(`最多同时对比 ${MAX_SELECTED_STATIONS} 个站点，请先移除部分站点`);
        return prev;
      }
      return [...prev, entityId];
    });
  }, []);

  const handleRemoveEntity = useCallback((entityId: string) => {
    setSelectionHint(null);
    setSelectedEntities((prev) => prev.filter((id) => id !== entityId));
  }, []);

  const handleResetDefault = useCallback(() => {
    setSelectionHint(null);
    setSelectedEntities(pickDefaultEntities(latest?.items ?? []));
  }, [latest?.items]);

  const handleClearAll = useCallback(() => {
    setSelectionHint(null);
    setSelectedEntities([]);
  }, []);

  const handleRefresh = useCallback(() => {
    setRefreshTick((t) => t + 1);
  }, []);

  const handleOpenStationPulse = useCallback((entityId: string) => {
    setSelectedStationId(entityId);
    setView('station');
  }, []);

  const handleAddToOverview = useCallback((entityId: string) => {
    setSelectionHint(null);
    setSelectedEntities((prev) => {
      if (prev.includes(entityId)) return prev;
      if (prev.length >= MAX_SELECTED_STATIONS) {
        return [...prev.slice(1), entityId];
      }
      return [...prev, entityId];
    });
    setView('overview');
  }, []);

  const exportRows = useMemo<CsvExportRow[]>(() => {
    if (domain === 'border' || view === 'insights') return [];
    if (view === 'overview') {
      return toCsvRows(selectedMetricId, meta.unitLabel, observations);
    }
    if (view === 'map') {
      return toCsvRows(selectedMetricId, meta.unitLabel, latest?.items ?? []);
    }
    const orderedIds = metrics.length > 0 ? metrics.map((m) => m.metricId) : METRIC_ORDER;
    const rows: CsvExportRow[] = [];
    for (const metricId of orderedIds) {
      const items = stationSeries[metricId] ?? [];
      if (items.length === 0) continue;
      const unitLabel = getMetricMeta(metricMap.get(metricId), metricId).unitLabel;
      rows.push(...toCsvRows(metricId, unitLabel, items));
    }
    rows.sort((a, b) => a.ts.localeCompare(b.ts) || a.metricId.localeCompare(b.metricId));
    return rows;
  }, [domain, view, selectedMetricId, meta.unitLabel, observations, latest?.items, metrics, stationSeries, metricMap]);

  const exportCount =
    domain === 'border'
      ? borderCsvPayload.rows.length
      : view === 'insights'
        ? uhiItems.length
        : exportRows.length;

  const handleExportCsv = useCallback(() => {
    if (domain === 'border') {
      if (borderCsvPayload.rows.length === 0) return;
      const csv = buildBorderFlowCsv(
        borderCsvPayload.rows,
        borderCsvPayload.includeDemographics,
      );
      downloadCsv(`city-pulse_border_${borderRange}.csv`, csv);
      return;
    }
    if (view === 'insights') {
      if (uhiItems.length === 0) return;
      const csv = buildUhiCsv(uhiItems);
      downloadCsv(`city-pulse_insights_${range}.csv`, csv);
      return;
    }
    if (exportRows.length === 0) return;
    const csv = buildObservationsCsv(exportRows);
    const filename = `city-pulse_${view}_${range}.csv`;
    downloadCsv(filename, csv);
  }, [domain, borderCsvPayload, borderRange, exportRows, uhiItems, view, range]);

  const isBusy =
    domain === 'border'
      ? borderLoading
      : latestLoading ||
        (view === 'overview'
          ? obsLoading
          : view === 'station'
            ? stationLoading
            : view === 'insights'
              ? uhiLoading
              : false);

  return (
    <div className="min-h-screen bg-[#FBFBFA] text-[#1D2022]">
      {/* Top Control Bar */}
      <header className="sticky top-0 z-20 border-b border-[#E8E7E3] bg-[#FBFBFA]/95 backdrop-blur-sm">
        <div className="mx-auto max-w-7xl px-4 py-4 sm:px-6 lg:px-8">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-3">
              <div className="flex items-baseline gap-2.5">
                <h1 className="text-lg font-semibold tracking-tight text-[#1D2022] sm:text-xl">
                  City Pulse
                </h1>
                <span className="text-xs font-medium text-[#6E6D69] sm:text-sm">
                  {domain === 'border' ? '香港城市脉搏 · 口岸出入境客流' : '香港城市脉搏 · 实时气象监测'}
                </span>
              </div>

              {/* Primary Domain Switcher */}
              <div
                className="inline-flex rounded-md border border-[#D4D2CA] bg-[#F1EFEA] p-0.5"
                role="tablist"
                aria-label="数据领域"
              >
                <button
                  type="button"
                  role="tab"
                  aria-selected={domain === 'weather'}
                  onClick={() => setDomain('weather')}
                  className={`rounded px-2.5 py-1 text-xs font-semibold transition-colors ${
                    domain === 'weather'
                      ? 'bg-[#1F5F8B] text-white'
                      : 'text-[#4B4A46] hover:bg-white/70'
                  }`}
                >
                  气象监测
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={domain === 'border'}
                  onClick={() => setDomain('border')}
                  className={`rounded px-2.5 py-1 text-xs font-semibold transition-colors ${
                    domain === 'border'
                      ? 'bg-[#1F5F8B] text-white'
                      : 'text-[#4B4A46] hover:bg-white/70'
                  }`}
                >
                  口岸客流
                </button>
              </div>

              {/* View Mode Switcher (Weather Domain) */}
              {domain === 'weather' && (
                <div
                  className="inline-flex rounded-md border border-[#E2E0DA] bg-white p-0.5"
                  role="tablist"
                  aria-label="看板视图"
                >
                  <button
                    type="button"
                    role="tab"
                    aria-selected={view === 'overview'}
                    onClick={() => setView('overview')}
                    className={`rounded px-2.5 py-1 text-xs font-medium transition-colors ${
                      view === 'overview'
                        ? 'bg-[#1D2022] text-white'
                        : 'text-[#575652] hover:bg-[#F5F4F0]'
                    }`}
                  >
                    全港对比
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={view === 'map'}
                    onClick={() => setView('map')}
                    className={`rounded px-2.5 py-1 text-xs font-medium transition-colors ${
                      view === 'map'
                        ? 'bg-[#1D2022] text-white'
                        : 'text-[#575652] hover:bg-[#F5F4F0]'
                    }`}
                  >
                    全港地图
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={view === 'station'}
                    onClick={() => setView('station')}
                    className={`rounded px-2.5 py-1 text-xs font-medium transition-colors ${
                      view === 'station'
                        ? 'bg-[#1D2022] text-white'
                        : 'text-[#575652] hover:bg-[#F5F4F0]'
                    }`}
                  >
                    单站脉搏
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={view === 'insights'}
                    onClick={() => setView('insights')}
                    className={`rounded px-2.5 py-1 text-xs font-medium transition-colors ${
                      view === 'insights'
                        ? 'bg-[#1D2022] text-white'
                        : 'text-[#575652] hover:bg-[#F5F4F0]'
                    }`}
                  >
                    城市洞察
                  </button>
                </div>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2 text-xs">
              <div className="inline-flex items-center gap-2 rounded-md border border-[#E8E7E3] bg-white px-3 py-1.5 text-[#575652]">
                <span className="h-1.5 w-1.5 rounded-full bg-[#346538]" />
                <span>{domain === 'border' ? '最新统计' : '最新观测'}</span>
                <span className="font-mono font-medium text-[#1D2022]">
                  {domain === 'border'
                    ? borderLatestTs
                      ? `${formatHktDate(borderLatestTs)} HKT`
                      : '—'
                    : formatHktFull(latest?.latestTs)}
                </span>
              </div>

              <button
                type="button"
                onClick={handleExportCsv}
                disabled={exportCount === 0 || isBusy}
                className="inline-flex items-center gap-1.5 rounded-md border border-[#E2E0DA] bg-white px-3 py-1.5 font-medium text-[#1D2022] transition-colors hover:bg-[#F3F2EE] disabled:cursor-not-allowed disabled:opacity-50"
                title={exportCount > 0 ? `导出 ${exportCount} 条记录` : '当前视图暂无可导出数据'}
              >
                <svg
                  viewBox="0 0 16 16"
                  className="h-3.5 w-3.5"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.5"
                >
                  <path d="M8 2.5v7.5M5 7.5L8 10.5l3-3M3 13h10" />
                </svg>
                <span>导出 CSV</span>
              </button>

              <button
                type="button"
                onClick={handleRefresh}
                disabled={isBusy}
                className="inline-flex items-center gap-1.5 rounded-md border border-[#E2E0DA] bg-white px-3 py-1.5 font-medium text-[#1D2022] transition-colors hover:bg-[#F3F2EE] disabled:opacity-60"
              >
                <svg
                  viewBox="0 0 16 16"
                  className={`h-3.5 w-3.5 ${isBusy ? 'animate-spin' : ''}`}
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.5"
                >
                  <path d="M13.5 8a5.5 5.5 0 1 1-1.35-3.6M13.5 2.5v2.75h-2.75" />
                </svg>
                <span>刷新</span>
              </button>
            </div>
          </div>

          {/* Sub-Controls: Metric Tabs / Subtitle + Shared Time Window */}
          <div className="mt-3.5 flex flex-wrap items-center justify-between gap-3">
            {domain === 'border' ? (
              <p className="text-xs text-[#6E6D69]">
                全港 16 个出入境管制站日度客流（入/出境总人次、净流量与客群构成 · 2021-01 至今）
              </p>
            ) : view === 'overview' || view === 'map' ? (
              <div className="flex flex-wrap items-center gap-1.5" role="tablist" aria-label="气象指标">
                {metrics.map((m) => {
                  const mMeta = getMetricMeta(m);
                  const active = m.metricId === selectedMetricId;
                  return (
                    <button
                      key={m.metricId}
                      type="button"
                      role="tab"
                      aria-selected={active}
                      onClick={() => setSelectedMetricId(m.metricId)}
                      className={`rounded-md border px-3 py-1.5 text-xs font-medium transition-colors ${
                        active
                          ? 'border-[#1D2022] bg-[#1D2022] text-white'
                          : 'border-[#E5E3DD] bg-white text-[#4B4A46] hover:border-[#D4D2CC] hover:bg-[#F5F4F0]'
                      }`}
                    >
                      <span>{mMeta.labelZh}</span>
                      <span
                        className={`ml-1.5 font-mono text-[10px] ${
                          active ? 'text-[#C8C7C2]' : 'text-[#8C8B85]'
                        }`}
                      >
                        {mMeta.unitLabel}
                      </span>
                    </button>
                  );
                })}
              </div>
            ) : view === 'station' ? (
              <p className="text-xs text-[#6E6D69]">
                单站多维演变：同步查看温湿度、风力与气压能见度（时间轴与缩放已联动）
              </p>
            ) : (
              <p className="text-xs text-[#6E6D69]">
                城市衍生洞察：香港城市热岛指数（UHI）、时空异常检测与 HKT 日度站点统计
              </p>
            )}

            {domain === 'border' ? (
              <div
                className="inline-flex rounded-md border border-[#E5E3DD] bg-white p-0.5"
                role="group"
                aria-label="口岸时间窗口"
              >
                {BORDER_WINDOWS.map((w) => {
                  const active = w === borderRange;
                  return (
                    <button
                      key={w}
                      type="button"
                      onClick={() => setBorderRange(w)}
                      className={`rounded px-2.5 py-1 font-mono text-xs font-medium transition-colors ${
                        active
                          ? 'bg-[#1D2022] text-white'
                          : 'text-[#575652] hover:bg-[#F5F4F0]'
                      }`}
                    >
                      {w}
                    </button>
                  );
                })}
              </div>
            ) : (
              <div
                className="inline-flex rounded-md border border-[#E5E3DD] bg-white p-0.5"
                role="group"
                aria-label="时间窗口"
              >
                {WINDOWS.map((w) => {
                  const active = w === range;
                  return (
                    <button
                      key={w}
                      type="button"
                      onClick={() => setRange(w)}
                      className={`rounded px-2.5 py-1 font-mono text-xs font-medium transition-colors ${
                        active
                          ? 'bg-[#1D2022] text-white'
                          : 'text-[#575652] hover:bg-[#F5F4F0]'
                      }`}
                    >
                      {w}
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      </header>

      {/* Main Content */}
      <main className="mx-auto max-w-7xl space-y-4 px-4 py-5 sm:px-6 lg:px-8">
        {domain === 'weather' && (metricsError || latestError) && (
          <div className="flex items-center justify-between gap-3 rounded-[10px] border border-[#F2C6C6] bg-[#FDEBEC] px-4 py-3 text-xs text-[#9F2F2D]">
            <span>数据请求异常：{metricsError || latestError}</span>
            <button
              type="button"
              onClick={handleRefresh}
              className="rounded border border-[#E2A7A7] bg-white px-2.5 py-1 font-medium text-[#9F2F2D] hover:bg-[#FFF5F5]"
            >
              重新连接
            </button>
          </div>
        )}

        {domain === 'border' ? (
          <BorderFlowView
            range={borderRange}
            selectedCp={selectedCp}
            onSelectCp={setSelectedCp}
            refreshTick={refreshTick}
            onLatestDayChange={setBorderLatestTs}
            onCsvDataChange={setBorderCsvPayload}
            onLoadingChange={setBorderLoading}
          />
        ) : view === 'overview' ? (
          <>
            {selectionHint && (
              <div className="rounded-[10px] border border-[#EADDB8] bg-[#FBF3DB] px-4 py-2 text-xs text-[#956400]">
                {selectionHint}
              </div>
            )}

            <KpiGrid
              items={latest?.items ?? []}
              latestTs={latest?.latestTs ?? null}
              meta={meta}
              grain={currentMetric?.grain ?? latest?.grain ?? 'MIN_10'}
              loading={latestLoading}
              onToggleStation={handleToggleStation}
            />

            <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
              <div className="lg:col-span-8">
                <WeatherChart
                  meta={meta}
                  range={range}
                  selectedEntities={selectedEntities}
                  observations={observations}
                  fromIso={windowBounds?.from ?? null}
                  toIso={windowBounds?.to ?? null}
                  loading={obsLoading}
                  error={obsError}
                  onRemoveEntity={handleRemoveEntity}
                  onResetDefault={handleResetDefault}
                  onClearAll={handleClearAll}
                  onRetry={handleRefresh}
                />
              </div>

              <div className="lg:col-span-4">
                <StationRanking
                  items={latest?.items ?? []}
                  meta={meta}
                  selectedEntities={selectedEntities}
                  loading={latestLoading}
                  onToggleStation={handleToggleStation}
                />
              </div>
            </div>
          </>
        ) : view === 'map' ? (
          <StationMapView
            metricId={selectedMetricId}
            meta={meta}
            items={latest?.items ?? []}
            latestTs={latest?.latestTs ?? null}
            loading={latestLoading}
            error={latestError}
            onRetry={handleRefresh}
            onOpenStationPulse={handleOpenStationPulse}
            onAddToOverview={handleAddToOverview}
          />
        ) : view === 'station' ? (
          <StationPulseView
            entities={entities}
            entitiesLoading={entitiesLoading}
            selectedStationId={selectedStationId}
            onSelectStation={setSelectedStationId}
            metrics={metrics}
            seriesByMetric={stationSeries}
            range={range}
            fromIso={windowBounds?.from ?? null}
            toIso={windowBounds?.to ?? null}
            loading={stationLoading}
            error={stationError}
            onRetry={handleRefresh}
          />
        ) : (
          <InsightsView
            range={range}
            windowBounds={windowBounds}
            windowReady={!latestLoading}
            metrics={metrics}
            uhiItems={uhiItems}
            uhiFrom={uhiFrom}
            uhiTo={uhiTo}
            uhiLoading={uhiLoading}
            uhiError={uhiError}
            runs={runs}
            runsLoading={runsLoading}
            refreshTick={refreshTick}
            onRetry={handleRefresh}
            onOpenStationPulse={handleOpenStationPulse}
          />
        )}
      </main>

      {/* Compliance Footer (D00 §11) */}
      <footer className="mx-auto max-w-7xl border-t border-[#ECEAE4] px-4 py-5 text-xs text-[#787774] sm:px-6 lg:px-8">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p>
            {domain === 'border'
              ? 'Data Source: DATA.GOV.HK & Immigration Department (ImmD) · Statistics on Daily Passenger Traffic (Daily)'
              : 'Data Source: DATA.GOV.HK & Hong Kong Observatory (HKO) · Regional Weather (10-min observations)'}
          </p>
          <p className="font-mono text-[11px]">
            City Pulse · Asia/Hong_Kong (UTC+8)
          </p>
        </div>
      </footer>
    </div>
  );
}

export default App;
