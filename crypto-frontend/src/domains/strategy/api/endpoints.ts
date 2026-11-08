import { endpoint } from '@/shared/lib/http'

/** Strategy endpoints (backend StrategyController). */
export const strategyEndpoints = {
  /** Every strategy the account may see (up to 1000) when no page is asked for. */
  list: endpoint('GET', '/strategies'),
  create: endpoint('POST', '/strategies'),
  update: endpoint('PUT', '/strategies/{id}'),
  remove: endpoint('DELETE', '/strategies/{id}'),
  /** Switches a strategy on or off; the state goes in the query (`enabled=true`). */
  toggle: endpoint('PUT', '/strategies/{id}/toggle'),
  /** Checks a strategy without saving it; a refusal does not say which part is wrong. */
  validate: endpoint('POST', '/strategies/validate'),
  preview: endpoint('POST', '/strategies/preview'),
}
