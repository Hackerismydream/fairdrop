import { Fragment, type ReactNode } from 'react';
import { useLocation } from 'react-router';
import { usePaymentScope } from '../queries';

export function PaymentBoundary({ children }: { children: ReactNode }) {
  const scope = usePaymentScope();
  const location = useLocation();
  return <Fragment key={scope + ':' + location.pathname}>{children}</Fragment>;
}
