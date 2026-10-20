import { endpoint } from '@/shared/lib/http'

/** Alert endpoints (backend AlertController). */
export const alertEndpoints = {
  /** How many alerts nobody has read yet, across the whole store (not a page of it). */
  unreadCount: endpoint('GET', '/alerts/unread/count'),
  /** Counts across the whole store, by state and severity. */
  statistics: endpoint('GET', '/alerts/statistics'),
  /** A page of alerts. */
  list: endpoint('GET', '/alerts'),
}
