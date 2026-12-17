import { useEffect, useMemo, useRef, useState } from 'react';
import {
  fetchAnalyticsAnomalies,
  fetchAnalyticsDailySummary,
} from '../api/client';
import type {
  AnalysisRunItem,
  AnomalyItem,
  DailySummaryResponse,
  MetricInfo,
  UhiItem,
  WindowRange,
} from '../api/types';
import { echarts, type ECOption } from '../lib/echarts';
import {
  escapeHtml,
  formatHktFull,
  formatHktShort,
  formatHktTime,
  formatValue,
  getMetricMeta,
  METRIC_ORDER,
  stationName,
} from '../lib/format';

interface InsightsViewProps {
  range: WindowRange;
  windowBounds: { from: string; to: string } | null;
  windowReady: boolean;
  metrics: MetricInfo[];
  uhiItems: UhiItem[];
  uhiFrom: string | null;
  uhiTo: string | null;
  uhiLoading: boolean;
  uhiError: string | null;
  runs: AnalysisRunItem[];
  runsLoading: boolean;
  refreshTick: number;
  onRetry: () => void;
  onOpenStationPulse: (entityId: string) => void;
}

interface UhiChartPoint {
  value: [number, number];
  item: UhiItem;
}

function formatSignedDelta(value: number): string {
  if (!Number.isFinite(value)) return '—';
  const sign = value > 0 ? '+' : '';
  return `${sign}${value.toFixed(2)} °C`;
}

function formatSeverityLabel(severity: string): {
  label: string;
  className: string;
} {
  if (severity === 'critical') {
    return {
      label: 'critical',
      className: 'border-[#F2C6C6] bg-[#FDEBEC] text-[#9F2F2D]',
    };
  }
  if (severity === 'warning') {
    return {
      label: 'warning',
      className: 'border-[#EADDB8] bg-[#FBF3DB] text-[#956400]',
    };
  }
  return {
    label: severity || 'info',
    className: 'border-[#DDE2E7] bg-[#F2F4F7] text-[#4D5A66]',
  };
}

function formatDetectorLabel(detector: string): {
  label: string;
  badgeClass: string;
} {
  if (detector === 'temporal_jump') {
    return {
      label: 'temporal_jump · 短时突变',
      badgeClass: 'border-[#D7E3EC] bg-[#EEF4F8] text-[#1F5F8B]',
    };
  }
  if (detector === 'spatial_mad') {
    return {
      label: 'spatial_mad · 空间离群',
      badgeClass: 'border-[#E6E1D6] bg-[#F6F4EF] text-[#5C5447]',
    };
  }
  return {
    label: detector,
    badgeClass: 'border-[#E5E3DD] bg-[#F7F6F3] text-[#575652]',
  };
}

function stationTagLabel(details: Record<string, unknown>): string | null {
  const tag = details?.station_tag;
  if (tag === 'mountain') return '山地站';
  if (tag === 'urban') return '市区站';
  if (tag === 'rural') return '郊区站';
  return null;
}

function readObservedCount(summary: Record<string, unknown>): number | null {
  const raw = summary?.observations_read;
  if (typeof raw === 'number' && Number.isFinite(raw)) return raw;
  return null;
}

export function InsightsView({
  range,
  windowBounds,
  windowReady,
  metrics,
  uhiItems,
  uhiFrom,
  uhiTo,
  uhiLoading,
  uhiError,
  runs,
  runsLoading,
  refreshTick,
  onRetry,
  onOpenStationPulse,
}: InsightsViewProps) {
  const [detector, setDetector] = useState<string>('');
  const [severity, setSeverity] = useState<string>('');
  const [excludeMountain, setExcludeMountain] = useState<boolean>(true);
  const [anomalies, setAnomalies] = useState<AnomalyItem[]>([]);
  const [anomaliesLoading, setAnomaliesLoading] = useState<boolean>(false);
  const [anomaliesError, setAnomaliesError] = useState<string | null>(null);

  const [summaryMetricId, setSummaryMetricId] = useState<string>('weather.temperature');
  const [selectedDay, setSelectedDay] = useState<string>('');
  const [dailySummary, setDailySummary] = useState<DailySummaryResponse | null>(null);
  const [summaryLoading, setSummaryLoading] = useState<boolean>(false);
  const [summaryError, setSummaryError] = useState<string | null>(null);

  const chartContainerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);

  const metricMap = useMemo(
    () => new Map(metrics.map((m) => [m.metricId, m])),
    [metrics],
  );

  const metricOptions = useMemo(() => {
    if (metrics.length > 0) return metrics.map((m) => m.metricId);
    return METRIC_ORDER;
  }, [metrics]);

  useEffect(() => {
    if (metricOptions.length === 0) return;
    if (!metricOptions.includes(summaryMetricId)) {
      setSummaryMetricId(
        metricOptions.includes('weather.temperature')
          ? 'weather.temperature'
          : metricOptions[0],
      );
    }
  }, [metricOptions, summaryMetricId]);

  // Fetch anomalies with filter controls
  useEffect(() => {
    if (range !== '7d' && !windowReady) return;
    const ac = new AbortController();
    setAnomaliesLoading(true);
    setAnomaliesError(null);

    const queryWindow =
      range !== '7d' && windowBounds
        ? { from: windowBounds.from, to: windowBounds.to }
        : {};

    fetchAnalyticsAnomalies(
      {
        ...queryWindow,
        detector: detector || undefined,
        severity: severity || undefined,
        excludeMountain,
        limit: 500,
      },
      ac.signal,
    )
      .then((res) => {
        setAnomalies(res.items);
        setAnomaliesLoading(false);
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setAnomaliesLoading(false);
        setAnomaliesError(err instanceof Error ? err.message : '异常事件加载失败');
      });

    return () => ac.abort();
  }, [range, windowBounds, windowReady, detector, severity, excludeMountain, refreshTick]);

  // Fetch HKT daily summary
  useEffect(() => {
    if (!summaryMetricId) return;
    const ac = new AbortController();
    setSummaryLoading(true);
    setSummaryError(null);

    fetchAnalyticsDailySummary(
      {
        metric: summaryMetricId,
        day: selectedDay || undefined,
        limit: 200,
      },
      ac.signal,
    )
      .then((res) => {
        setDailySummary(res);
        setSummaryLoading(false);
        if (selectedDay && res.availableDays.length > 0 && !res.availableDays.includes(selectedDay)) {
          setSelectedDay('');
        }
      })
      .catch((err: unknown) => {
        if (ac.signal.aborted) return;
        setSummaryLoading(false);
        setSummaryError(err instanceof Error ? err.message : '日度汇总加载失败');
      });

    return () => ac.abort();
  }, [summaryMetricId, selectedDay, refreshTick]);

  // KPI calculations
  const uhiStats = useMemo(() => {
    if (uhiItems.length === 0) {
      return null;
    }
    let deltaSum = 0;
    let urbanSum = 0;
    let ruralSum = 0;
    let peak = uhiItems[0];
    for (const item of uhiItems) {
      deltaSum += item.uhiDelta;
      urbanSum += item.urbanMean;
      ruralSum += item.ruralMean;
      if (item.uhiDelta > peak.uhiDelta) {
        peak = item;
      }
    }
    return {
      avgDelta: deltaSum / uhiItems.length,
      avgUrban: urbanSum / uhiItems.length,
      avgRural: ruralSum / uhiItems.length,
      peak,
    };
  }, [uhiItems]);

  const anomalyStats = useMemo(() => {
    let temporalJumpCount = 0;
    let criticalCount = 0;
    for (const item of anomalies) {
      if (item.detector === 'temporal_jump') temporalJumpCount++;
      if (item.severity === 'critical') criticalCount++;
    }
    return { total: anomalies.length, temporalJumpCount, criticalCount };
  }, [anomalies]);

  const latestSucceededRun = useMemo(() => {
    return runs.find((r) => r.status === 'succeeded') ?? runs[0] ?? null;
  }, [runs]);

  // Initialize ECharts instance once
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

  // Update UHI chart option
  useEffect(() => {
    const chart = chartRef.current;
    if (!chart) return;

    if (uhiItems.length === 0) {
      chart.clear();
      return;
    }

    const deltaPoints: UhiChartPoint[] = [];
    const urbanPoints: UhiChartPoint[] = [];
    const ruralPoints: UhiChartPoint[] = [];

    for (const item of uhiItems) {
      const tsMs = Date.parse(item.ts);
      deltaPoints.push({ value: [tsMs, item.uhiDelta], item });
      urbanPoints.push({ value: [tsMs, item.urbanMean], item });
      ruralPoints.push({ value: [tsMs, item.ruralMean], item });
    }

    const zeroLineData: [number, number][] = [
      [deltaPoints[0].value[0], 0],
      [deltaPoints[deltaPoints.length - 1].value[0], 0],
    ];

    const showSymbol = uhiItems.length <= 150;

    const option: ECOption = {
      animationDuration: 280,
      grid: {
        left: 52,
        right: 52,
        top: 56,
        bottom: 72,
      },
      legend: {
        top: 0,
        left: 0,
        data: ['热岛温差 (ΔT)', '市区均温', '郊区均温'],
        textStyle: {
          color: '#4B4A46',
          fontSize: 12,
        },
        itemWidth: 16,
        itemHeight: 8,
      },
      tooltip: {
        trigger: 'axis',
        backgroundColor: 'rgba(29, 32, 34, 0.94)',
        borderColor: 'rgba(255, 255, 255, 0.1)',
        borderWidth: 1,
        padding: [10, 12],
        textStyle: {
          color: '#FBFBFA',
          fontSize: 12,
        },
        formatter: (params: unknown) => {
          const list = Array.isArray(params) ? params : [params];
          const first = list[0] as { data?: UhiChartPoint } | undefined;
          const item = first?.data?.item;
          if (!item) return '';
          const deltaSign = item.uhiDelta > 0 ? '+' : '';
          const hottestName = escapeHtml(stationName(item.hottestEntityId));
          const coolestName = escapeHtml(stationName(item.coolestEntityId));
          return [
            `<div style="font-family: ui-monospace, monospace; font-size: 11px; color: #C8C7C2; margin-bottom: 6px;">${escapeHtml(formatHktFull(item.ts))}</div>`,
            `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;">`,
            `<span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#C45A2D;margin-right:6px;"></span>热岛温差 ΔT</span>`,
            `<span style="font-family:ui-monospace,monospace;font-weight:700;">${deltaSign}${item.uhiDelta.toFixed(2)} °C</span></div>`,
            `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;">`,
            `<span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#1F5F8B;margin-right:6px;"></span>市区均温 (${item.urbanCount} 站)</span>`,
            `<span style="font-family:ui-monospace,monospace;">${item.urbanMean.toFixed(2)} °C</span></div>`,
            `<div style="display:flex;justify-content:space-between;gap:14px;margin:2px 0;">`,
            `<span><span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:#2D7A56;margin-right:6px;"></span>郊区均温 (${item.ruralCount} 站)</span>`,
            `<span style="font-family:ui-monospace,monospace;">${item.ruralMean.toFixed(2)} °C</span></div>`,
            `<div style="margin-top:6px;padding-top:6px;border-top:1px solid rgba(255,255,255,0.12);font-size:11px;color:#C8C7C2;">`,
            `最高: ${hottestName} (${item.hottestVal.toFixed(1)} °C)<br/>最低: ${coolestName} (${item.coolestVal.toFixed(1)} °C)`,
            `</div>`,
          ].join('');
        },
      },
      xAxis: {
        type: 'time',
        min: uhiFrom ? Date.parse(uhiFrom) : undefined,
        max: uhiTo ? Date.parse(uhiTo) : undefined,
        axisLine: { lineStyle: { color: '#D8D6D0' } },
        axisTick: { show: false },
        axisLabel: {
          color: '#6E6D69',
          fontSize: 11,
          hideOverlap: true,
          formatter: (val: number) =>
            range === '24h' ? formatHktTime(val) : formatHktShort(val),
        },
        splitLine: { show: false },
      },
      yAxis: [
        {
          type: 'value',
          name: 'ΔT (°C)',
          nameTextStyle: { color: '#9E4722', fontSize: 11 },
          scale: true,
          axisLabel: {
            color: '#6E6D69',
            fontSize: 11,
            formatter: (v: number) => `${v > 0 ? '+' : ''}${v.toFixed(1)}`,
          },
          splitLine: {
            lineStyle: { color: '#EFECE6', type: 'dashed' },
          },
        },
        {
          type: 'value',
          name: '均温 (°C)',
          nameTextStyle: { color: '#4B5B68', fontSize: 11 },
          scale: true,
          axisLabel: {
            color: '#6E6D69',
            fontSize: 11,
            formatter: (v: number) => `${v.toFixed(0)}°`,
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
          fillerColor: 'rgba(196, 90, 45, 0.14)',
          handleStyle: { color: '#1D2022', borderColor: '#1D2022' },
          textStyle: { color: '#6E6D69', fontSize: 10 },
          labelFormatter: (val: number) => formatHktShort(val),
        },
      ],
      series: [
        {
          name: '0 °C 基准',
          type: 'line',
          yAxisIndex: 0,
          silent: true,
          symbol: 'none',
          tooltip: { show: false },
          lineStyle: { color: '#B7B4AC', width: 1, type: 'dashed' },
          data: zeroLineData,
          z: 1,
        },
        {
          name: '热岛温差 (ΔT)',
          type: 'line',
          yAxisIndex: 0,
          smooth: 0.15,
          showSymbol,
          symbolSize: 4,
          lineStyle: { width: 2.5, color: '#C45A2D' },
          itemStyle: { color: '#C45A2D' },
          areaStyle: { color: 'rgba(196, 90, 45, 0.08)' },
          data: deltaPoints,
          z: 4,
        },
        {
          name: '市区均温',
          type: 'line',
          yAxisIndex: 1,
          smooth: 0.15,
          showSymbol: false,
          lineStyle: { width: 1.6, color: '#1F5F8B' },
          itemStyle: { color: '#1F5F8B' },
          data: urbanPoints,
          z: 3,
        },
        {
          name: '郊区均温',
          type: 'line',
          yAxisIndex: 1,
          smooth: 0.15,
          showSymbol: false,
          lineStyle: { width: 1.6, color: '#2D7A56', type: 'dashed' },
          itemStyle: { color: '#2D7A56' },
          data: ruralPoints,
          z: 2,
        },
      ],
    };

    chart.setOption(option, true);
  }, [uhiItems, uhiFrom, uhiTo, range]);

  const summaryMeta = useMemo(
    () => getMetricMeta(metricMap.get(summaryMetricId), summaryMetricId),
    [metricMap, summaryMetricId],
  );

  const observedCount = latestSucceededRun
    ? readObservedCount(latestSucceededRun.summary)
    : null;

  return (
    <div className="space-y-4">
      {/* 1. 4 Insight KPI Cards */}
      <section className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="text-xs font-medium text-[#6E6D69]">窗口平均热岛温差</div>
          {uhiLoading && !uhiStats ? (
            <div className="mt-2 h-7 w-28 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold tracking-tight text-[#C45A2D]">
              {uhiStats ? formatSignedDelta(uhiStats.avgDelta) : '—'}
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            {uhiStats
              ? `市区均值 ${uhiStats.avgUrban.toFixed(1)} °C vs 郊区均值 ${uhiStats.avgRural.toFixed(1)} °C（${uhiItems.length} 时段）`
              : '暂无热岛汇总样本'}
          </div>
        </div>

        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="text-xs font-medium text-[#6E6D69]">峰值热岛温差</div>
          {uhiLoading && !uhiStats ? (
            <div className="mt-2 h-7 w-28 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold tracking-tight text-[#1D2022]">
              {uhiStats ? formatSignedDelta(uhiStats.peak.uhiDelta) : '—'}
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            {uhiStats
              ? `${formatHktShort(uhiStats.peak.ts)} · 最热 ${stationName(uhiStats.peak.hottestEntityId)} (${uhiStats.peak.hottestVal.toFixed(1)} °C)`
              : '暂无峰值记录'}
          </div>
        </div>

        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-[#6E6D69]">
            <span>异常事件数</span>
            <span className="font-mono text-[10px] text-[#8C8B85]">
              {excludeMountain ? '已隐山地' : '含山地站'}
            </span>
          </div>
          {anomaliesLoading && anomalies.length === 0 ? (
            <div className="mt-2 h-7 w-20 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold tracking-tight text-[#1D2022]">
              {anomalyStats.total.toLocaleString()} 条
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            其中 temporal_jump 短时突变 {anomalyStats.temporalJumpCount} 条 · critical{' '}
            {anomalyStats.criticalCount} 条
          </div>
        </div>

        <div className="rounded-[10px] border border-[#E6E4DE] bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-[#6E6D69]">
            <span>最近分析运行</span>
            {latestSucceededRun && (
              <span className="rounded border border-[#CFE3D2] bg-[#EDF6EE] px-1.5 py-0.5 font-mono text-[10px] font-medium text-[#2E6937]">
                {latestSucceededRun.status}
              </span>
            )}
          </div>
          {runsLoading && !latestSucceededRun ? (
            <div className="mt-2 h-7 w-24 animate-pulse rounded bg-[#F0EFEA]" />
          ) : (
            <div className="mt-1.5 font-mono text-2xl font-semibold tracking-tight text-[#1D2022]">
              {latestSucceededRun?.algoVersion ?? '—'}
            </div>
          )}
          <div className="mt-1.5 text-[11px] text-[#787774]">
            {latestSucceededRun
              ? `${formatHktShort(latestSucceededRun.finishedAt ?? latestSucceededRun.startedAt)} · 读取 ${
                  observedCount !== null ? observedCount.toLocaleString() : '—'
                } 条观测`
              : '尚未运行 Python 分析任务'}
          </div>
        </div>
      </section>

      {/* 2. Hong Kong UHI Index LineChart */}
      <section className="rounded-[10px] border border-[#E6E4DE] bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <div>
            <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
              香港城市热岛指数（UHI）演变曲线
            </h2>
            <p className="mt-0.5 text-xs text-[#6E6D69]">
              ΔT = 市区站点均温 − 郊区站点均温（剔除海拔较高山地站），可在图例开关市区/郊区均温对比
            </p>
          </div>
          <div className="font-mono text-[11px] text-[#787774]">
            {uhiFrom && uhiTo
              ? `${formatHktShort(uhiFrom)} → ${formatHktShort(uhiTo)} HKT`
              : `${range} 窗口`}
          </div>
        </div>

        <div className="relative mt-3 h-[320px] w-full sm:h-[370px]">
          <div ref={chartContainerRef} className="h-full w-full" />

          {uhiLoading && (
            <div className="absolute inset-0 flex items-center justify-center rounded-md bg-white/75 backdrop-blur-[1px]">
              <div className="flex items-center gap-2 rounded-md border border-[#E5E3DD] bg-white px-3 py-2 text-xs text-[#575652] shadow-xs">
                <span className="h-3 w-3 animate-spin rounded-full border-2 border-[#C45A2D] border-t-transparent" />
                <span>正在加载热岛曲线…</span>
              </div>
            </div>
          )}

          {!uhiLoading && uhiError && (
            <div className="absolute inset-0 flex flex-col items-center justify-center gap-2 rounded-md bg-[#FDEBEC]/80 p-4 text-center text-xs text-[#9F2F2D]">
              <p>热岛数据请求失败：{uhiError}</p>
              <button
                type="button"
                onClick={onRetry}
                className="rounded border border-[#E2A7A7] bg-white px-3 py-1 font-medium hover:bg-[#FFF5F5]"
              >
                重试
              </button>
            </div>
          )}

          {!uhiLoading && !uhiError && uhiItems.length === 0 && (
            <div className="absolute inset-0 flex flex-col items-center justify-center gap-2 rounded-md border border-dashed border-[#DFDDD6] bg-[#FAF9F6] p-4 text-center">
              <p className="text-xs font-medium text-[#4B4A46]">
                当前时间窗口暂无城市热岛衍生数据
              </p>
              <code className="rounded bg-[#EFECE5] px-2.5 py-1 font-mono text-[11px] text-[#3B3A36]">
                cd python &amp;&amp; uv run citypulse-analytics run --window 7d
              </code>
            </div>
          )}
        </div>
      </section>

      {/* 3. Anomaly Timeline Panel */}
      <section className="rounded-[10px] border border-[#E6E4DE] bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[#EFECE6] pb-3">
          <div>
            <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
              异常事件时间线
            </h2>
            <p className="mt-0.5 text-xs text-[#6E6D69]">
              点击任意异常事件行可直达该站「单站脉搏」，核对实测曲线与周边/时序突变
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2 text-xs">
            <label className="inline-flex items-center gap-1.5 rounded-md border border-[#E2E0DA] bg-[#FAF9F6] px-2.5 py-1.5 text-[#3F3E3A] cursor-pointer select-none">
              <input
                type="checkbox"
                checked={excludeMountain}
                onChange={(e) => setExcludeMountain(e.target.checked)}
                className="h-3.5 w-3.5 accent-[#1D2022]"
              />
              <span>隐藏山地常驻低温</span>
            </label>

            <select
              aria-label="检测器筛选"
              value={detector}
              onChange={(e) => setDetector(e.target.value)}
              className="rounded-md border border-[#E2E0DA] bg-white px-2.5 py-1.5 text-xs text-[#1D2022]"
            >
              <option value="">全部检测器</option>
              <option value="temporal_jump">temporal_jump (短时突变)</option>
              <option value="spatial_mad">spatial_mad (空间离群)</option>
            </select>

            <select
              aria-label="严重级别筛选"
              value={severity}
              onChange={(e) => setSeverity(e.target.value)}
              className="rounded-md border border-[#E2E0DA] bg-white px-2.5 py-1.5 text-xs text-[#1D2022]"
            >
              <option value="">全部级别</option>
              <option value="critical">critical</option>
              <option value="warning">warning</option>
            </select>
          </div>
        </div>

        {anomaliesError && (
          <div className="mt-3 flex items-center justify-between rounded-md border border-[#F2C6C6] bg-[#FDEBEC] px-3 py-2 text-xs text-[#9F2F2D]">
            <span>异常事件加载失败：{anomaliesError}</span>
            <button
              type="button"
              onClick={onRetry}
              className="rounded border border-[#E2A7A7] bg-white px-2.5 py-0.5 font-medium"
            >
              重试
            </button>
          </div>
        )}

        {anomaliesLoading && anomalies.length === 0 ? (
          <div className="mt-3 space-y-2">
            {[0, 1, 2, 3].map((i) => (
              <div
                key={i}
                className="h-14 animate-pulse rounded-md border border-[#EFECE6] bg-[#FAF9F6]"
              />
            ))}
          </div>
        ) : anomalies.length === 0 ? (
          <div className="mt-3 rounded-md border border-dashed border-[#DFDDD6] bg-[#FAF9F6] px-4 py-8 text-center text-xs text-[#6E6D69]">
            当前筛选条件下暂无异常事件。可尝试取消勾选「隐藏山地常驻低温」或扩大时间窗口。
          </div>
        ) : (
          <div className="mt-3 max-h-[420px] divide-y divide-[#F0EFEA] overflow-y-auto rounded-md border border-[#EFECE6]">
            {anomalies.map((item) => {
              const mMeta = getMetricMeta(metricMap.get(item.metricId), item.metricId);
              const det = formatDetectorLabel(item.detector);
              const sev = formatSeverityLabel(item.severity);
              const tag = stationTagLabel(item.details);
              const scoreLabel =
                item.detector === 'temporal_jump'
                  ? `Δ = ${item.zScore > 0 ? '+' : ''}${item.zScore.toFixed(1)} ${mMeta.unitLabel}`
                  : `z = ${item.zScore > 0 ? '+' : ''}${item.zScore.toFixed(2)}`;

              return (
                <button
                  key={item.eventId}
                  type="button"
                  onClick={() => onOpenStationPulse(item.entityId)}
                  className="flex w-full flex-col gap-2 bg-white px-3.5 py-3 text-left transition-colors hover:bg-[#F7F6F2] sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono text-[11px] text-[#787774]">
                        {formatHktShort(item.ts)} HKT
                      </span>
                      <span className="font-medium text-sm text-[#1D2022]">
                        {stationName(item.entityId)}
                      </span>
                      {tag && (
                        <span className="rounded border border-[#E6E4DE] bg-[#F6F5F1] px-1.5 py-0.5 text-[10px] text-[#6E6D69]">
                          {tag}
                        </span>
                      )}
                      <span className="rounded border border-[#E5E3DD] bg-white px-1.5 py-0.5 text-[11px] text-[#4B4A46]">
                        {mMeta.labelZh}
                      </span>
                      <span
                        className={`rounded border px-1.5 py-0.5 font-mono text-[10px] ${det.badgeClass}`}
                      >
                        {det.label}
                      </span>
                    </div>
                    <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-[#575652]">
                      <span>
                        实测{' '}
                        <strong className="font-mono text-[#1D2022]">
                          {formatValue(item.observedVal, mMeta.decimals)} {mMeta.unitLabel}
                        </strong>
                      </span>
                      <span className="text-[#8C8B85]">
                        vs 基线{' '}
                        <span className="font-mono">
                          {formatValue(item.baselineVal, mMeta.decimals)} {mMeta.unitLabel}
                        </span>
                      </span>
                      <span className="font-mono text-[11px] text-[#6E6D69]">{scoreLabel}</span>
                    </div>
                  </div>

                  <div className="flex shrink-0 items-center justify-between gap-2 sm:justify-end">
                    <span
                      className={`rounded border px-2 py-0.5 font-mono text-[10px] font-medium ${sev.className}`}
                    >
                      {sev.label}
                    </span>
                    <span className="text-[11px] font-medium text-[#1F5F8B]">
                      单站脉搏 →
                    </span>
                  </div>
                </button>
              );
            })}
          </div>
        )}
      </section>

      {/* 4. HKT Daily Station Summary Table */}
      <section className="rounded-[10px] border border-[#E6E4DE] bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[#EFECE6] pb-3">
          <div>
            <h2 className="text-sm font-semibold text-[#1D2022] sm:text-base">
              HKT 日度站点汇总表
            </h2>
            <p className="mt-0.5 text-xs text-[#6E6D69]">
              按香港时间（HKT）自然日统计各监测站均值、中位数 P50、极值与波动，点击站名进入单站脉搏
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2 text-xs">
            <select
              aria-label="日度汇总指标"
              value={summaryMetricId}
              onChange={(e) => {
                setSummaryMetricId(e.target.value);
                setSelectedDay('');
              }}
              className="rounded-md border border-[#E2E0DA] bg-white px-2.5 py-1.5 text-xs text-[#1D2022]"
            >
              {metricOptions.map((id) => {
                const mMeta = getMetricMeta(metricMap.get(id), id);
                return (
                  <option key={id} value={id}>
                    {mMeta.labelZh} ({mMeta.unitLabel})
                  </option>
                );
              })}
            </select>

            <select
              aria-label="HKT 日期"
              value={selectedDay || dailySummary?.dayHkt || ''}
              onChange={(e) => setSelectedDay(e.target.value)}
              disabled={!dailySummary || dailySummary.availableDays.length === 0}
              className="rounded-md border border-[#E2E0DA] bg-white px-2.5 py-1.5 font-mono text-xs text-[#1D2022] disabled:opacity-50"
            >
              {(dailySummary?.availableDays ?? []).map((day) => (
                <option key={day} value={day}>
                  {day} HKT
                </option>
              ))}
            </select>
          </div>
        </div>

        {summaryError && (
          <div className="mt-3 rounded-md border border-[#F2C6C6] bg-[#FDEBEC] px-3 py-2 text-xs text-[#9F2F2D]">
            日度汇总加载失败：{summaryError}
          </div>
        )}

        {summaryLoading && !dailySummary ? (
          <div className="mt-3 space-y-2">
            {[0, 1, 2, 3].map((i) => (
              <div
                key={i}
                className="h-10 animate-pulse rounded bg-[#FAF9F6]"
              />
            ))}
          </div>
        ) : !dailySummary || dailySummary.items.length === 0 ? (
          <div className="mt-3 rounded-md border border-dashed border-[#DFDDD6] bg-[#FAF9F6] px-4 py-8 text-center text-xs text-[#6E6D69]">
            所选指标与日期暂无日度汇总记录
          </div>
        ) : (
          <div className="mt-3 overflow-x-auto rounded-md border border-[#EFECE6]">
            <table className="min-w-[640px] w-full border-collapse text-left text-xs">
              <thead>
                <tr className="border-b border-[#EFECE6] bg-[#FAF9F6] text-[11px] font-medium text-[#6E6D69]">
                  <th className="px-3 py-2.5">监测站</th>
                  <th className="px-3 py-2.5 text-right">日均 ({summaryMeta.unitLabel})</th>
                  <th className="px-3 py-2.5 text-right">P50 中位</th>
                  <th className="px-3 py-2.5 text-right">最高</th>
                  <th className="px-3 py-2.5 text-right">最低</th>
                  <th className="px-3 py-2.5 text-right">标准差</th>
                  <th className="px-3 py-2.5 text-right">样本数</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-[#F2F1EC]">
                {dailySummary.items.map((row) => (
                  <tr
                    key={`${row.dayHkt}-${row.entityId}`}
                    className="transition-colors hover:bg-[#F7F6F2]"
                  >
                    <td className="px-3 py-2">
                      <button
                        type="button"
                        onClick={() => onOpenStationPulse(row.entityId)}
                        className="font-medium text-[#1F5F8B] hover:underline"
                      >
                        {stationName(row.entityId)}
                      </button>
                    </td>
                    <td className="px-3 py-2 text-right font-mono font-semibold text-[#1D2022]">
                      {formatValue(row.meanVal, summaryMeta.decimals)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#4B4A46]">
                      {formatValue(row.p50Val, summaryMeta.decimals)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#9E4722]">
                      {formatValue(row.maxVal, summaryMeta.decimals)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#1F5F8B]">
                      {formatValue(row.minVal, summaryMeta.decimals)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#6E6D69]">
                      {row.stddevVal === null ? '—' : formatValue(row.stddevVal, 2)}
                    </td>
                    <td className="px-3 py-2 text-right font-mono text-[#6E6D69]">
                      {row.sampleCount}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}
