import { stationName } from '../lib/format';

export type ControlPointChannel = '陆路' | '高铁' | '航空' | '海路' | '港珠澳大桥' | '其他';

export interface ControlPointMeta {
  nameEn: string;
  nameZh: string;
  channel: ControlPointChannel;
}

const CONTROL_POINTS: Record<string, ControlPointMeta> = {
  Airport: {
    nameEn: 'Airport',
    nameZh: '香港国际机场',
    channel: '航空',
  },
  'Lo Wu': {
    nameEn: 'Lo Wu',
    nameZh: '罗湖',
    channel: '陆路',
  },
  'Lok Ma Chau Spur Line': {
    nameEn: 'Lok Ma Chau Spur Line',
    nameZh: '落马洲支线（福田）',
    channel: '陆路',
  },
  'Shenzhen Bay': {
    nameEn: 'Shenzhen Bay',
    nameZh: '深圳湾',
    channel: '陆路',
  },
  'Express Rail Link West Kowloon': {
    nameEn: 'Express Rail Link West Kowloon',
    nameZh: '高铁西九龙站',
    channel: '高铁',
  },
  'Hong Kong-Zhuhai-Macao Bridge': {
    nameEn: 'Hong Kong-Zhuhai-Macao Bridge',
    nameZh: '港珠澳大桥',
    channel: '港珠澳大桥',
  },
  Huanggang: {
    nameEn: 'Huanggang',
    nameZh: '皇岗（落马洲）',
    channel: '陆路',
  },
  'Heung Yuen Wai': {
    nameEn: 'Heung Yuen Wai',
    nameZh: '香园围（莲塘）',
    channel: '陆路',
  },
  'Man Kam To': {
    nameEn: 'Man Kam To',
    nameZh: '文锦渡',
    channel: '陆路',
  },
  'Sha Tau Kok': {
    nameEn: 'Sha Tau Kok',
    nameZh: '沙头角',
    channel: '陆路',
  },
  'Hung Hom': {
    nameEn: 'Hung Hom',
    nameZh: '红磡（城际）',
    channel: '陆路',
  },
  'Macao Ferry Terminal': {
    nameEn: 'Macao Ferry Terminal',
    nameZh: '港澳客轮码头（上环）',
    channel: '海路',
  },
  'China Ferry Terminal': {
    nameEn: 'China Ferry Terminal',
    nameZh: '中国客运码头（中港城）',
    channel: '海路',
  },
  'Kai Tak Cruise Terminal': {
    nameEn: 'Kai Tak Cruise Terminal',
    nameZh: '启德邮轮码头',
    channel: '海路',
  },
  'Harbour Control': {
    nameEn: 'Harbour Control',
    nameZh: '港口管制',
    channel: '海路',
  },
  'Tuen Mun Ferry Terminal': {
    nameEn: 'Tuen Mun Ferry Terminal',
    nameZh: '屯门客运码头',
    channel: '海路',
  },
};

export function lookupControlPoint(entityIdOrName: string): ControlPointMeta {
  const nameEn = stationName(entityIdOrName);
  const preset = CONTROL_POINTS[nameEn];
  if (preset) {
    return preset;
  }
  return {
    nameEn,
    nameZh: nameEn,
    channel: '其他',
  };
}
