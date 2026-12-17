/**
 * Official Hong Kong Observatory (HKO) weather station coordinates (WGS84).
 *
 * Primary source:
 *   Hong Kong Observatory — Information of Weather Station
 *   https://www.hko.gov.hk/en/cis/stn.htm
 *   (Manned Weather Stations, Automatic Weather Stations, Automatic Wind Stations)
 *   plus Sai Wan Ho (SWH) visibility station from HKO meteorological network documentation.
 *
 * All DMS values converted to decimal degrees (4 decimal places, ~11 m precision).
 */

export interface StationGeoInfo {
  /** Official English station name */
  name: string;
  /** HKO station code */
  code: string;
  /** WGS84 latitude (North) */
  lat: number;
  /** WGS84 longitude (East) */
  lon: number;
  /** Ground / anemometer elevation above mean sea-level (metres) */
  elevationM: number;
  /** Known CSV / display name aliases used across HKO feeds */
  aliases: readonly string[];
}

export const HK_WEATHER_STATIONS: readonly StationGeoInfo[] = [
  { name: 'Hong Kong Observatory', code: 'HKO', lat: 22.3019, lon: 114.1742, elevationM: 32, aliases: ['HK Observatory', 'Observatory'] },
  { name: 'Chek Lap Kok', code: 'HKA', lat: 22.3094, lon: 113.9219, elevationM: 6, aliases: ['Hong Kong International Airport'] },
  { name: 'Beas River', code: 'BR1', lat: 22.4933, lon: 114.105, elevationM: 11, aliases: [] },
  { name: 'Bluff Head', code: 'BHD', lat: 22.1975, lon: 114.2119, elevationM: 94, aliases: ['Stanley (Bluff Head)'] },
  { name: 'Central Pier', code: 'CP1', lat: 22.2889, lon: 114.1558, elevationM: 19, aliases: ['Central'] },
  { name: 'Cheung Chau', code: 'CCH', lat: 22.2011, lon: 114.0267, elevationM: 72, aliases: [] },
  { name: 'Cheung Chau Beach', code: 'CCB', lat: 22.2108, lon: 114.0292, elevationM: 27, aliases: [] },
  { name: 'Ching Pak House', code: 'CPH', lat: 22.3481, lon: 114.1092, elevationM: 122, aliases: ['Ching Pak House(Tsing Yi)'] },
  { name: 'Clear Water Bay', code: 'CWB', lat: 22.2633, lon: 114.2997, elevationM: 66, aliases: [] },
  { name: 'Green Island', code: 'GI', lat: 22.285, lon: 114.1128, elevationM: 88, aliases: [] },
  { name: 'Happy Valley', code: 'HPV', lat: 22.2706, lon: 114.1836, elevationM: 5, aliases: [] },
  { name: 'Hong Kong Park', code: 'HKP', lat: 22.2783, lon: 114.1622, elevationM: 26, aliases: ['HK Park'] },
  { name: 'Hong Kong Sea School', code: 'HKSS', lat: 22.2181, lon: 114.2148, elevationM: 28, aliases: ['HK Sea School'] },
  { name: 'Kai Tak', code: 'SE', lat: 22.3097, lon: 114.2133, elevationM: 3, aliases: [] },
  { name: 'Kai Tak Runway Park', code: 'SE1', lat: 22.305, lon: 114.2169, elevationM: 4, aliases: ['Kai Tak Runway Park*'] },
  { name: 'Kadoorie Farm and Botanic Garden', code: 'KFB', lat: 22.4328, lon: 114.1208, elevationM: 307, aliases: ['Kadoorie Farm'] },
  { name: 'Kat O', code: 'KAT', lat: 22.5364, lon: 114.3019, elevationM: 10, aliases: [] },
  { name: 'Kau Sai Chau', code: 'KSC', lat: 22.3703, lon: 114.3125, elevationM: 39, aliases: [] },
  { name: "King's Park", code: 'KP', lat: 22.3119, lon: 114.1728, elevationM: 65, aliases: ['Kings Park'] },
  { name: 'Kowloon City', code: 'KLT', lat: 22.335, lon: 114.1847, elevationM: 92, aliases: [] },
  { name: 'Kwun Tong', code: 'KTG', lat: 22.3186, lon: 114.2247, elevationM: 90, aliases: [] },
  { name: 'Lamma Island', code: 'LAM', lat: 22.2261, lon: 114.1086, elevationM: 7, aliases: [] },
  { name: 'Lau Fau Shan', code: 'LFS', lat: 22.4689, lon: 113.9836, elevationM: 31, aliases: [] },
  { name: 'Nei Lak Shan', code: 'NLS', lat: 22.2633, lon: 113.9111, elevationM: 747, aliases: [] },
  { name: 'Ngong Ping', code: 'NGP', lat: 22.2586, lon: 113.9128, elevationM: 593, aliases: [] },
  { name: 'North Point', code: 'NP', lat: 22.2944, lon: 114.1997, elevationM: 26, aliases: [] },
  { name: 'Pak Tam Chung', code: 'TYW', lat: 22.4028, lon: 114.3231, elevationM: 5, aliases: ['Pak Tam Chung (Tsak Yue Wu)', 'Tsak Yue Wu'] },
  { name: 'Peng Chau', code: 'PEN', lat: 22.2911, lon: 114.0433, elevationM: 34, aliases: [] },
  { name: 'Ping Chau', code: 'EPC', lat: 22.5467, lon: 114.4283, elevationM: 29, aliases: ['Tung Ping Chau'] },
  { name: 'Sai Kung', code: 'SKG', lat: 22.3756, lon: 114.2744, elevationM: 4, aliases: [] },
  { name: 'Sai Wan Ho', code: 'SWH', lat: 22.2845, lon: 114.2169, elevationM: 28, aliases: [] },
  { name: 'Sha Chau', code: 'SC', lat: 22.3458, lon: 113.8911, elevationM: 31, aliases: [] },
  { name: 'Sha Lo Wan', code: 'SLW', lat: 22.2911, lon: 113.9069, elevationM: 61, aliases: [] },
  { name: 'Sha Tin', code: 'SHA', lat: 22.4025, lon: 114.21, elevationM: 6, aliases: [] },
  { name: 'Sham Shui Po', code: 'SSP', lat: 22.3358, lon: 114.1369, elevationM: 11, aliases: [] },
  { name: 'Shau Kei Wan', code: 'SKW', lat: 22.2817, lon: 114.2361, elevationM: 53, aliases: [] },
  { name: 'Shek Kong', code: 'SEK', lat: 22.4361, lon: 114.0847, elevationM: 16, aliases: [] },
  { name: 'Shell Oil Depot', code: 'SHL', lat: 22.3467, lon: 114.0864, elevationM: 43, aliases: ['Tsing Yi Shell Oil Depot'] },
  { name: 'Sheung Shui', code: 'SSH', lat: 22.5019, lon: 114.1111, elevationM: 10, aliases: [] },
  { name: 'Stanley', code: 'STY', lat: 22.2142, lon: 114.2186, elevationM: 31, aliases: [] },
  { name: 'Star Ferry', code: 'SF', lat: 22.2931, lon: 114.1686, elevationM: 18, aliases: ['Star Ferry(Kowloon)', 'Star Ferry (Kowloon)'] },
  { name: 'Ta Kwu Ling', code: 'TKL', lat: 22.5286, lon: 114.1567, elevationM: 15, aliases: [] },
  { name: 'Tai Lung', code: 'TLS', lat: 22.4847, lon: 114.1175, elevationM: 21, aliases: [] },
  { name: 'Tai Mei Tuk', code: 'PLC', lat: 22.4753, lon: 114.2375, elevationM: 51, aliases: [] },
  { name: 'Tai Mo Shan', code: 'TMS', lat: 22.4106, lon: 114.1244, elevationM: 955, aliases: [] },
  { name: 'Tai Mo To', code: 'TMT', lat: 22.3297, lon: 113.9667, elevationM: 15, aliases: [] },
  { name: 'Tai O', code: 'TO', lat: 22.2561, lon: 113.8547, elevationM: 105, aliases: [] },
  { name: 'Tai Po', code: 'YCT', lat: 22.4483, lon: 114.1772, elevationM: 6, aliases: ['Tai Po(Yuen Chau Tsai Park)', 'Tai Po (Yuen Chau Tsai Park)', 'Yuen Chau Tsai Park'] },
  { name: 'Tai Po Kau', code: 'TPK', lat: 22.4425, lon: 114.1839, elevationM: 12, aliases: [] },
  { name: 'Tap Mun', code: 'TAP', lat: 22.4714, lon: 114.3606, elevationM: 15, aliases: ['Tap Mun***'] },
  { name: 'Tap Mun East', code: 'TME', lat: 22.4683, lon: 114.3631, elevationM: 48, aliases: ['Tap Mun East***'] },
  { name: "Tate's Cairn", code: 'TC', lat: 22.3578, lon: 114.2178, elevationM: 572, aliases: ['Tates Cairn'] },
  { name: 'The Peak', code: 'VP1', lat: 22.2642, lon: 114.155, elevationM: 406, aliases: [] },
  { name: 'Tseung Kwan O', code: 'JKB', lat: 22.3158, lon: 114.2556, elevationM: 38, aliases: [] },
  { name: 'Tsing Yi', code: 'TY1', lat: 22.3442, lon: 114.11, elevationM: 8, aliases: ['New Tsing Yi Station'] },
  { name: 'Tsuen Wan Ho Koon', code: 'TWN', lat: 22.3836, lon: 114.1078, elevationM: 142, aliases: ['Tsuen Wan'] },
  { name: 'Tsuen Wan Shing Mun Valley', code: 'TW', lat: 22.3756, lon: 114.1267, elevationM: 35, aliases: ['Shing Mun Valley'] },
  { name: 'Tuen Mun', code: 'TU1', lat: 22.3858, lon: 113.9642, elevationM: 28, aliases: ['Tuen Mun Children and Juvenile Home'] },
  { name: 'Tuen Mun Government Offices', code: 'TUN', lat: 22.3906, lon: 113.9767, elevationM: 69, aliases: [] },
  { name: 'Waglan Island', code: 'WGL', lat: 22.1822, lon: 114.3033, elevationM: 56, aliases: [] },
  { name: 'Wetland Park', code: 'WLP', lat: 22.4667, lon: 114.0089, elevationM: 4, aliases: [] },
  { name: 'Wong Chuk Hang', code: 'HKS', lat: 22.2478, lon: 114.1736, elevationM: 5, aliases: [] },
  { name: 'Wong Tai Sin', code: 'WTS', lat: 22.3394, lon: 114.2053, elevationM: 21, aliases: [] },
  { name: 'Yi Tung Shan', code: 'YTS', lat: 22.2592, lon: 113.9642, elevationM: 752, aliases: [] },
  { name: 'Yuen Long Park', code: 'YLP', lat: 22.4408, lon: 114.0183, elevationM: 8, aliases: [] },
];

function normalizeKey(raw: string): string {
  const idx = raw.indexOf(':');
  const bare = idx >= 0 ? raw.slice(idx + 1) : raw;
  return bare
    .replace(/\*+/g, '')
    .replace(/\s+/g, ' ')
    .trim()
    .toLowerCase();
}

const STATION_INDEX: Map<string, StationGeoInfo> = (() => {
  const map = new Map<string, StationGeoInfo>();
  for (const stn of HK_WEATHER_STATIONS) {
    map.set(normalizeKey(stn.name), stn);
    map.set(normalizeKey(stn.code), stn);
    for (const alias of stn.aliases) {
      map.set(normalizeKey(alias), stn);
    }
  }
  return map;
})();

/**
 * Resolve a `weather_station:<name>` entityId or bare station name to WGS84 coordinates.
 */
export function lookupStationGeo(entityIdOrName: string): StationGeoInfo | undefined {
  return STATION_INDEX.get(normalizeKey(entityIdOrName));
}
