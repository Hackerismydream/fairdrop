import { useEffect, useMemo, type ReactNode } from 'react';
import { App as AntApp, ConfigProvider, theme as antdTheme } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import dayjs from 'dayjs';
import 'dayjs/locale/zh-cn';
import { useQuery } from '@tanstack/react-query';
import { fetchSkin, queryKeys } from '../api/endpoints';
import { resolveSkin } from '../skins';
import { useColorScheme } from './colorScheme';
import { SkinContext, useSkin, type SkinState } from './SkinContext';

dayjs.locale('zh-cn');

/**
 * 外壳和深浅色：外壳 id 从后端 GET /api/skin 读，文案和配色从 src/skins/<id>.ts 取；
 * 深浅色跟随系统。还没拿到外壳时先用默认外壳，不阻塞页面。
 */
export function AppTheme({ children }: { children: ReactNode }) {
  const scheme = useColorScheme();
  const skinQuery = useQuery({
    queryKey: queryKeys.skin,
    queryFn: ({ signal }) => fetchSkin(signal),
    staleTime: Infinity,
  });
  const backendSkin = skinQuery.data?.skin;

  const state = useMemo<SkinState>(() => {
    const { skin, matched } = resolveSkin(backendSkin);
    return { skin, art: skin.art[scheme], scheme, backendSkin, matched: backendSkin === undefined || matched };
  }, [backendSkin, scheme]);

  const themeConfig = useMemo(
    () => ({
      algorithm: scheme === 'dark' ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm,
      token: state.skin.theme[scheme],
      components: {
        Layout: { headerBg: 'transparent', headerHeight: 60, headerPadding: '0 16px', footerBg: 'transparent' },
        // 深色的主色是浅玫红，主按钮上的字用深色才够对比度（白字只有 2.6:1）
        Button: { fontWeight: 600, primaryShadow: 'none', ...(scheme === 'dark' ? { primaryColor: '#2a1016' } : {}) },
        Card: { headerFontSize: 16 },
        // 灰色的标签（已截止、未登记）在白卡片上要看得出底色
        Tag: { defaultBg: scheme === 'dark' ? 'rgba(255, 255, 255, 0.08)' : 'rgba(42, 41, 37, 0.06)' },
      },
    }),
    [scheme, state.skin],
  );

  return (
    <SkinContext.Provider value={state}>
      <ConfigProvider locale={zhCN} theme={themeConfig}>
        <AntApp>
          <CssVars />
          {children}
        </AntApp>
      </ConfigProvider>
    </SkinContext.Provider>
  );
}

/** 把 Ant Design 的 token 写成 CSS 变量，自己写的样式（index.css）跟着主题变。 */
function CssVars() {
  const { token } = antdTheme.useToken();
  const { art, scheme } = useSkin();
  useEffect(() => {
    const root = document.documentElement;
    const vars: Record<string, string> = {
      '--fd-bg': token.colorBgLayout,
      '--fd-surface': token.colorBgContainer,
      '--fd-elevated': token.colorBgElevated,
      '--fd-text': token.colorText,
      '--fd-text-2': token.colorTextSecondary,
      '--fd-text-3': token.colorTextTertiary,
      '--fd-border': token.colorBorderSecondary,
      '--fd-primary': token.colorPrimary,
      '--fd-primary-bg': token.colorPrimaryBg,
      '--fd-on-primary': scheme === 'dark' ? '#2a1016' : '#ffffff',
      '--fd-success': token.colorSuccess,
      '--fd-warning': token.colorWarning,
      '--fd-error': token.colorError,
      '--fd-radius': `${token.borderRadius}px`,
      '--fd-radius-lg': `${token.borderRadiusLG}px`,
      '--fd-hero': art.heroGradient,
      '--fd-hero-text': art.heroText,
      '--fd-shadow':
        scheme === 'dark' ? '0 1px 2px rgba(0,0,0,.5), 0 8px 24px rgba(0,0,0,.35)' : '0 1px 2px rgba(42,41,37,.06), 0 6px 20px rgba(120,60,50,.07)',
      '--fd-shadow-hover':
        scheme === 'dark' ? '0 2px 4px rgba(0,0,0,.5), 0 14px 32px rgba(0,0,0,.45)' : '0 2px 4px rgba(42,41,37,.07), 0 14px 32px rgba(120,60,50,.12)',
    };
    Object.entries(vars).forEach(([k, v]) => root.style.setProperty(k, v));
    root.dataset.scheme = scheme;
    root.style.colorScheme = scheme;
  }, [token, art, scheme]);
  return null;
}
