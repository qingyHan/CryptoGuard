import { endpoint } from '@/shared/lib/http'

/** Pair configuration (backend SymbolConfigController, AdminSymbolController): ROLE_ADMIN only. */
export const symbolEndpoints = {
  /** A page of configured pairs. */
  page: endpoint('GET', '/symbol-config/page'),
  /** One configured pair, as stored now. */
  detail: endpoint('GET', '/symbol-config/{id}'),
  create: endpoint('POST', '/symbol-config'),
  update: endpoint('PUT', '/symbol-config/{id}'),
  remove: endpoint('DELETE', '/symbol-config/{id}'),
  /** Deletes the pairs whose ids are in the body. */
  removeMany: endpoint('DELETE', '/symbol-config/batch'),
  /** Enables or disables a configured pair (`isActive`). */
  toggle: endpoint('PATCH', '/symbol-config/{id}/toggle'),
  /** Pairs that are enabled and collected. */
  collectable: endpoint('GET', '/symbol-config/collectable'),
  /** Pairs the exchange mapping centre knows. */
  candidates: endpoint('GET', '/symbol-config/candidates'),
  /** Switches a candidate on or off in the mapping centre, on every exchange that lists it. */
  candidateStatus: endpoint('PATCH', '/symbol-config/candidates/{symbol}/status'),
  quoteCurrencies: endpoint('GET', '/symbol-config/quote-currencies'),
  /** Checks a pair against the mapping centre; an invalid one is refused (400) with the reason. */
  validate: endpoint('POST', '/symbol-config/validate'),
  /** Imports candidates of one quote currency. */
  importMany: endpoint('POST', '/symbol-config/batch-import'),
  /** Synchronises the mapping centre with the exchanges' catalogues. */
  sync: endpoint('POST', '/admin/symbols/sync'),
}
