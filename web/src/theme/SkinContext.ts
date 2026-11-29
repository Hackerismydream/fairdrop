import { createContext, useContext } from 'react';
import type { Skin, SkinArt } from '../skins/types';
import type { ColorScheme } from './colorScheme';

export interface SkinState {
  skin: Skin;
  art: SkinArt;
  scheme: ColorScheme;
  /** 后端 GET /api/skin 回的 id；还没拿到时是 undefined */
  backendSkin: string | undefined;
  /** 后端的外壳在前端有对应文件 */
  matched: boolean;
}

export const SkinContext = createContext<SkinState | null>(null);

export function useSkin(): SkinState {
  const value = useContext(SkinContext);
  if (!value) {
    throw new Error('useSkin 要在 AppTheme 里面用');
  }
  return value;
}
