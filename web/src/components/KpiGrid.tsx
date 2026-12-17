import type { ObservationItem } from '../api/types';
import {
  formatHktTime,
  formatValue,
  stationName,
  type MetricMeta,
} from '../lib/format';

interface KpiGridProps {
  items: ObservationItem[];
  latestTs: string | null;
  meta: MetricMeta;
  grain: string;
  loading: boolean;
  onToggleStation: (entityId: string) => void;
}

export function KpiGrid({
  items,
  latestTs,
  meta,
  grain,
  loading,
  onToggleStation,
}: KpiGridProps) {
  if (loading && items.length === 0) {
    return (
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        {[0, 1, 2, 3].map((idx) => (
          <div
            key={idx}
            className="h-[108px] animate-pulse rounded-[10px] border border-[#E8E7E3] bg-white p-5"
          >
            <div className="h-3 w-20 rounded bg-[#F0EFEA]" />
            <div className="mt-4 h-7 w-24 rounded bg-[#F0EFEA]" />
            <div className="mt-3 h-3 w-28 rounded bg-[#F4F3EF]" />
          </div>
        ))}
      </section>
    );
  }

  let sum = 0;
  let maxItem: ObservationItem | null = null;
  let minItem: ObservationItem | null = null;
  for (const item of items) {
    sum += item.value;
    if (!maxItem || item.value > maxItem.value) maxItem = item;
    if (!minItem || item.value < minItem.value) minItem = item;
  }
  const avg = items.length > 0 ? sum / items.length : null;

  return (
    <section
      aria-label="Key weather indicators"
      className="grid grid-cols-2 gap-3 lg:grid-cols-4"
    >
      {/* 全港均值 */}
      <div className="rounded-[10px] border border-[#E8E7E3] bg-white px-5 py-4">
        <div className="flex items-center justify-between gap-2">
          <span className="text-xs font-medium tracking-wide text-[#6E6D69]">
            全港均值 · Mean
          </span>
          <span className="rounded-full bg-[#F3F2EE] px-2 py-0.5 font-mono text-[10px] font-medium text-[#575652]">
            {grain}
          </span>
        </div>
        <div className="mt-2.5 flex items-baseline gap-1.5">
          <span className="font-mono text-2xl font-semibold tracking-tight text-[#1D2022] tabular-nums sm:text-[26px]">
            {avg !== null ? formatValue(avg, meta.decimals) : '—'}
          </span>
          <span className="text-xs font-medium text-[#6E6D69]">{meta.unitLabel}</span>
        </div>
        <p className="mt-2 truncate text-xs text-[#787774]">
          {items.length > 0 ? `基于 ${items.length} 个有效站实时快照` : '暂无快照数据'}
        </p>
      </div>

      {/* 全港最高 */}
      <button
        type="button"
        disabled={!maxItem}
        onClick={() => maxItem && onToggleStation(maxItem.entityId)}
        className="group rounded-[10px] border border-[#E8E7E3] bg-white px-5 py-4 text-left transition-colors hover:border-[#D4D2CC] disabled:cursor-default disabled:hover:border-[#E8E7E3]"
        title={maxItem ? `点击对比 ${stationName(maxItem.entityId)}` : undefined}
      >
        <div className="flex items-center justify-between gap-2">
          <span className="text-xs font-medium tracking-wide text-[#6E6D69]">
            全港最高 · Peak
          </span>
          <span className="rounded-full bg-[#FDEBEC] px-2 py-0.5 text-[10px] font-medium text-[#9F2F2D]">
            HIGH
          </span>
        </div>
        <div className="mt-2.5 flex items-baseline gap-1.5">
          <span className="font-mono text-2xl font-semibold tracking-tight text-[#1D2022] tabular-nums sm:text-[26px]">
            {maxItem ? formatValue(maxItem.value, meta.decimals) : '—'}
          </span>
          <span className="text-xs font-medium text-[#6E6D69]">{meta.unitLabel}</span>
        </div>
        <p className="mt-2 truncate text-xs text-[#575652] group-hover:text-[#1D2022]">
          {maxItem ? stationName(maxItem.entityId) : '—'}
        </p>
      </button>

      {/* 全港最低 */}
      <button
        type="button"
        disabled={!minItem}
        onClick={() => minItem && onToggleStation(minItem.entityId)}
        className="group rounded-[10px] border border-[#E8E7E3] bg-white px-5 py-4 text-left transition-colors hover:border-[#D4D2CC] disabled:cursor-default disabled:hover:border-[#E8E7E3]"
        title={minItem ? `点击对比 ${stationName(minItem.entityId)}` : undefined}
      >
        <div className="flex items-center justify-between gap-2">
          <span className="text-xs font-medium tracking-wide text-[#6E6D69]">
            全港最低 · Low
          </span>
          <span className="rounded-full bg-[#E1F3FE] px-2 py-0.5 text-[10px] font-medium text-[#1F6C9F]">
            LOW
          </span>
        </div>
        <div className="mt-2.5 flex items-baseline gap-1.5">
          <span className="font-mono text-2xl font-semibold tracking-tight text-[#1D2022] tabular-nums sm:text-[26px]">
            {minItem ? formatValue(minItem.value, meta.decimals) : '—'}
          </span>
          <span className="text-xs font-medium text-[#6E6D69]">{meta.unitLabel}</span>
        </div>
        <p className="mt-2 truncate text-xs text-[#575652] group-hover:text-[#1D2022]">
          {minItem ? stationName(minItem.entityId) : '—'}
        </p>
      </button>

      {/* 活跃监测站 */}
      <div className="rounded-[10px] border border-[#E8E7E3] bg-white px-5 py-4">
        <div className="flex items-center justify-between gap-2">
          <span className="text-xs font-medium tracking-wide text-[#6E6D69]">
            活跃监测站 · Stations
          </span>
          <span className="rounded-full bg-[#EDF3EC] px-2 py-0.5 text-[10px] font-medium text-[#346538]">
            ACTIVE
          </span>
        </div>
        <div className="mt-2.5 flex items-baseline gap-1.5">
          <span className="font-mono text-2xl font-semibold tracking-tight text-[#1D2022] tabular-nums sm:text-[26px]">
            {items.length}
          </span>
          <span className="text-xs font-medium text-[#6E6D69]">站</span>
        </div>
        <p className="mt-2 truncate font-mono text-xs text-[#787774]">
          {latestTs ? `最新快照 ${formatHktTime(latestTs)} HKT` : '等待观测快照'}
        </p>
      </div>
    </section>
  );
}
