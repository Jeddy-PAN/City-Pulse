import { useEffect, useMemo, useRef } from 'react';
import type { EntityInfo, MetricInfo, ObservationItem, WindowRange } from '../api/types';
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

interface StationPulseViewProps {
  entities: EntityInfo[];
  entitiesLoading: boolean;
  selectedStationId: string;
  onSelectStation: (entityId: string) => void;
  metrics: MetricInfo[];
  seriesByMetric: Record<string, ObservationItem[]>;
  range: WindowRange;
  fromIso: string | null;
  toIso: string | null;
  loading: boolean;
  error: string | null;
  onRetry: () => void;
}

interface PulseSeriesConfig {
  metricId: string;
  label: string;
  unit: string;
  decimals: number;
  color: string;
  yAxisIndex: 0 | 1;
  dashed?: boolean;
  items: ObservationItem[];
}

interface ChartPoint {
  value: [number, number];
  windDirection?: string;
  sourceFileId: string;
}

const PULSE_GROUP = 'station-pulse';

const QUICK_STATIONS = [
  'HK Observatory',
  'Chek Lap Kok',
  'Sha Tin',
  'Tai Mo Shan',
  'Central',
];

function LinkedMetricChart({
  title,
  subtitle,
  emptyTitle,
  emptyDetail,
  dualAxis,
  seriesConfigs,
  range,
  fromMs,
  toMs,
  loading,
}: {
  title: string;
  subtitle: string;
  emptyTitle: string;
  emptyDetail: string;
  dualAxis: boolean;
  seriesConfigs: PulseSeriesConfig[];
  range: WindowRange;
  fromMs: number | null;
  toMs: number | null;
  loading: boolean;
}) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);

  const activeConfigs = useMemo(
    () => seriesConfigs.filter((s) => s.items.length > 0),
    [seriesConfigs],
  );
  const hasData = activeConfigs.length > 0;

  useEffect(() => {
    const el = containerRef.current;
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

  useEffect(() => {
    const chart = chartRef.current;
    if (!chart) return;

    if (!hasData) {
      chart.group = '';
      chart.clear();
      return;
    }

    chart.group = PULSE_GROUP;
    echarts.connect(PULSE_GROUP);

    const metaByName = new Map(activeConfigs.map((cfg) => [cfg.label, cfg]));

    const hasLeft = activeConfigs.some((c) => c.yAxisIndex === 0);
    const hasRight = activeConfigs.some((c) => c.yAxisIndex === 1);

    const yAxisList = dualAxis
      ? [
          {
            type: 'value' as const,
            scale: true,
            name: hasLeft ? (seriesConfigs[0]?.unit ?? '') : '',
            nameGap: 10,
            nameTextStyle: { color: '#787774', fontSize: 10, fontFamily: 'var(--font-mono)' },
            axisLabel: { color: '#787774', fontSize: 11, fontFamily: 'var(--font-mono)' },
            splitLine: { lineStyle: { color: '#EFEEEA', type: 'dashed' as const } },
          },
          {
            type: 'value' as const,
            scale: true,
            name: hasRight ? (seriesConfigs[1]?.unit ?? '') : '',
            nameGap: 10,
            nameTextStyle: { color: '#787774', fontSize: 10, fontFamily: 'var(--font-mono)' },
            axisLabel: { color: '#787774', fontSize: 11, fontFamily: 'var(--font-mono)' },
            splitLine: { show: false },
          },
        ]
      : [
          {
            type: 'value' as const,
            scale: true,
            name: seriesConfigs[0]?.unit ?? '',
            nameGap: 10,
            nameTextStyle: { color: '#787774', fontSize: 10, fontFamily: 'var(--font-mono)' },
            axisLabel: { color: '#787774', fontSize: 11, fontFamily: 'var(--font-mono)' },
            splitLine: { lineStyle: { color: '#EFEEEA', type: 'dashed' as const } },
          },
        ];

    const series = activeConfigs.map((cfg) => {
      const points: ChartPoint[] = cfg.items
        .map((item) => ({
          value: [Date.parse(item.ts), item.value] as [number, number],
          windDirection: item.attrs?.wind_direction,
          sourceFileId: item.sourceFileId,
        }))
        .sort((a, b) => a.value[0] - b.value[0]);

      return {
        name: cfg.label,
        type: 'line' as const,
        yAxisIndex: dualAxis ? cfg.yAxisIndex : 0,
        smooth: 0.15,
        showSymbol: range === '24h' && points.length <= 150,
        symbolSize: 4,
        connectNulls: false,
        lineStyle: {
          width: 2,
          color: cfg.color,
          type: cfg.dashed ? ('dashed' as const) : ('solid' as const),
        },
        itemStyle: { color: cfg.color },
        emphasis: { focus: 'series' as const },
        data: points,
      };
    });

    const option: ECOption = {
      animationDuration: 260,
      legend: {
        top: 0,
        left: 0,
        itemWidth: 12,
        itemHeight: 8,
        textStyle: { color: '#4B4A46', fontSize: 11 },
      },
      grid: {
        top: 48,
        right: dualAxis && hasRight ? 48 : 20,
        bottom: 52,
        left: 48,
      },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'line', lineStyle: { color: '#B8B6AF', type: 'dashed' } },
        backgroundColor: 'rgba(255, 255, 255, 0.98)',
        borderColor: '#E2E0DA',
        borderWidth: 1,
        padding: [10, 12],
        textStyle: { color: '#1D2022', fontSize: 12, fontFamily: 'var(--font-sans)' },
        extraCssText: 'box-shadow: 0 2px 10px rgba(0,0,0,0.06); border-radius: 8px;',
        formatter: (params: unknown) => {
          const list = Array.isArray(params) ? params : [params];
          if (list.length === 0) return '';
          const first = list[0] as { data?: ChartPoint; axisValue?: number };
          const tsMs = first.data?.value?.[0] ?? first.axisValue ?? 0;
          const header = `<div style="font-family:var(--font-mono);font-size:11px;color:#6E6D69;margin-bottom:6px;padding-bottom:4px;border-bottom:1px solid #EFECE6;">${escapeHtml(formatHktFull(tsMs))}</div>`;
          const rows = list
            .map((entry) => {
              const e = entry as {
                color?: string;
                seriesName?: string;
                data?: ChartPoint;
              };
              const cfg = e.seriesName ? metaByName.get(e.seriesName) : undefined;
              const val = e.data?.value?.[1];
              const formatted =
                typeof val === 'number' ? formatValue(val, cfg?.decimals ?? 1) : '—';
              const dir = e.data?.windDirection
                ? `<span style="margin-left:6px;padding:1px 5px;border-radius:4px;background:#F3F2EE;color:#4B4A46;font-size:10px;">${escapeHtml(e.data.windDirection)}</span>`
                : '';
              const src = e.data?.sourceFileId
                ? `<span style="margin-left:8px;color:#9B9A95;font-family:var(--font-mono);font-size:10px;">#${escapeHtml(e.data.sourceFileId.slice(0, 8))}</span>`
                : '';
              return `<div style="display:flex;align-items:center;justify-content:space-between;gap:14px;margin:3px 0;">
                <span style="display:inline-flex;align-items:center;gap:6px;">
                  <span style="width:8px;height:8px;border-radius:9999px;background:${escapeHtml(String(e.color ?? '#1F5F8B'))};display:inline-block;"></span>
                  <span style="color:#2F3437;">${escapeHtml(String(e.seriesName ?? ''))}</span>
                </span>
                <span style="font-family:var(--font-mono);font-weight:600;color:#1D2022;">${formatted} ${escapeHtml(cfg?.unit ?? '')}${dir}${src}</span>
              </div>`;
            })
            .join('');
          return header + rows;
        },
      },
      xAxis: {
        type: 'time',
        min: fromMs ?? undefined,
        max: toMs ?? undefined,
        axisLine: { lineStyle: { color: '#E2E0DA' } },
        axisTick: { lineStyle: { color: '#E2E0DA' } },
        axisLabel: {
          color: '#787774',
          fontSize: 10,
          fontFamily: 'var(--font-mono)',
          formatter: (val: number) =>
            range === '24h' ? formatHktTime(val) : formatHktShort(val),
        },
        splitLine: { show: false },
      },
      yAxis: yAxisList,
      dataZoom: [
        { type: 'inside', xAxisIndex: 0, filterMode: 'none' },
        {
          type: 'slider',
          xAxisIndex: 0,
          height: 16,
          bottom: 8,
          borderColor: '#E8E7E3',
          backgroundColor: '#F7F6F3',
          fillerColor: 'rgba(31, 95, 139, 0.12)',
          handleStyle: { color: '#FFFFFF', borderColor: '#B8B6AF' },
          textStyle: { color: '#787774', fontSize: 10, fontFamily: 'var(--font-mono)' },
          labelFormatter: (value: number) => formatHktShort(value),
        },
      ],
      series,
    };

    chart.setOption(option, { notMerge: true });
  }, [activeConfigs, dualAxis, fromMs, hasData, range, seriesConfigs, toMs]);

  return (
    <section className="rounded-[10px] border border-[#E8E7E3] bg-white">
      <div className="flex flex-wrap items-baseline justify-between gap-2 border-b border-[#EFECE6] px-5 py-3">
        <div className="flex items-baseline gap-2">
          <h3 className="text-sm font-semibold text-[#1D2022]">{title}</h3>
          <span className="text-xs text-[#787774]">{subtitle}</span>
        </div>
        <span className="font-mono text-[11px] text-[#8C8B85]">
          {hasData ? 'echarts.connect · 时间轴联动' : '无传感器数据'}
        </span>
      </div>

      <div className="relative h-[260px] w-full px-3 py-2 sm:h-[275px]">
        <div ref={containerRef} className="h-full w-full" />

        {loading && !hasData && (
          <div className="pointer-events-none absolute inset-0 flex flex-col justify-between bg-white p-5">
            <div className="h-3 w-36 animate-pulse rounded bg-[#EFEEEA]" />
            <div className="my-auto h-28 w-full animate-pulse rounded bg-[#F5F4F0]" />
            <div className="h-3 w-full animate-pulse rounded bg-[#EFEEEA]" />
          </div>
        )}

        {!loading && !hasData && (
          <div className="absolute inset-0 flex flex-col items-center justify-center bg-white px-4 text-center">
            <span className="rounded-full bg-[#F3F2EE] px-2.5 py-0.5 text-[11px] font-medium text-[#6E6D69]">
              NO SENSOR DATA
            </span>
            <p className="mt-2 text-sm font-medium text-[#4B4A46]">{emptyTitle}</p>
            <p className="mt-1 text-xs text-[#8C8B85]">{emptyDetail}</p>
          </div>
        )}

        {loading && hasData && (
          <div className="pointer-events-none absolute right-5 top-3 rounded-md border border-[#E8E7E3] bg-white/95 px-2.5 py-1 text-xs text-[#6E6D69]">
            更新中...
          </div>
        )}
      </div>
    </section>
  );
}

export function StationPulseView({
  entities,
  entitiesLoading,
  selectedStationId,
  onSelectStation,
  metrics,
  seriesByMetric,
  range,
  fromIso,
  toIso,
  loading,
  error,
  onRetry,
}: StationPulseViewProps) {
  const metricMap = useMemo(
    () => new Map(metrics.map((m) => [m.metricId, m])),
    [metrics],
  );

  const quickButtons = useMemo(() => {
    const byName = new Map(entities.map((e) => [e.nameEn, e]));
    return QUICK_STATIONS.map((name) => byName.get(name)).filter(
      (e): e is EntityInfo => Boolean(e),
    );
  }, [entities]);

  const snapshotCards = useMemo(() => {
    return METRIC_ORDER.map((metricId) => {
      const mInfo = metricMap.get(metricId);
      const meta = getMetricMeta(mInfo, metricId);
      const items = seriesByMetric[metricId] ?? [];
      const latest = items.length > 0 ? items[items.length - 1] : null;
      return { metricId, meta, latest };
    });
  }, [metricMap, seriesByMetric]);

  const fromMs = fromIso ? Date.parse(fromIso) : null;
  const toMs = toIso ? Date.parse(toIso) - 1000 : null;

  const tempMeta = getMetricMeta(metricMap.get('weather.temperature'), 'weather.temperature');
  const humMeta = getMetricMeta(metricMap.get('weather.humidity'), 'weather.humidity');
  const windMeta = getMetricMeta(metricMap.get('weather.wind.speed'), 'weather.wind.speed');
  const gustMeta = getMetricMeta(metricMap.get('weather.wind.gust'), 'weather.wind.gust');
  const presMeta = getMetricMeta(metricMap.get('weather.pressure'), 'weather.pressure');
  const visMeta = getMetricMeta(metricMap.get('weather.visibility'), 'weather.visibility');

  return (
    <div className="space-y-4">
      {/* Station selector & quick switcher */}
      <section className="rounded-[10px] border border-[#E8E7E3] bg-white px-5 py-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-3">
            <label htmlFor="station-select" className="text-xs font-medium text-[#6E6D69]">
              监测站点
            </label>
            <select
              id="station-select"
              value={selectedStationId}
              disabled={entitiesLoading || entities.length === 0}
              onChange={(e) => onSelectStation(e.target.value)}
              className="min-w-[210px] rounded-md border border-[#E2E0DA] bg-[#FBFBFA] px-3 py-1.5 text-xs font-medium text-[#1D2022] focus:border-[#B8B6AF] focus:bg-white focus:outline-none"
            >
              {entities.length === 0 ? (
                <option value="">加载站点中...</option>
              ) : (
                entities.map((entity) => (
                  <option key={entity.entityId} value={entity.entityId}>
                    {entity.nameEn}
                  </option>
                ))
              )}
            </select>
            <span className="font-mono text-[11px] text-[#8C8B85]">
              {selectedStationId || '—'}
            </span>
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            {quickButtons.map((entity) => {
              const active = entity.entityId === selectedStationId;
              return (
                <button
                  key={entity.entityId}
                  type="button"
                  onClick={() => onSelectStation(entity.entityId)}
                  className={`rounded-md border px-2.5 py-1 text-xs font-medium transition-colors ${
                    active
                      ? 'border-[#1D2022] bg-[#1D2022] text-white'
                      : 'border-[#E5E3DD] bg-[#FBFBFA] text-[#4B4A46] hover:bg-[#F3F2EE]'
                  }`}
                >
                  {entity.nameEn}
                </button>
              );
            })}
          </div>
        </div>
      </section>

      {error && (
        <div className="flex items-center justify-between gap-3 rounded-[10px] border border-[#F2C6C6] bg-[#FDEBEC] px-4 py-3 text-xs text-[#9F2F2D]">
          <span>单站多维数据加载异常：{error}</span>
          <button
            type="button"
            onClick={onRetry}
            className="rounded border border-[#E2A7A7] bg-white px-2.5 py-1 font-medium text-[#9F2F2D] hover:bg-[#FFF5F5]"
          >
            重试
          </button>
        </div>
      )}

      {/* 6-metric snapshot strip */}
      <section
        aria-label="Single station latest snapshot"
        className="grid grid-cols-2 gap-2.5 sm:grid-cols-3 lg:grid-cols-6"
      >
        {snapshotCards.map(({ metricId, meta, latest }) => {
          if (loading && !latest) {
            return (
              <div
                key={metricId}
                className="h-[88px] animate-pulse rounded-[10px] border border-[#E8E7E3] bg-white p-3.5"
              >
                <div className="h-3 w-16 rounded bg-[#EFEEEA]" />
                <div className="mt-3 h-6 w-14 rounded bg-[#EFEEEA]" />
              </div>
            );
          }

          const windDir = latest?.attrs?.wind_direction;
          return (
            <div
              key={metricId}
              className="rounded-[10px] border border-[#E8E7E3] bg-white px-3.5 py-3"
            >
              <div className="flex items-center justify-between gap-1">
                <span className="truncate text-[11px] font-medium text-[#6E6D69]">
                  {meta.labelZh}
                </span>
                {windDir && (
                  <span className="shrink-0 rounded bg-[#F3F2EE] px-1.5 py-px text-[10px] text-[#575652]">
                    {windDir}
                  </span>
                )}
              </div>
              <div className="mt-1.5 flex items-baseline gap-1">
                <span className="font-mono text-xl font-semibold tracking-tight text-[#1D2022] tabular-nums">
                  {latest ? formatValue(latest.value, meta.decimals) : '—'}
                </span>
                <span className="text-[11px] text-[#787774]">
                  {latest ? meta.unitLabel : ''}
                </span>
              </div>
              <p className="mt-1 font-mono text-[10px] text-[#8C8B85]">
                {latest ? `${formatHktTime(latest.ts)} HKT` : '当前窗口未观测'}
              </p>
            </div>
          );
        })}
      </section>

      {/* 3 Linked Small-Multiple Charts */}
      <div className="space-y-4">
        <LinkedMetricChart
          title="温湿组合 · Temperature & Humidity"
          subtitle={selectedStationId ? `${stationName(selectedStationId)} · 双轴走势` : ''}
          emptyTitle="该监测站未部署温湿度传感器"
          emptyDetail="当前窗口内无气温或相对湿度记录，可切换至 HK Observatory 或 Sha Tin 查看"
          dualAxis={true}
          seriesConfigs={[
            {
              metricId: 'weather.temperature',
              label: `${tempMeta.labelZh} (${tempMeta.unitLabel})`,
              unit: tempMeta.unitLabel,
              decimals: tempMeta.decimals,
              color: '#C45A2D',
              yAxisIndex: 0,
              items: seriesByMetric['weather.temperature'] ?? [],
            },
            {
              metricId: 'weather.humidity',
              label: `${humMeta.labelZh} (${humMeta.unitLabel})`,
              unit: humMeta.unitLabel,
              decimals: humMeta.decimals,
              color: '#1F5F8B',
              yAxisIndex: 1,
              items: seriesByMetric['weather.humidity'] ?? [],
            },
          ]}
          range={range}
          fromMs={fromMs}
          toMs={toMs}
          loading={loading}
        />

        <LinkedMetricChart
          title="风力组合 · Wind Speed & Gust"
          subtitle="同轴风速对比 · Tooltip 含风向与文件溯源"
          emptyTitle="该监测站未部署风速传感器"
          emptyDetail="当前窗口内无平均风速或最大阵风记录，可切换至 Chek Lap Kok 或 Central Pier 查看"
          dualAxis={false}
          seriesConfigs={[
            {
              metricId: 'weather.wind.speed',
              label: `${windMeta.labelZh} (${windMeta.unitLabel})`,
              unit: windMeta.unitLabel,
              decimals: windMeta.decimals,
              color: '#2D7A56',
              yAxisIndex: 0,
              items: seriesByMetric['weather.wind.speed'] ?? [],
            },
            {
              metricId: 'weather.wind.gust',
              label: `${gustMeta.labelZh} (${gustMeta.unitLabel})`,
              unit: gustMeta.unitLabel,
              decimals: gustMeta.decimals,
              color: '#8C5383',
              yAxisIndex: 0,
              dashed: true,
              items: seriesByMetric['weather.wind.gust'] ?? [],
            },
          ]}
          range={range}
          fromMs={fromMs}
          toMs={toMs}
          loading={loading}
        />

        <LinkedMetricChart
          title="气压与能见度 · Pressure & Visibility"
          subtitle="双轴大气状态演变"
          emptyTitle="该监测站未部署气压与能见度传感器"
          emptyDetail="海平面气压与能见度仅部分站点提供，可切换至 HK Observatory 或 Chek Lap Kok 查看"
          dualAxis={true}
          seriesConfigs={[
            {
              metricId: 'weather.pressure',
              label: `${presMeta.labelZh} (${presMeta.unitLabel})`,
              unit: presMeta.unitLabel,
              decimals: presMeta.decimals,
              color: '#4D6475',
              yAxisIndex: 0,
              items: seriesByMetric['weather.pressure'] ?? [],
            },
            {
              metricId: 'weather.visibility',
              label: `${visMeta.labelZh} (${visMeta.unitLabel})`,
              unit: visMeta.unitLabel,
              decimals: visMeta.decimals,
              color: '#B5841F',
              yAxisIndex: 1,
              items: seriesByMetric['weather.visibility'] ?? [],
            },
          ]}
          range={range}
          fromMs={fromMs}
          toMs={toMs}
          loading={loading}
        />
      </div>
    </div>
  );
}
