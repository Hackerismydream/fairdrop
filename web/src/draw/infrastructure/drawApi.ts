import { api, apiRequest } from '../../api/client';
import type { Announcement, Draw, DrawConfig, Exclusion, ExclusionForm, LogLine, MyDraw } from '../domain/draw';

type Document = Omit<Draw, 'config' | 'cancellation' | 'announcement'> & {
  configSnapshot: string;
  cancellation?: { record: string };
  announcement?: { title: string; body: string; anchor: string; overrideRecord?: string };
};

function decode(doc: Document): Draw {
  const { configSnapshot, cancellation, announcement, ...fields } = doc;
  return {
    ...fields,
    config: JSON.parse(configSnapshot) as DrawConfig,
    cancellation: cancellation && JSON.parse(cancellation.record) as Draw['cancellation'],
    announcement: announcement && {
      title: announcement.title,
      body: announcement.body,
      anchor: JSON.parse(announcement.anchor) as Announcement['anchor'],
      override: announcement.overrideRecord ? JSON.parse(announcement.overrideRecord) as Announcement['override'] : undefined,
    },
  };
}

const adminPath = (id: number) => `/api/admin/drops/${id}/draw`;

export const drawApi = {
  document: async (id: number, admin: boolean, signal: AbortSignal) => {
    return decode(await api.get<Document>(admin ? adminPath(id) : `/api/drops/${id}/draw`, signal));
  },
  mine: (id: number, signal: AbortSignal) => api.get<MyDraw>(`/api/drops/${id}/draw/me`, signal),
  log: async (id: number, signal: AbortSignal) => {
    const { data } = await apiRequest<string>(`/api/draws/log?dropId=${id}`, { signal, acceptText: 'application/x-ndjson' });
    return data.split('\n').filter(line => line.trim()).map(line => JSON.parse(line) as LogLine);
  },
  freeze: async (id: number) => {
    return decode(await api.post<Document>(adminPath(id)));
  },
  exclusions: (id: number, signal: AbortSignal) => api.get<Exclusion[]>(adminPath(id) + '/exclusions', signal),
  add: (id: number, form: ExclusionForm) => api.post<void>(adminPath(id) + '/exclusions', form),
  remove: (id: number, userId: number) =>
    apiRequest<void>(`${adminPath(id)}/exclusions?userId=${userId}`, { method: 'DELETE' }),
};
