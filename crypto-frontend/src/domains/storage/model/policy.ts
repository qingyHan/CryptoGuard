/**
 * Retention policies (`data_retention_policy`): how many days each layer keeps, and whether the
 * clean-up runs for it. Only those two can be changed here; compression, archiving and the run window
 * belong to the deployment and are shown as they are. The layer's prefix says where it lives.
 */
import { countIn, isRecord, momentIn, textIn, type Fields } from '@/shared/lib/fields'

export type PolicyStore = 'ClickHouse' | 'Lakehouse' | 'MySQL' | '其他'

export interface RetentionPolicy {
  id: number
  layer: string
  store: PolicyStore
  ttlDays: number | undefined
  enabled: boolean
  compressCodec: string | undefined
  archiveEnabled: boolean | undefined
  activeWindow: string | undefined
  updatedBy: number | undefined
  updatedAt: number | undefined
}

export const TTL_MAX_DAYS = 3650

const storeOf = (layer: string): PolicyStore => {
  const prefix = layer.split('_')[0]?.toUpperCase()
  if (prefix === 'CLICKHOUSE') return 'ClickHouse'
  if (prefix === 'LAKEHOUSE') return 'Lakehouse'
  return prefix === 'MYSQL' ? 'MySQL' : '其他'
}

/** The backend stores flags as 0/1. */
const flagIn = (fields: Fields, name: string): boolean | undefined => {
  const value = fields[name]
  if (typeof value === 'boolean') return value
  return value === 1 ? true : value === 0 ? false : undefined
}

function policyFrom(fields: Fields): RetentionPolicy | undefined {
  const id = countIn(fields, 'id')
  const layer = textIn(fields, 'layer')
  if (id === undefined || layer === undefined) return undefined
  return {
    id,
    layer,
    store: storeOf(layer),
    ttlDays: countIn(fields, 'ttlDays'),
    enabled: flagIn(fields, 'enabled') === true,
    compressCodec: textIn(fields, 'compressCodec'),
    archiveEnabled: flagIn(fields, 'archiveEnabled'),
    activeWindow: textIn(fields, 'activeWindow'),
    updatedBy: countIn(fields, 'updatedBy'),
    updatedAt: momentIn(fields, 'updatedAt'),
  }
}

/** `GET /admin/lifecycle/policies`: a list of objects, or the answer is broken. */
export function policiesFrom(data: unknown): RetentionPolicy[] {
  if (!Array.isArray(data) || !data.every(isRecord)) throw new TypeError('The policies are not a list of objects.')
  return data.flatMap((row) => policyFrom(row) ?? [])
}

/** `PUT /admin/lifecycle/policies/{id}`: the policy as saved. */
export function policyAnswerFrom(data: unknown): RetentionPolicy {
  const policy = isRecord(data) ? policyFrom(data) : undefined
  if (policy === undefined) throw new TypeError('The saved policy is not a policy.')
  return policy
}

export interface PolicyDraft {
  /** As typed. */
  ttlDays: string
  enabled: boolean
}

export const policyDraftOf = (policy: RetentionPolicy): PolicyDraft => ({
  ttlDays: policy.ttlDays === undefined ? '' : String(policy.ttlDays),
  enabled: policy.enabled,
})

export function policyError(draft: PolicyDraft): string | undefined {
  const days = Number(draft.ttlDays)
  return Number.isInteger(days) && days >= 1 && days <= TTL_MAX_DAYS
    ? undefined
    : `保留天数须为 1–${String(TTL_MAX_DAYS)} 的整数`
}

export const policyBody = (draft: PolicyDraft): Readonly<Record<string, unknown>> => ({
  ttlDays: Number(draft.ttlDays),
  enabled: draft.enabled,
})

/**
 * What saving would make the next clean-up delete that it would not delete now, in words; undefined
 * when it deletes nothing more (keeping longer, or switching the policy off).
 */
export function policyRisk(policy: RetentionPolicy, draft: PolicyDraft): string | undefined {
  const days = Number(draft.ttlDays)
  if (!draft.enabled) return undefined
  if (!policy.enabled) return `启用后，下次清理将删除 ${policy.layer} 中早于 ${String(days)} 天的数据。`
  if (policy.ttlDays !== undefined && days < policy.ttlDays)
    return `保留天数从 ${String(policy.ttlDays)} 天缩短到 ${String(days)} 天，下次清理将多删除 ${String(days)}–${String(policy.ttlDays)} 天前的数据。`
  return undefined
}

const STORE_ORDER: readonly PolicyStore[] = ['ClickHouse', 'Lakehouse', 'MySQL', '其他']

/** The policies by store, each store's layers in name order. */
export function policiesByStore(
  policies: readonly RetentionPolicy[],
): { store: PolicyStore; policies: RetentionPolicy[] }[] {
  return STORE_ORDER.flatMap((store) => {
    const own = policies.filter((policy) => policy.store === store).toSorted((a, b) => a.layer.localeCompare(b.layer))
    return own.length === 0 ? [] : [{ store, policies: own }]
  })
}
