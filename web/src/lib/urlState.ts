import type { BorderRange, WindowRange } from '../api/types';

export type DomainMode = 'weather' | 'border';
export type ViewMode = 'overview' | 'map' | 'station' | 'insights';

export interface UrlState {
  domain: DomainMode;
  view: ViewMode;
  metric: string | null;
  window: WindowRange;
  stations: string[];
  station: string | null;
  brange: BorderRange;
  cp: string | null;
}

const VALID_DOMAINS = new Set<DomainMode>(['weather', 'border']);
const VALID_VIEWS = new Set<ViewMode>(['overview', 'map', 'station', 'insights']);
const VALID_WINDOWS = new Set<WindowRange>(['24h', '3d', '7d']);
const VALID_BORDER_RANGES = new Set<BorderRange>(['30d', '90d', '1y', 'all']);

export function parseUrlState(search: string): UrlState {
  try {
    const params = new URLSearchParams(search);
    const rawDomain = params.get('domain');
    const domain: DomainMode =
      rawDomain && VALID_DOMAINS.has(rawDomain as DomainMode)
        ? (rawDomain as DomainMode)
        : 'weather';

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

    const rawBrange = params.get('brange');
    const brange: BorderRange =
      rawBrange && VALID_BORDER_RANGES.has(rawBrange as BorderRange)
        ? (rawBrange as BorderRange)
        : '90d';

    const rawCp = params.get('cp')?.trim() ?? '';
    const cp = rawCp.length > 0 ? rawCp : null;

    return {
      domain,
      view,
      metric,
      window: windowRange,
      stations,
      station,
      brange,
      cp,
    };
  } catch {
    return {
      domain: 'weather',
      view: 'overview',
      metric: null,
      window: '24h',
      stations: [],
      station: null,
      brange: '90d',
      cp: null,
    };
  }
}

export function syncUrlState(state: UrlState): void {
  const params = new URLSearchParams();

  if (state.domain === 'border') {
    params.set('domain', 'border');
    params.set('brange', state.brange);
    if (state.cp) {
      params.set('cp', state.cp);
    }
  } else {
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
  }

  const nextSearch = `?${params.toString()}`;
  if (window.location.search !== nextSearch) {
    const nextUrl = `${window.location.pathname}${nextSearch}${window.location.hash}`;
    window.history.replaceState(null, '', nextUrl);
  }
}
