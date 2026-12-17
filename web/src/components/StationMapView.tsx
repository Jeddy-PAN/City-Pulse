import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ObservationItem } from '../api/types';
import hkGeoJson from '../data/hk-districts.geo.json';
import { lookupStationGeo, type StationGeoInfo } from '../data/hkWeatherStations';
import { echarts, type ECOption } from '../lib/echarts';
import {
  escapeHtml,
  formatHktFull,
  formatHktTime,
  formatValue,
  stationName,
  type MetricMeta,
} from '../lib/format';

interface StationMapViewProps {
  metricId: string;
  meta: MetricMeta;
  items: ObservationItem[];
  latestTs: string | null;
  loading: boolean;
  error: string | null;
  onRetry: () => void;
  onOpenStationPulse: (entityId: string) => void;
  onAddToOverview: (entityId: string) => void;
}

interface MapDatum {
  name: string;
  entityId: string;
  value: [number, number, number];
  obs: ObservationItem;
  geo: StationGeoInfo;
  extremeTag?: '最高' | '最低';
}

const DEFAULT_CENTER: [number, number] = [114.15, 22.36];
const DEFAULT_ZOOM = 1.15;

let hkMapRegistered = false;

function ensureHkMapRegistered() {
  if (!hkMapRegistered) {
    echarts.registerMap('HK', hkGeoJson as Parameters<typeof echarts.registerMap>[1]);
    hkMapRegistered = true;
  }
}

function visualColorsForMetric(metricId: string): string[] {
  switch (metricId) {
    case 'weather.temperature':
      return ['#2B6CB0', '#E8B84B', '#C45A2D'];
    case 'weather.humidity':
      return ['#D9C5A0', '#2B7A9E', '#1B4965'];
    case 'weather.wind.speed':
    case 'weather.wind.gust':
      return ['#74B49B', '#2D7A56', '#6B4E71'];
    default:
      return ['#9BB1C2', '#1F5F8B'];
  }
}

export function StationMapView({
  metricId,
  meta,
  items,
  latestTs,
  loading,
  error,
  onRetry,
  onOpenStationPulse,
  onAddToOverview,
}: StationMapViewProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const chartRef = useRef<echarts.ECharts | null>(null);
  const [selectedEntityId, setSelectedEntityId] = useState<string | null>(null);

  const {
    points,
    extremes,
    maxPoint,
    minPoint,
    avgValue,
  } = useMemo(() => {
    const matched: MapDatum[] = [];
    let maxD: MapDatum | null = null;
    let minD: MapDatum | null = null;
    let sum = 0;

    for (const item of items) {
      const geo = lookupStationGeo(item.entityId);
      if (!geo) continue;
      const datum: MapDatum = {
        name: stationName(item.entityId),
        entityId: item.entityId,
        value: [geo.lon, geo.lat, item.value],
        obs: item,
        geo,
      };
      matched.push(datum);
      sum += item.value;
      if (!maxD || item.value > maxD.obs.value) maxD = datum;
      if (!minD || item.value < minD.obs.value) minD = datum;
    }

    if (maxD) maxD.extremeTag = '最高';
    if (minD && minD !== maxD) minD.extremeTag = '最低';

    const extremeList: MapDatum[] = [];
    if (maxD) extremeList.push(maxD);
    if (minD && minD !== maxD) extremeList.push(minD);

    return {
      points: matched,
      extremes: extremeList,
      maxPoint: maxD,
      minPoint: minD,
      avgValue: matched.length > 0 ? sum / matched.length : null,
    };
  }, [items]);

  // Clear selected station if it is absent after switching metrics
  useEffect(() => {
    if (selectedEntityId && !points.some((p) => p.entityId === selectedEntityId)) {
      setSelectedEntityId(null);
    }
  }, [points, selectedEntityId]);

  const selectedPoint = useMemo(
    () => points.find((p) => p.entityId === selectedEntityId) ?? null,
    [points, selectedEntityId],
  );

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    ensureHkMapRegistered();

    const instance = echarts.init(el, undefined, { renderer: 'canvas' });
    chartRef.current = instance;

    instance.on('click', (params) => {
      const data = params.data as MapDatum | undefined;
      if (data?.entityId) {
        setSelectedEntityId(data.entityId);
      }
    });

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

    if (points.length === 0) {
      chart.clear();
      return;
    }

    const rawMin = minPoint?.obs.value ?? 0;
    const rawMax = maxPoint?.obs.value ?? 1;
    const vmin = rawMin === rawMax ? rawMin - 1 : rawMin;
    const vmax = rawMin === rawMax ? rawMax + 1 : rawMax;

    const option: ECOption = {
      animationDuration: 280,
      tooltip: {
        trigger: 'item',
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
          const p = params as { data?: MapDatum };
          const d = p.data;
          if (!d) return '';
          const valStr = formatValue(d.obs.value, meta.decimals);
          const windDir = d.obs.attrs?.wind_direction;
          const extremeBadge = d.extremeTag
            ? `<span style="margin-left:6px;padding:1px 6px;border-radius:9999px;background:${d.extremeTag === '最高' ? '#FDEBEC' : '#E1F3FE'};color:${d.extremeTag === '最高' ? '#9F2F2D' : '#1F6C9F'};font-size:10px;font-weight:600;">${escapeHtml(d.extremeTag)}</span>`
            : '';
          const dirBadge = windDir
            ? `<span style="margin-left:6px;padding:1px 5px;border-radius:4px;background:#F3F2EE;color:#4B4A46;font-size:10px;">${escapeHtml(windDir)}</span>`
            : '';
          return `
            <div style="min-width:190px;">
              <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:4px;">
                <span style="font-weight:600;color:#1D2022;">${escapeHtml(d.name)}</span>
                ${extremeBadge}
              </div>
              <div style="font-family:var(--font-mono);font-size:10px;color:#787774;margin-bottom:6px;">
                ${escapeHtml(d.geo.code)} · 海拔 ${d.geo.elevationM} m
              </div>
              <div style="display:flex;align-items:baseline;gap:4px;padding:4px 0;border-top:1px solid #EFECE6;border-bottom:1px solid #EFECE6;">
                <span style="font-family:var(--font-mono);font-size:16px;font-weight:700;color:#1D2022;">${valStr}</span>
                <span style="font-size:11px;color:#6E6D69;">${escapeHtml(meta.unitLabel)}</span>
                ${dirBadge}
              </div>
              <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;margin-top:6px;font-family:var(--font-mono);font-size:10px;color:#8C8B85;">
                <span>${escapeHtml(formatHktTime(d.obs.ts))} HKT</span>
                <span>#${escapeHtml(d.obs.sourceFileId.slice(0, 8))}</span>
              </div>
            </div>
          `;
        },
      },
      visualMap: {
        type: 'continuous',
        min: vmin,
        max: vmax,
        dimension: 2,
        seriesIndex: [0, 1],
        calculable: false,
        orient: 'vertical',
        left: 14,
        bottom: 14,
        itemWidth: 11,
        itemHeight: 88,
        text: [`${formatValue(vmax, meta.decimals)} ${meta.unitLabel}`, `${formatValue(vmin, meta.decimals)}`],
        textStyle: {
          color: '#575652',
          fontSize: 10,
          fontFamily: 'var(--font-mono)',
        },
        inRange: {
          color: visualColorsForMetric(metricId),
        },
      },
      geo: {
        map: 'HK',
        roam: true,
        zoom: DEFAULT_ZOOM,
        center: DEFAULT_CENTER,
        scaleLimit: { min: 0.9, max: 6 },
        itemStyle: {
          areaColor: '#EEEDE8',
          borderColor: '#D2D0C8',
          borderWidth: 1,
        },
        emphasis: {
          label: {
            show: true,
            color: '#2F3437',
            fontSize: 10,
            fontFamily: 'var(--font-sans)',
          },
          itemStyle: {
            areaColor: '#E6E4DC',
          },
        },
      },
      series: [
        {
          name: '监测站',
          type: 'scatter',
          coordinateSystem: 'geo',
          data: points,
          symbolSize: (_val: unknown, params: unknown) => {
            const p = params as { data?: MapDatum };
            return p.data?.entityId === selectedEntityId ? 15 : 10;
          },
          itemStyle: {
            borderColor: '#FFFFFF',
            borderWidth: 1.5,
            opacity: 0.95,
          },
          emphasis: {
            scale: 1.35,
            itemStyle: {
              borderColor: '#1D2022',
              borderWidth: 2,
            },
          },
        },
        {
          name: '极值站',
          type: 'effectScatter',
          coordinateSystem: 'geo',
          data: extremes,
          symbolSize: 13,
          showEffectOn: 'render',
          rippleEffect: {
            brushType: 'stroke',
            scale: 2.5,
            period: 4.5,
          },
          itemStyle: {
            borderColor: '#FFFFFF',
            borderWidth: 1.5,
          },
          zlevel: 1,
        },
      ],
    };

    chart.setOption(option, { notMerge: true });
  }, [extremes, maxPoint, meta, metricId, minPoint, points, selectedEntityId]);

  const handleResetViewport = useCallback(() => {
    chartRef.current?.setOption({
      geo: {
        center: DEFAULT_CENTER,
        zoom: DEFAULT_ZOOM,
      },
    });
  }, []);

  return (
    <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
      {/* Left 8 cols: Hong Kong Geo Map */}
      <div className="flex flex-col overflow-hidden rounded-[10px] border border-[#E8E7E3] bg-white lg:col-span-8">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#EFECE6] px-5 py-3.5">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-sm font-semibold text-[#1D2022]">
                {meta.labelZh}空间分布
              </h2>
              <span className="font-mono text-xs text-[#787774]">
                ({meta.unitLabel})
              </span>
            </div>
            <p className="mt-0.5 text-[11px] text-[#787774]">
              支持滚轮缩放与拖拽 · 点击监测站查看详情与多维脉搏
            </p>
          </div>

          <div className="flex items-center gap-2.5 text-xs">
            <span className="rounded-full bg-[#EDF3EC] px-2.5 py-0.5 font-mono text-[11px] font-medium text-[#346538]">
              已定位 {points.length} / {items.length} 站
            </span>
            <button
              type="button"
              onClick={handleResetViewport}
              className="rounded-md border border-[#E2E0DA] bg-[#FBFBFA] px-2.5 py-1 font-medium text-[#4B4A46] transition-colors hover:bg-[#F3F2EE]"
            >
              重置视角
            </button>
          </div>
        </div>

        <div className="relative h-[400px] w-full bg-[#F5F6F7] sm:h-[490px]">
          <div ref={containerRef} className="h-full w-full" />

          {loading && points.length === 0 && (
            <div className="pointer-events-none absolute inset-0 flex flex-col justify-between bg-[#F5F6F7]/90 p-6">
              <div className="h-3 w-36 animate-pulse rounded bg-[#E3E4E6]" />
              <div className="mx-auto h-52 w-3/4 animate-pulse rounded-lg bg-[#EAEBED]" />
              <div className="h-4 w-44 animate-pulse rounded bg-[#E3E4E6]" />
            </div>
          )}

          {error && (
            <div className="absolute inset-0 flex flex-col items-center justify-center bg-white/90 px-6 text-center">
              <p className="text-sm font-medium text-[#9F2F2D]">地图快照加载失败：{error}</p>
              <button
                type="button"
                onClick={onRetry}
                className="mt-3 rounded-md bg-[#1D2022] px-3 py-1.5 text-xs font-medium text-white hover:bg-[#333638]"
              >
                重试加载
              </button>
            </div>
          )}

          {!loading && !error && points.length === 0 && (
            <div className="absolute inset-0 flex flex-col items-center justify-center bg-[#F5F6F7]/95 px-6 text-center">
              <p className="text-sm font-medium text-[#4B4A46]">当前指标暂无可定位观测站点</p>
              <p className="mt-1 text-xs text-[#8C8B85]">请切换其他指标或点击刷新</p>
            </div>
          )}
        </div>
      </div>

      {/* Right 4 cols: Station Detail / Spatial Summary Card */}
      <aside className="flex flex-col justify-between rounded-[10px] border border-[#E8E7E3] bg-white p-5 lg:col-span-4">
        {selectedPoint ? (
          <div className="space-y-4">
            <div className="flex items-start justify-between gap-2 border-b border-[#EFECE6] pb-3.5">
              <div>
                <div className="flex items-center gap-2">
                  <h3 className="text-base font-semibold text-[#1D2022]">
                    {selectedPoint.name}
                  </h3>
                  <span className="rounded bg-[#F3F2EE] px-1.5 py-0.5 font-mono text-[10px] font-medium text-[#575652]">
                    {selectedPoint.geo.code}
                  </span>
                </div>
                <p className="mt-0.5 text-xs text-[#787774]">
                  {selectedPoint.geo.name}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setSelectedEntityId(null)}
                className="shrink-0 rounded-md border border-[#E2E0DA] bg-[#FBFBFA] px-2.5 py-1 text-xs font-medium text-[#575652] hover:bg-[#F3F2EE]"
              >
                返回摘要
              </button>
            </div>

            <div className="rounded-lg border border-[#EFECE6] bg-[#FBFBFA] p-4">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-medium text-[#6E6D69]">
                  {meta.labelZh} · 当前最新
                </span>
                {selectedPoint.extremeTag && (
                  <span
                    className={`rounded-full px-2 py-0.5 text-[10px] font-medium ${
                      selectedPoint.extremeTag === '最高'
                        ? 'bg-[#FDEBEC] text-[#9F2F2D]'
                        : 'bg-[#E1F3FE] text-[#1F6C9F]'
                    }`}
                  >
                    全港{selectedPoint.extremeTag}
                  </span>
                )}
              </div>
              <div className="mt-2 flex items-baseline gap-1.5">
                <span className="font-mono text-3xl font-semibold tracking-tight text-[#1D2022] tabular-nums">
                  {formatValue(selectedPoint.obs.value, meta.decimals)}
                </span>
                <span className="text-sm text-[#6E6D69]">{meta.unitLabel}</span>
                {selectedPoint.obs.attrs?.wind_direction && (
                  <span className="ml-2 rounded bg-[#EFECE6] px-2 py-0.5 text-xs font-medium text-[#4B4A46]">
                    {selectedPoint.obs.attrs.wind_direction}
                  </span>
                )}
              </div>
              <p className="mt-2 font-mono text-[11px] text-[#8C8B85]">
                观测时间：{formatHktFull(selectedPoint.obs.ts)}
              </p>
            </div>

            <dl className="grid grid-cols-2 gap-3 text-xs">
              <div className="rounded-md border border-[#F0EFEA] px-3 py-2.5">
                <dt className="text-[11px] text-[#787774]">WGS84 坐标</dt>
                <dd className="mt-1 font-mono font-medium text-[#1D2022]">
                  {selectedPoint.geo.lat.toFixed(4)}°N, {selectedPoint.geo.lon.toFixed(4)}°E
                </dd>
              </div>
              <div className="rounded-md border border-[#F0EFEA] px-3 py-2.5">
                <dt className="text-[11px] text-[#787774]">海拔高度</dt>
                <dd className="mt-1 font-mono font-medium text-[#1D2022]">
                  {selectedPoint.geo.elevationM} m
                </dd>
              </div>
              <div className="col-span-2 rounded-md border border-[#F0EFEA] px-3 py-2.5">
                <dt className="text-[11px] text-[#787774]">原始文件溯源 (source_file_id)</dt>
                <dd className="mt-1 truncate font-mono text-[11px] text-[#4B4A46]" title={selectedPoint.obs.sourceFileId}>
                  {selectedPoint.obs.sourceFileId}
                </dd>
              </div>
            </dl>

            <div className="space-y-2 pt-1">
              <button
                type="button"
                onClick={() => onOpenStationPulse(selectedPoint.entityId)}
                className="w-full rounded-md bg-[#1D2022] px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-[#333638]"
              >
                查看单站全维脉搏
              </button>
              <button
                type="button"
                onClick={() => onAddToOverview(selectedPoint.entityId)}
                className="w-full rounded-md border border-[#E2E0DA] bg-white px-4 py-2 text-xs font-medium text-[#1D2022] transition-colors hover:bg-[#F5F4F0]"
              >
                加入全港折线对比
              </button>
            </div>
          </div>
        ) : (
          <div className="space-y-4">
            <div className="border-b border-[#EFECE6] pb-3.5">
              <h3 className="text-sm font-semibold text-[#1D2022]">空间分布摘要</h3>
              <p className="mt-0.5 text-xs text-[#787774]">
                点击地图上任意监测站查看坐标、海拔与溯源详情
              </p>
            </div>

            <div className="space-y-2.5">
              <div className="rounded-lg border border-[#EFECE6] bg-[#FBFBFA] px-4 py-3">
                <div className="text-[11px] text-[#6E6D69]">全港均值 · {meta.labelZh}</div>
                <div className="mt-1 flex items-baseline gap-1.5">
                  <span className="font-mono text-2xl font-semibold text-[#1D2022] tabular-nums">
                    {avgValue !== null ? formatValue(avgValue, meta.decimals) : '—'}
                  </span>
                  <span className="text-xs text-[#6E6D69]">{meta.unitLabel}</span>
                </div>
              </div>

              {maxPoint && (
                <button
                  type="button"
                  onClick={() => setSelectedEntityId(maxPoint.entityId)}
                  className="flex w-full items-center justify-between rounded-lg border border-[#EFECE6] bg-white px-4 py-3 text-left transition-colors hover:border-[#D4D2CC]"
                >
                  <div>
                    <div className="flex items-center gap-1.5">
                      <span className="rounded-full bg-[#FDEBEC] px-2 py-0.5 text-[10px] font-medium text-[#9F2F2D]">
                        最高
                      </span>
                      <span className="text-xs font-medium text-[#1D2022]">{maxPoint.name}</span>
                    </div>
                    <p className="mt-1 font-mono text-[10px] text-[#8C8B85]">
                      {maxPoint.geo.code} · {maxPoint.geo.elevationM} m
                    </p>
                  </div>
                  <div className="font-mono text-base font-semibold text-[#1D2022] tabular-nums">
                    {formatValue(maxPoint.obs.value, meta.decimals)}
                    <span className="ml-1 text-xs font-normal text-[#787774]">{meta.unitLabel}</span>
                  </div>
                </button>
              )}

              {minPoint && minPoint !== maxPoint && (
                <button
                  type="button"
                  onClick={() => setSelectedEntityId(minPoint.entityId)}
                  className="flex w-full items-center justify-between rounded-lg border border-[#EFECE6] bg-white px-4 py-3 text-left transition-colors hover:border-[#D4D2CC]"
                >
                  <div>
                    <div className="flex items-center gap-1.5">
                      <span className="rounded-full bg-[#E1F3FE] px-2 py-0.5 text-[10px] font-medium text-[#1F6C9F]">
                        最低
                      </span>
                      <span className="text-xs font-medium text-[#1D2022]">{minPoint.name}</span>
                    </div>
                    <p className="mt-1 font-mono text-[10px] text-[#8C8B85]">
                      {minPoint.geo.code} · {minPoint.geo.elevationM} m
                    </p>
                  </div>
                  <div className="font-mono text-base font-semibold text-[#1D2022] tabular-nums">
                    {formatValue(minPoint.obs.value, meta.decimals)}
                    <span className="ml-1 text-xs font-normal text-[#787774]">{meta.unitLabel}</span>
                  </div>
                </button>
              )}
            </div>

            <div className="rounded-md border border-[#F0EFEA] bg-[#FBFBFA] px-3.5 py-2.5 text-xs text-[#6E6D69]">
              <div className="flex items-center justify-between">
                <span>坐标覆盖率</span>
                <span className="font-mono font-medium text-[#1D2022]">
                  {points.length} / {items.length} 站
                </span>
              </div>
              <div className="mt-1 flex items-center justify-between">
                <span>最新快照</span>
                <span className="font-mono text-[11px] text-[#4B4A46]">
                  {formatHktFull(latestTs)}
                </span>
              </div>
            </div>
          </div>
        )}

        <p className="mt-4 border-t border-[#F4F3EF] pt-3 text-[11px] text-[#8C8B85]">
          WGS84 官方站址参考香港天文台（HKO）公开站点表
        </p>
      </aside>
    </div>
  );
}
