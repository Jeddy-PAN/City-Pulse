import type { WindowRange } from '../api/types';

export type ViewMode = 'overview' | 'map' | 'station' | 'insights';

export interface UrlState {
  view: ViewMode;
  metric: string | null;
  window: WindowRange;
  stations: string[];
  station: string | null;
}

const VALID_VIEWS = new Set<ViewMode>(['overview', 'map', 'station', 'insights']);
const VALID_WINDOWS = new Set<WindowRange>(['24h', '3d', '7d']);

export function parseUrlState(search: string): UrlState {
  try {
    const params = new URLSearchParams(search);
    const rawView = params.get('view');
    const view: ViewMode =
      rawView && VALID_VIEWS.has(rawView as ViewMode) ? (rawView as ViewMode) : 'overview';

    const rawWindow = params.get('window');
    const windowRange: WindowRange =
      rawWindow && VALID_WINDOWS.has(rawWindow as WindowRange)
        ? (rawWindow as WindowRange)
        : '24h';

    const rawMetric = params.get('metric')?.trim() ?? '';
    const metric = rawMetric.length > 0 ? rawMetric : null;

    const rawStations = params.get('stations') ?? '';
    const stations = rawStations
      .split(',')
      .map((s) => s.trim())
      .filter((s) => s.length > 0);

    const rawStation = params.get('station')?.trim() ?? '';
    const station = rawStation.length > 0 ? rawStation : null;

    return { view, metric, window: windowRange, stations, station };
  } catch {
    return { view: 'overview', metric: null, window: '24h', stations: [], station: null };
  }
}

export function syncUrlState(state: UrlState): void {
  const params = new URLSearchParams();
  params.set('view', state.view);
  params.set('window', state.window);

  if (state.view === 'overview') {
    if (state.metric) {
      params.set('metric', state.metric);
    }
    if (state.stations.length > 0) {
      params.set('stations', state.stations.join(','));
    }
  } else if (state.view === 'map') {
    if (state.metric) {
      params.set('metric', state.metric);
    }
  } else if (state.view === 'station') {
    if (state.station) {
      params.set('station', state.station);
    }
  }

  const nextSearch = `?${params.toString()}`;
  if (window.location.search !== nextSearch) {
    const nextUrl = `${window.location.pathname}${nextSearch}${window.location.hash}`;
    window.history.replaceState(null, '', nextUrl);
  }
}
