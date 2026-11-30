import { documentQuery } from './application/documentQuery';
import { drawApi } from './infrastructure/drawApi';

export const drawDocument = (id: number, admin = false) => documentQuery(id, admin, drawApi.document);
export const { mine, log, freeze, exclusions, add, remove } = drawApi;
