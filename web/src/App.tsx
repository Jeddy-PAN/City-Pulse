import { useCallback, useEffect, useMemo, useState } from 'react';
import { fetchLatest, fetchMetrics, fetchObservations } from './api/client';
import type {
  LatestResponse,
  MetricInfo,
  ObservationItem,
  WindowRange,
} from './api/types';
import { KpiGrid } from './components/KpiGrid';
import { StationRanking } from './components/StationRanking';
import { WeatherChart } from './components/WeatherChart';
import {
  computeWindowBounds,
  formatHktFull,
  getMetricMeta,
  MAX_SELECTED_STATIONS,
  pickDefaultEntities,
  sortMetrics,
} from './lib/format';

const WINDOWS: WindowRange[] = ['24h', '3d', '7d'];

export function App() {
  const [metrics, setMetrics] = useState<MetricInfo[]>([]);
  const [metricsError, setMetricsError] = useState<string | null>(null);
  const [selectedMetricId, setSelectedMetricId] = useState<string>('');
  const [range, setRange] = useState<WindowRange>('24h');
  const [refreshTick, setRefreshTick] = useState(0);

  const [latest, setLatest] = useState<LatestResponse | null>(null);
  const [latestLoading, setLatestLoading] = useState(false);
  const [latestError, setLatestError] = useState<string | null>(null);

  const [selectedEntities, setSelectedEntities] = useState<string[]>([]);
  const [observations, setObservations] = useState<ObservationItem[]>([]);
  const [obsLoading, setObsLoading] = useState(false);
  const [obsError, setObsError] = useState<string | null>(null);
  const [selectionHint, setSelectionHint] = useState<string | null>(null);

  // Load metric catalog once (and on manual refresh if empty)
  useEffect(() => {
    const ac = new AbortController();
    fetchMetrics(ac.signal)
      .then((res) => {
        const sorted = sortMetrics(res.items);
        setMetrics(sorted);
        setMetricsError(null);
        setSelectedMetricId((prev) => {
          if (prev && sorted.some((m) => m.metricId === prev)) return prev;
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

  const currentMetric = useMemo(
    () => metrics.find((m) => m.metricId === selectedMetricId),
    [metrics, selectedMetricId],
  );
  const meta = useMemo(
    () => getMetricMeta(currentMetric, selectedMetricId),
    [currentMetric, selectedMetricId],
  );

  // Load latest snapshot whenever metric or refresh changes
  useEffect(() => {
    if (!selectedMetricId) return;
    const ac = new AbortController();
    setLatestLoading(true);
    setLatestError(null);
    setSelectionHint(null);

    fetchLatest(selectedMetricId, currentMetric?.grain, ac.signal)
      .then((res) => {
        setLatest(res);
        setLatestLoading(false);
        const available = new Set(res.items.map((item) => item.entityId));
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
  }, [selectedMetricId, currentMetric?.grain, refreshTick]);

  const windowBounds = useMemo(() => {
    if (!latest?.latestTs) return null;
    return computeWindowBounds(latest.latestTs, range);
  }, [latest?.latestTs, range]);

  // Load multi-station time series whenever metric, selected entities, or window changes
  useEffect(() => {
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
  }, [selectedMetricId, currentMetric?.grain, windowBounds, selectedEntities, refreshTick]);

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

  return (
    <div className="min-h-screen bg-[#FBFBFA] text-[#1D2022]">
      {/* Top Control Bar */}
      <header className="sticky top-0 z-20 border-b border-[#E8E7E3] bg-[#FBFBFA]/95 backdrop-blur-sm">
        <div className="mx-auto max-w-7xl px-4 py-4 sm:px-6 lg:px-8">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div className="flex items-baseline gap-3">
              <h1 className="text-lg font-semibold tracking-tight text-[#1D2022] sm:text-xl">
                City Pulse
              </h1>
              <span className="text-xs font-medium text-[#6E6D69] sm:text-sm">
                香港城市脉搏 · 实时气象监测
              </span>
            </div>

            <div className="flex flex-wrap items-center gap-2.5 text-xs">
              <div className="inline-flex items-center gap-2 rounded-md border border-[#E8E7E3] bg-white px-3 py-1.5 text-[#575652]">
                <span className="h-1.5 w-1.5 rounded-full bg-[#346538]" />
                <span>最新观测</span>
                <span className="font-mono font-medium text-[#1D2022]">
                  {formatHktFull(latest?.latestTs)}
                </span>
              </div>

              <button
                type="button"
                onClick={handleRefresh}
                disabled={latestLoading || obsLoading}
                className="inline-flex items-center gap-1.5 rounded-md border border-[#E2E0DA] bg-white px-3 py-1.5 font-medium text-[#1D2022] transition-colors hover:bg-[#F3F2EE] disabled:opacity-60"
              >
                <svg
                  viewBox="0 0 16 16"
                  className={`h-3.5 w-3.5 ${latestLoading || obsLoading ? 'animate-spin' : ''}`}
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

          {/* Metric & Time Window Controls */}
          <div className="mt-4 flex flex-wrap items-center justify-between gap-3">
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
          </div>
        </div>
      </header>

      {/* Main Content */}
      <main className="mx-auto max-w-7xl space-y-4 px-4 py-6 sm:px-6 lg:px-8">
        {(metricsError || latestError) && (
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
      </main>

      {/* Compliance Footer (D00 §11) */}
      <footer className="mx-auto max-w-7xl border-t border-[#ECEAE4] px-4 py-5 text-xs text-[#787774] sm:px-6 lg:px-8">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p>
            Data Source: DATA.GOV.HK &amp; Hong Kong Observatory (HKO) · Regional Weather (10-min observations)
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
