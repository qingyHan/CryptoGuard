import { endpoint } from '@/shared/lib/http'

/** Alert endpoints (backend AlertController and AlertNotificationController). */
export const alertEndpoints = {
  /** How many alerts nobody has read yet, across the whole store (not a page of it). */
  unreadCount: endpoint('GET', '/alerts/unread/count'),
  /** A page of alerts. */
  list: endpoint('GET', '/alerts'),
  /** One alert, in full. */
  detail: endpoint('GET', '/alerts/{id}'),
  /** Acknowledges an alert: the backend records it as read (OPEN → ACKED). */
  markRead: endpoint('PUT', '/alerts/{id}/read'),
  resolve: endpoint('PUT', '/alerts/{id}/resolve'),
  remove: endpoint('DELETE', '/alerts/{id}'),
  /** Acknowledges the alerts whose record ids are in the body. */
  batchRead: endpoint('PUT', '/alerts/batch-read'),
  batchResolve: endpoint('PUT', '/alerts/batch-resolve'),
  batchRemove: endpoint('DELETE', '/alerts/batch'),
  /** Deletes every record created more than `days` ago (ADMIN and OPS only). */
  purgeExpired: endpoint('DELETE', '/alerts/expired'),
  notificationOverview: endpoint('GET', '/alerts/notifications/overview'),
  /** Marks an in-app notification as read. */
  notificationRead: endpoint('PUT', '/alerts/notifications/{id}/read'),
  retryFailedNotifications: endpoint('POST', '/alerts/notifications/retry-failed'),
  notificationRules: endpoint('GET', '/alerts/notifications/rules'),
  saveNotificationRule: endpoint('POST', '/alerts/notifications/rules'),
  removeNotificationRule: endpoint('DELETE', '/alerts/notifications/rules/{id}'),
}
