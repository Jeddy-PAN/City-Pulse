import { useMemo, useState } from 'react';
import type { ObservationItem } from '../api/types';
import {
  formatHktTime,
  formatValue,
  SERIES_PALETTE,
  stationName,
  type MetricMeta,
} from '../lib/format';

interface StationRankingProps {
  items: ObservationItem[];
  meta: MetricMeta;
  selectedEntities: string[];
  loading: boolean;
  onToggleStation: (entityId: string) => void;
}

export function StationRanking({
  items,
  meta,
  selectedEntities,
  loading,
  onToggleStation,
}: StationRankingProps) {
  const [search, setSearch] = useState('');
  const [descending, setDescending] = useState(true);

  const selectedIndex = useMemo(() => {
    const map = new Map<string, number>();
    selectedEntities.forEach((id, idx) => map.set(id, idx));
    return map;
  }, [selectedEntities]);

  const sortedAndFiltered = useMemo(() => {
    const sorted = [...items].sort((a, b) => {
      const diff = descending ? b.value - a.value : a.value - b.value;
      return diff !== 0 ? diff : stationName(a.entityId).localeCompare(stationName(b.entityId));
    });
    const q = search.trim().toLowerCase();
    if (!q) return sorted.map((item, idx) => ({ item, rank: idx + 1 }));
    return sorted
      .map((item, idx) => ({ item, rank: idx + 1 }))
      .filter(({ item }) => stationName(item.entityId).toLowerCase().includes(q));
  }, [items, descending, search]);

  return (
    <aside className="flex h-[460px] flex-col rounded-[10px] border border-[#E8E7E3] bg-white lg:h-[504px]">
      {/* Header */}
      <div className="flex items-center justify-between gap-2 border-b border-[#EFECE6] px-4 py-3.5">
        <div>
          <h2 className="text-sm font-semibold text-[#1D2022]">全港站点实时排行</h2>
          <p className="mt-0.5 text-[11px] text-[#787774]">
            点击站点可加入或移出左侧对比图
          </p>
        </div>
        <button
          type="button"
          onClick={() => setDescending((d) => !d)}
          className="inline-flex items-center gap-1 rounded-md border border-[#E2E0DA] bg-[#FBFBFA] px-2.5 py-1 text-xs font-medium text-[#4B4A46] transition-colors hover:bg-[#F3F2EE]"
          title="切换排序方向"
        >
          <span>{descending ? '由高到低' : '由低到高'}</span>
          <svg
            viewBox="0 0 12 12"
            className={`h-3 w-3 transition-transform ${descending ? '' : 'rotate-180'}`}
            fill="none"
            stroke="currentColor"
            strokeWidth="1.5"
          >
            <path d="M2.5 4.5L6 8l3.5-3.5" />
          </svg>
        </button>
      </div>

      {/* Search */}
      <div className="border-b border-[#F4F3EF] px-4 py-2.5">
        <div className="relative">
          <svg
            viewBox="0 0 16 16"
            className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[#9B9A95]"
            fill="none"
            stroke="currentColor"
            strokeWidth="1.5"
          >
            <circle cx="7" cy="7" r="4.5" />
            <path d="M10.5 10.5L13.5 13.5" />
          </svg>
          <input
            type="text"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="搜索监测站（如 Observatory、Sha Tin）"
            className="w-full rounded-md border border-[#E5E3DD] bg-[#FBFBFA] py-1.5 pl-8 pr-7 text-xs text-[#1D2022] placeholder:text-[#9B9A95] focus:border-[#B8B6AF] focus:bg-white focus:outline-none"
          />
          {search && (
            <button
              type="button"
              onClick={() => setSearch('')}
              aria-label="清除搜索"
              className="absolute right-2 top-1/2 -translate-y-1/2 text-[#8C8B85] hover:text-[#1D2022]"
            >
              <svg viewBox="0 0 12 12" className="h-3 w-3" fill="none" stroke="currentColor" strokeWidth="1.6">
                <path d="M3 3l6 6M9 3l-6 6" />
              </svg>
            </button>
          )}
        </div>
      </div>

      {/* List */}
      <div className="flex-1 overflow-y-auto divide-y divide-[#F4F3EF]">
        {loading && items.length === 0 ? (
          <div className="space-y-2 p-4">
            {[0, 1, 2, 3, 4, 5, 6].map((idx) => (
              <div key={idx} className="h-8 animate-pulse rounded bg-[#F5F4F0]" />
            ))}
          </div>
        ) : sortedAndFiltered.length === 0 ? (
          <div className="flex h-full items-center justify-center px-4 text-xs text-[#8C8B85]">
            {items.length === 0 ? '暂无监测站快照' : '没有匹配的监测站'}
          </div>
        ) : (
          sortedAndFiltered.map(({ item, rank }) => {
            const selIdx = selectedIndex.get(item.entityId);
            const isSelected = selIdx !== undefined;
            const color = isSelected ? SERIES_PALETTE[selIdx % SERIES_PALETTE.length] : undefined;
            const windDir = item.attrs?.wind_direction;

            return (
              <button
                key={item.entityId}
                type="button"
                onClick={() => onToggleStation(item.entityId)}
                className={`flex w-full items-center justify-between gap-2 px-4 py-2.5 text-left transition-colors ${
                  isSelected
                    ? 'bg-[#F5F8FA] hover:bg-[#EDF3F7]'
                    : 'hover:bg-[#FBFBFA]'
                }`}
              >
                <div className="flex min-w-0 items-center gap-2.5">
                  <span className="w-5 shrink-0 font-mono text-[11px] text-[#9B9A95] tabular-nums">
                    {String(rank).padStart(2, '0')}
                  </span>
                  <span
                    className="h-2 w-2 shrink-0 rounded-full border"
                    style={
                      color
                        ? { backgroundColor: color, borderColor: color }
                        : { backgroundColor: 'transparent', borderColor: '#D4D2CC' }
                    }
                  />
                  <div className="min-w-0">
                    <div
                      className={`truncate text-xs ${
                        isSelected ? 'font-semibold text-[#1D2022]' : 'font-medium text-[#2F3437]'
                      }`}
                    >
                      {stationName(item.entityId)}
                    </div>
                    <div className="mt-0.5 flex items-center gap-1.5 font-mono text-[10px] text-[#8C8B85]">
                      <span>{formatHktTime(item.ts)}</span>
                      {windDir && (
                        <span className="rounded bg-[#F3F2EE] px-1.5 py-px font-sans text-[10px] text-[#575652]">
                          {windDir}
                        </span>
                      )}
                    </div>
                  </div>
                </div>

                <div className="shrink-0 text-right font-mono text-xs font-semibold text-[#1D2022] tabular-nums">
                  {formatValue(item.value, meta.decimals)}
                  <span className="ml-1 text-[11px] font-normal text-[#787774]">
                    {meta.unitLabel}
                  </span>
                </div>
              </button>
            );
          })
        )}
      </div>

      {/* Footer count */}
      <div className="flex items-center justify-between border-t border-[#EFECE6] px-4 py-2 text-[11px] text-[#787774]">
        <span>显示 {sortedAndFiltered.length} / {items.length} 站</span>
        <span>HKT (UTC+8)</span>
      </div>
    </aside>
  );
}
