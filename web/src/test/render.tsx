import type { ReactNode } from 'react';
import { render } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { QueryClientProvider } from '@tanstack/react-query';
import { createQueryClient } from '../queryClient';
import { AppTheme } from '../theme/AppTheme';

/** 带路由、TanStack Query、主题渲染一个页面。path 是路由模板，url 是当前地址。 */
export function renderPage(element: ReactNode, { path = '/', url = '/' }: { path?: string; url?: string } = {}) {
  const queryClient = createQueryClient();
  const utils = render(
    <QueryClientProvider client={queryClient}>
      <AppTheme>
        <MemoryRouter initialEntries={[url]}>
          <Routes>
            <Route path={path} element={element} />
            <Route path="*" element={<div data-testid="elsewhere" />} />
          </Routes>
        </MemoryRouter>
      </AppTheme>
    </QueryClientProvider>,
  );
  return { ...utils, queryClient };
}
