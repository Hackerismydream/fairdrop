import { Link, Outlet, useLocation, useNavigate } from 'react-router';
import { Button, Tag } from 'antd';
import { ArrowLeftOutlined, LogoutOutlined } from '@ant-design/icons';
import { BrandMark } from '../components/BrandMark';
import { useSession } from '../auth/useSession';
import { ADMIN_NAV, activeAdminNav } from '../lib/adminNav';

/** 管理端外框。权限由后端判，这里的入口只对管理员显示。 */
export function AdminLayout() {
  const session = useSession();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  return (
    <div className="fd-shell fd-admin">
      <a className="fd-skip" href="#main">
        跳到正文
      </a>
      <header className="fd-header">
        <div className="fd-header-inner fd-header-wide">
          <Link to="/admin" className="fd-brand-link" aria-label="管理后台首页">
            <BrandMark admin />
          </Link>
          <nav className="fd-nav fd-nav-admin" aria-label="管理导航">
            {ADMIN_NAV.map((item) => {
              const active = activeAdminNav(pathname) === item.to;
              return (
                <Link
                  key={item.to}
                  to={item.to}
                  className={`fd-nav-link${active ? ' active' : ''}`}
                  aria-current={active ? 'page' : undefined}
                >
                  {item.label}
                </Link>
              );
            })}
          </nav>
          <div className="fd-header-actions">
            <Tag className="fd-hide-xs" color="purple" variant="filled">
              管理员 {session.me?.phone}
            </Tag>
            <Button type="text" icon={<ArrowLeftOutlined />} onClick={() => void navigate('/')} aria-label="回到用户端">
              <span className="fd-hide-xs">用户端</span>
            </Button>
            <Button
              type="text"
              icon={<LogoutOutlined />}
              aria-label="退出登录"
              onClick={() => {
                void session.logout().then(() => navigate('/login'));
              }}
            />
          </div>
        </div>
      </header>
      <main id="main" className="fd-main fd-main-wide" tabIndex={-1}>
        <Outlet />
      </main>
    </div>
  );
}
