import { queryOptions } from '@tanstack/react-query';
import { ApiError } from '../../api/client';
import { pollingInterval, type Draw } from '../domain/draw';

export function documentQuery(id: number, admin: boolean, read: (id: number, admin: boolean, signal: AbortSignal) => Promise<Draw>) {
  return queryOptions({
    queryKey: admin ? ['admin', 'draw', id] : ['draw', id],
    queryFn: ({ signal }) => read(id, admin, signal),
    refetchInterval: ({ state }) => state.error instanceof ApiError && state.error.status === 404
      ? false : pollingInterval(state.data?.status),
  });
}
