import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router';
import { Avatar, Button, Dropdown, type MenuProps, Tag } from 'antd';
import {
  AppstoreOutlined,
  DashboardOutlined,
  LogoutOutlined,
  SafetyCertificateOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { BrandMark } from '../components/BrandMark';
import { useSession } from '../auth/useSession';
import { loginPath } from '../lib/redirect';
import { useSkin } from '../theme/SkinContext';

/** 用户端外框：顶栏（品牌、导航、账号），手机上多一条底部导航。 */
export function UserLayout() {
  const session = useSession();
  const { skin, backendSkin, matched } = useSkin();
  const location = useLocation();
  const navigate = useNavigate();

  const accountItems: MenuProps['items'] = [
    { key: 'me', icon: <UserOutlined />, label: '我的登记' },
    {
      key: 'real-name',
      icon: <SafetyCertificateOutlined />,
      label: session.me?.realNameVerified ? '已实名' : '去实名',
      disabled: session.me?.realNameVerified,
    },
    ...(session.isAdmin ? [{ key: 'admin', icon: <DashboardOutlined />, label: '管理后台' }] : []),
    { type: 'divider' as const },
    { key: 'logout', icon: <LogoutOutlined />, label: '退出登录', danger: true },
  ];

  const onAccount: MenuProps['onClick'] = ({ key }) => {
    if (key === 'me') void navigate('/me');
    if (key === 'real-name') void navigate('/me/real-name');
    if (key === 'admin') void navigate('/admin');
    if (key === 'logout') {
      void session.logout().then(() => navigate('/'));
    }
  };

  return (
    <div className="fd-shell">
      <a className="fd-skip" href="#main">
        跳到正文
      </a>
      <header className="fd-header">
        <div className="fd-header-inner">
          <Link to="/" className="fd-brand-link" aria-label={`${skin.brand.name} 首页`}>
            <BrandMark />
          </Link>
          <nav className="fd-nav" aria-label="主导航">
            <NavLink to="/" end className="fd-nav-link">
              全部发售
            </NavLink>
            <NavLink to="/me" className="fd-nav-link">
              我的登记
            </NavLink>
          </nav>
          <div className="fd-header-actions">
            {session.loggedIn ? (
              <Dropdown menu={{ items: accountItems, onClick: onAccount }} trigger={['click']} placement="bottomRight">
                <Button type="text" className="fd-account" aria-label="账号菜单">
                  <Avatar size={28} icon={<UserOutlined />} className="fd-avatar" />
                  <span className="fd-account-phone">{session.me?.phone ?? '已登录'}</span>
                </Button>
              </Dropdown>
            ) : location.pathname === '/login' ? null : (
              <Button type="primary" onClick={() => void navigate(loginPath(location.pathname + location.search))}>
                登录
              </Button>
            )}
          </div>
        </div>
      </header>
      <main id="main" className="fd-main" tabIndex={-1}>
        <Outlet />
      </main>
      <footer className="fd-footer">
        <span>FairDrop 演示前端，只用于本地演示，数据都是示例。</span>
        <span>
          外壳 {skin.id}
          {!matched && backendSkin ? (
            <Tag color="warning" style={{ marginInlineStart: 8 }}>
              后端外壳 {backendSkin} 没有对应的前端文件，暂用 {skin.id}
            </Tag>
          ) : null}
        </span>
      </footer>
      <nav className="fd-tabbar" aria-label="底部导航">
        <NavLink to="/" end className="fd-tab">
          <AppstoreOutlined aria-hidden="true" />
          <span>发售</span>
        </NavLink>
        <NavLink to="/me" className="fd-tab">
          <UserOutlined aria-hidden="true" />
          <span>我的</span>
        </NavLink>
      </nav>
    </div>
  );
}
