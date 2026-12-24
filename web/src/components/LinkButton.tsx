import type { MouseEvent } from 'react';
import { useHref, useNavigate } from 'react-router';
import { Button, type ButtonProps } from 'antd';

/** 长得像按钮的站内链接：渲染成 <a href>（可以新标签页打开），点击时走前端路由，不整页刷新。 */
export function LinkButton({ to, onClick, ...props }: Omit<ButtonProps, 'href'> & { to: string }) {
  const navigate = useNavigate();
  const href = useHref(to);
  return (
    <Button
      {...props}
      href={href}
      onClick={(e: MouseEvent<HTMLElement>) => {
        onClick?.(e);
        if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) {
          return;
        }
        e.preventDefault();
        void navigate(to);
      }}
    />
  );
}
