import { lazy, Suspense, useEffect } from 'react';
import { BrowserRouter, Navigate, Route, Routes, useLocation, useNavigate } from 'react-router';
import { Spin } from 'antd';
import { type QueryClient, QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { loginPath } from './lib/redirect';
import { setUnauthorizedHandler } from './api/client';
import { PaymentBoundary } from './payment/interfaces/PaymentBoundary';
import { clearPrivateQueries } from './auth/useSession';
import { RequireAdmin, RequireLogin } from './auth/guards';
import { LinkButton } from './components/LinkButton';
import { EmptyState } from './components/PageStates';
import { UserLayout } from './layouts/UserLayout';
import { DropDetailPage } from './pages/user/DropDetailPage';
import { DropListPage } from './pages/user/DropListPage';
import { LoginPage } from './pages/user/LoginPage';
import { MinePage } from './pages/user/MinePage';
import { CsDetail, CsList } from './pages/user/CsPages';
import { CsAdmin, CsAgents } from './pages/admin/CsAdmin';
import { RealNamePage } from './pages/user/RealNamePage';
import { PublicDrawPage } from './draw/interfaces/PublicDraw';
import { PickupAdminPage, TerminalPage } from './pickup/PickupPages';
import { AppTheme } from './theme/AppTheme';

const OrdersPage = lazy(() => import('./payment/interfaces/OrderPages').then(m => ({ default: m.OrdersPage })));
const OrderPage = lazy(() => import('./payment/interfaces/OrderPages').then(m => ({ default: m.OrderPage })));
const CashierPage = lazy(() => import('./payment/interfaces/OrderPages').then(m => ({ default: m.CashierPage })));
const AdminOrdersPage = lazy(() => import('./payment/interfaces/AdminPaymentPages').then(m => ({ default: m.AdminOrdersPage })));
const AdminBackfillPage = lazy(() => import('./payment/interfaces/AdminPaymentPages').then(m => ({ default: m.AdminBackfillPage })));

// 管理端单独打包，用户端首屏不用下载
const AdminDrawPage = lazy(() => import('./draw/interfaces/AdminDrawPage').then(m => ({ default: m.AdminDrawPage })));
const AdminLayout = lazy(() => import('./layouts/AdminLayout').then((m) => ({ default: m.AdminLayout })));
const AdminDropsPage = lazy(() => import('./pages/admin/AdminDropsPage').then((m) => ({ default: m.AdminDropsPage })));
const DropEditPage = lazy(() => import('./pages/admin/DropEditPage').then((m) => ({ default: m.DropEditPage })));
const ReadinessPage = lazy(() => import('./pages/admin/ReadinessPage').then((m) => ({ default: m.ReadinessPage })));
const FcfsSalesPage = lazy(() => import('./pages/admin/FcfsSalesPage').then((m) => ({ default: m.FcfsSalesPage })));
const StoresPage = lazy(() => import('./pages/admin/StoresPage').then((m) => ({ default: m.StoresPage })));

/** 接口回 401：token 已经清掉，带着当前地址跳登录页，登录后回来。 */
function UnauthorizedBridge() {
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();
  useEffect(() => {
    setUnauthorizedHandler(() => {
      clearPrivateQueries(queryClient);
      if (location.pathname === '/login') return;
      const from = location.pathname + location.search;
      void navigate(loginPath(from, true), { replace: true });
    });
    return () => setUnauthorizedHandler(null);
  }, [navigate, location, queryClient]);
  return null;
}

function NotFound() {
  return (
    <div className="fd-page">
      <EmptyState
        title="页面不存在"
        description="地址可能输错了。"
        extra={
          <LinkButton to="/" type="primary">
            回到首页
          </LinkButton>
        }
      />
    </div>
  );
}

const fallback = (
  <div className="fd-center">
    <Spin size="large" />
  </div>
);

export function AppRoutes() {
  return (
    <>
      <UnauthorizedBridge />
      <Suspense fallback={fallback}>
        <Routes>
          <Route element={<UserLayout />}>
            <Route index element={<DropListPage />} />
            <Route path="drops/:dropId" element={<DropDetailPage />} />
            <Route path="me/orders" element={<RequireLogin><PaymentBoundary><OrdersPage /></PaymentBoundary></RequireLogin>} />
            <Route path="pickup" element={<RequireLogin><TerminalPage /></RequireLogin>} />
            <Route path="orders/:orderNo" element={<RequireLogin><PaymentBoundary><OrderPage /></PaymentBoundary></RequireLogin>} />
            {import.meta.env.DEV && <Route path="mock-cashier/:paymentNo" element={<RequireLogin><PaymentBoundary><CashierPage /></PaymentBoundary></RequireLogin>} />}
            <Route path="drops/:dropId/draw" element={<PublicDrawPage />} />
            <Route path="login" element={<LoginPage />} />
            <Route path="cs" element={<RequireLogin><CsList /></RequireLogin>} />
            <Route path="cs/:sessionNo" element={<RequireLogin><CsDetail /></RequireLogin>} />
            <Route
              path="me"
              element={
                <RequireLogin>
                  <MinePage />
                </RequireLogin>
              }
            />
            <Route
              path="me/real-name"
              element={
                <RequireLogin>
                  <RealNamePage />
                </RequireLogin>
              }
            />
            <Route path="*" element={<NotFound />} />
          </Route>
          <Route
            path="admin"
            element={
              <RequireAdmin>
                <AdminLayout />
              </RequireAdmin>
            }
          >
            <Route index element={<Navigate to="drops" replace />} />
            <Route path="drops" element={<AdminDropsPage />} />
            <Route path="drops/:dropId/orders" element={<PaymentBoundary><AdminOrdersPage /></PaymentBoundary>} />
            <Route path="drops/:dropId/backfill" element={<PaymentBoundary><AdminBackfillPage /></PaymentBoundary>} />
            <Route path="drops/new" element={<DropEditPage />} />
            <Route path="drops/:dropId/draw" element={<AdminDrawPage />} />
            <Route path="drops/:dropId/edit" element={<DropEditPage />} />
            <Route path="drops/:dropId/readiness" element={<ReadinessPage />} />
            <Route path="readiness" element={<ReadinessPage />} />
            <Route path="drops/:dropId/fcfs" element={<FcfsSalesPage/>} />
            <Route path="pickup" element={<PickupAdminPage />} />
            <Route path="stores" element={<StoresPage />} />
            <Route path="cs" element={<CsAdmin />} />
            <Route path="cs/agents" element={<CsAgents />} />
            <Route path="cs/:sessionNo" element={<CsDetail admin />} />
            <Route path="*" element={<NotFound />} />
          </Route>
        </Routes>
      </Suspense>
    </>
  );
}

export function App({ queryClient }: { queryClient: QueryClient }) {
  return (
    <QueryClientProvider client={queryClient}>
      <AppTheme>
        <BrowserRouter>
          <AppRoutes />
        </BrowserRouter>
      </AppTheme>
    </QueryClientProvider>
  );
}
