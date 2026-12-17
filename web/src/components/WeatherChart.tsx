import { useEffect, useMemo, useRef } from 'react';
import { echarts, type ECOption } from '../lib/echarts';
import type { ObservationItem, WindowRange } from '../api/types';
import {
  escapeHtml,
  formatHktFull,
  formatHktShort,
  formatHktTime,
  formatValue,
  MAX_SELECTED_STATIONS,
  SERIES_PALETTE,
  stationName,
  type MetricMeta,
} from '../lib/format';

interface WeatherChartProps {
  meta: MetricMeta;
  range: WindowRange;
  selectedEntities: string[];
  observations: ObservationItem[];
  fromIso: string | null;
  toIso: string | null;
  loading: boolean;
  error: string | null;
  onRemoveEntity: (entityId: string) => void;
  onResetDefault: () => void;
  onClearAll: () => void;
  onRetry: () => void;
}

interface ChartPoint {
  value: [number, number];
  windDirection?: string;
  sourceFileId: string;
}

export function WeatherChart({
  meta,
  range,
  selectedEntities,
  observations,
  fromIso,
  toIso,
  loading,
  error,
  onRemoveEntity,
  onResetDefault,
  onClearAll,
  onRetry,
}: WeatherChartProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);

  const groupedSeries = useMemo(() => {
    const byEntity = new Map<string, ChartPoint[]>();
    for (const id of selectedEntities) {
      byEntity.set(id, []);
    }
    for (const item of observations) {
      const list = byEntity.get(item.entityId);
      if (!list) continue;
      list.push({
        value: [Date.parse(item.ts), item.value],
        windDirection: item.attrs?.wind_direction,
        sourceFileId: item.sourceFileId,
      });
    }
    for (const list of byEntity.values()) {
      list.sort((a, b) => a.value[0] - b.value[0]);
    }
    return byEntity;
  }, [observations, selectedEntities]);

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

    if (selectedEntities.length === 0 || observations.length === 0) {
      chart.clear();
      return;
    }

    const showSymbol = range === '24h' && observations.length / selectedEntities.length <= 160;
    const series = selectedEntities.map((entityId, idx) => {
      const color = SERIES_PALETTE[idx % SERIES_PALETTE.length];
      return {
        name: stationName(entityId),
        type: 'line' as const,
        smooth: 0.15,
        showSymbol,
        symbolSize: 4,
        connectNulls: false,
        lineStyle: { width: 2, color },
        itemStyle: { color },
        emphasis: { focus: 'series' as const },
        data: groupedSeries.get(entityId) ?? [],
      };
    });

    const option: ECOption = {
      animationDuration: 280,
      grid: {
        top: 22,
        right: 20,
        bottom: 62,
        left: 52,
      },
      tooltip: {
        trigger: 'axis',
        backgroundColor: 'rgba(255, 255, 255, 0.98)',
        borderColor: '#E2E0DA',
        borderWidth: 1,
        padding: [10, 12],
        textStyle: {
          color: '#1D2022',
          fontSize: 12,
          fontFamily: 'var(--font-sans)',
        },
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
              const val = e.data?.value?.[1];
              const formatted =
                typeof val === 'number' ? formatValue(val, meta.decimals) : '—';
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
                <span style="font-family:var(--font-mono);font-weight:600;color:#1D2022;">${formatted} ${escapeHtml(meta.unitLabel)}${dir}${src}</span>
              </div>`;
            })
            .join('');
          return header + rows;
        },
      },
      xAxis: {
        type: 'time',
        boundaryGap: ['0%', '0%'],
        axisLine: { lineStyle: { color: '#E2E0DA' } },
        axisTick: { lineStyle: { color: '#E2E0DA' } },
        axisLabel: {
          color: '#787774',
          fontSize: 11,
          fontFamily: 'var(--font-mono)',
          formatter: (val: number) =>
            range === '24h' ? formatHktTime(val) : formatHktShort(val),
        },
        splitLine: { show: false },
      },
      yAxis: {
        type: 'value',
        scale: true,
        axisLabel: {
          color: '#787774',
          fontSize: 11,
          fontFamily: 'var(--font-mono)',
          formatter: (v: number) => `${v}`,
        },
        splitLine: {
          lineStyle: { color: '#EFEEEA', type: 'dashed' },
        },
      },
      dataZoom: [
        {
          type: 'inside',
          xAxisIndex: 0,
          filterMode: 'none',
        },
        {
          type: 'slider',
          xAxisIndex: 0,
          height: 20,
          bottom: 12,
          borderColor: '#E8E7E3',
          backgroundColor: '#F7F6F3',
          fillerColor: 'rgba(31, 95, 139, 0.12)',
          handleStyle: { color: '#FFFFFF', borderColor: '#B8B6AF' },
          moveHandleStyle: { color: '#D4D2CC' },
          textStyle: {
            color: '#787774',
            fontSize: 10,
            fontFamily: 'var(--font-mono)',
          },
          labelFormatter: (value: number) => formatHktShort(value),
        },
      ],
      series,
    };

    chart.setOption(option, { notMerge: true });
  }, [groupedSeries, meta, observations.length, range, selectedEntities]);

  const showEmptySelection = selectedEntities.length === 0;
  const showNoData = !loading && !error && selectedEntities.length > 0 && observations.length === 0;

  return (
    <div className="flex flex-col rounded-[10px] border border-[#E8E7E3] bg-white">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[#EFECE6] px-5 py-4">
        <div>
          <div className="flex items-center gap-2">
            <h2 className="text-sm font-semibold text-[#1D2022]">
              {meta.labelZh}时序对比
            </h2>
            <span className="font-mono text-xs text-[#787774]">
              ({meta.unitLabel})
            </span>
          </div>
          <p className="mt-0.5 font-mono text-[11px] text-[#787774]">
            {fromIso && toIso
              ? `${formatHktFull(fromIso)} — ${formatHktFull(Date.parse(toIso) - 1000)}`
              : '等待选择观测窗口'}
          </p>
        </div>

        <div className="flex items-center gap-2 text-xs">
          <span className="text-[#787774]">
            已选 {selectedEntities.length}/{MAX_SELECTED_STATIONS}
          </span>
          <button
            type="button"
            onClick={onResetDefault}
            className="rounded-md border border-[#E2E0DA] bg-[#FBFBFA] px-2.5 py-1 font-medium text-[#4B4A46] transition-colors hover:bg-[#F3F2EE]"
          >
            默认站点
          </button>
          {selectedEntities.length > 0 && (
            <button
              type="button"
              onClick={onClearAll}
              className="rounded-md border border-[#E2E0DA] bg-white px-2.5 py-1 font-medium text-[#6E6D69] transition-colors hover:bg-[#F7F6F3]"
            >
              清空
            </button>
          )}
        </div>
      </div>

      {/* Selected station chips */}
      <div className="flex min-h-[42px] flex-wrap items-center gap-1.5 border-b border-[#F4F3EF] px-5 py-2.5">
        {selectedEntities.length === 0 ? (
          <span className="text-xs text-[#8C8B85]">
            请从右侧排行榜点击任意监测站加入对比折线图
          </span>
        ) : (
          selectedEntities.map((entityId, idx) => {
            const color = SERIES_PALETTE[idx % SERIES_PALETTE.length];
            return (
              <span
                key={entityId}
                className="inline-flex items-center gap-1.5 rounded-full border border-[#E8E7E3] bg-[#FBFBFA] py-0.5 pl-2.5 pr-1.5 text-xs text-[#2F3437]"
              >
                <span
                  className="h-2 w-2 rounded-full"
                  style={{ backgroundColor: color }}
                />
                <span>{stationName(entityId)}</span>
                <button
                  type="button"
                  onClick={() => onRemoveEntity(entityId)}
                  aria-label={`移除 ${stationName(entityId)}`}
                  className="ml-0.5 inline-flex h-4 w-4 items-center justify-center rounded-full text-[#8C8B85] transition-colors hover:bg-[#EAE8E2] hover:text-[#1D2022]"
                >
                  <svg viewBox="0 0 12 12" className="h-2.5 w-2.5" fill="none" stroke="currentColor" strokeWidth="1.6">
                    <path d="M3 3l6 6M9 3l-6 6" />
                  </svg>
                </button>
              </span>
            );
          })
        )}
      </div>

      {/* Chart Canvas & Overlays */}
      <div className="relative h-[360px] w-full px-2 py-2 sm:h-[396px]">
        <div ref={containerRef} className="h-full w-full" />

        {loading && observations.length === 0 && selectedEntities.length > 0 && (
          <div className="pointer-events-none absolute inset-4 flex flex-col justify-between rounded-md bg-white/75 p-4">
            <div className="h-3 w-40 animate-pulse rounded bg-[#EFEEEA]" />
            <div className="my-auto space-y-3">
              <div className="h-px w-full bg-[#F0EFEA]" />
              <div className="h-24 w-full animate-pulse rounded bg-[#F5F4F0]" />
              <div className="h-px w-full bg-[#F0EFEA]" />
            </div>
            <div className="h-4 w-full animate-pulse rounded bg-[#F0EFEA]" />
          </div>
        )}

        {loading && observations.length > 0 && (
          <div className="pointer-events-none absolute right-5 top-4 rounded-md border border-[#E8E7E3] bg-white/95 px-2.5 py-1 text-xs text-[#6E6D69]">
            正在加载时序数据...
          </div>
        )}

        {error && (
          <div className="absolute inset-0 flex flex-col items-center justify-center bg-white/90 px-6 text-center">
            <p className="text-sm font-medium text-[#9F2F2D]">时序查询失败：{error}</p>
            <button
              type="button"
              onClick={onRetry}
              className="mt-3 rounded-md bg-[#1D2022] px-3 py-1.5 text-xs font-medium text-white hover:bg-[#333638]"
            >
              重试加载
            </button>
          </div>
        )}

        {!error && showEmptySelection && (
          <div className="absolute inset-0 flex flex-col items-center justify-center px-6 text-center">
            <p className="text-sm font-medium text-[#4B4A46]">未选择对比站点</p>
            <p className="mt-1 text-xs text-[#8C8B85]">
              点击右侧全港站点排行榜中的任意行，或恢复默认代表站点
            </p>
            <button
              type="button"
              onClick={onResetDefault}
              className="mt-3 rounded-md border border-[#E2E0DA] bg-[#FBFBFA] px-3 py-1.5 text-xs font-medium text-[#1D2022] hover:bg-[#F0EFEA]"
            >
              恢复默认站点
            </button>
          </div>
        )}

        {!error && showNoData && (
          <div className="absolute inset-0 flex flex-col items-center justify-center px-6 text-center">
            <p className="text-sm font-medium text-[#4B4A46]">当前窗口内暂无观测数据</p>
            <p className="mt-1 text-xs text-[#8C8B85]">
              可切换更长的时间范围（3d / 7d）或选择其他监测站
            </p>
          </div>
        )}
      </div>
    </div>
  );
}
