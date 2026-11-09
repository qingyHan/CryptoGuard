/**
 * What a run was made from, as the backend tagged it when it stored the run (GET
 * /backtests/runs/{runId}/tags, FR-15): data version, parameter hash, code version, costs and so on.
 */
import { isRecord } from '@/shared/lib/fields'

export interface RunTag {
  key: string
  /** In words where the key is known; the key itself otherwise. */
  label: string
  value: string
}

const LABELS: Readonly<Record<string, string>> = {
  data_version: '数据版本',
  params_hash: '参数哈希',
  code_version: '代码版本',
  build_time: '构建时间',
  engine_mode: '引擎',
  data_source: '数据来源',
  data_count: '数据条数',
  raw_count: '原始条数',
  data_start: '数据起点',
  data_end: '数据终点',
  fee_rate: '手续费率',
  slippage_bps: '滑点（bps）',
  position_size: '仓位比例',
  strategy_params: '策略参数',
}

/** The tags of `runId`, by key; every tag must be text, or the answer is not one. */
export function runTagsFrom(runId: string, data: unknown): readonly RunTag[] {
  if (!isRecord(data) || data['runId'] !== runId || !isRecord(data['tags']))
    throw new TypeError('The run tags are not an object for this run.')
  return Object.entries(data['tags']).map(([key, value]) => {
    if (typeof value !== 'string') throw new TypeError(`The run tag ${key} is not text.`)
    return { key, label: LABELS[key] ?? key, value }
  })
}
