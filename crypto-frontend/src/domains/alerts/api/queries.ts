import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchAlertBacklog, fetchLatestAlerts, fetchUnreadCount } from './alerts-api'
import type { AlertQuery } from '../model/query'
import type { NotificationRule } from '../model/notification'
import { ALERTS_REFRESH_MS, UNREAD_COUNT_REFRESH_MS } from './refresh-policy'
import {
  acknowledgeAlert,
  acknowledgeAlerts,
  fetchAlertRecord,
  fetchAlertRecords,
  fetchLifecycleCounts,
  fetchNotificationOverview,
  fetchNotificationRules,
  markNotificationRead,
  purgeExpiredAlerts,
  removeAlert,
  removeAlerts,
  removeNotificationRule,
  resolveAlert,
  resolveAlerts,
  retryFailedNotifications,
  saveNotificationRule,
} from './workspace-api'

const alertKeys = {
  all: ['alerts'] as const,
  unreadCount: () => [...alertKeys.all, 'unread-count'] as const,
  backlog: () => [...alertKeys.all, 'backlog'] as const,
  latest: (size: number) => [...alertKeys.allLatest(), size] as const,
  /** The latest alerts, whatever their number: what a write changes for the overview. */
  allLatest: () => [...alertKeys.all, 'latest'] as const,
  /** Everything the workspace lists: a write invalidates it all at once. */
  workspace: () => [...alertKeys.all, 'workspace'] as const,
  records: (query: AlertQuery) => [...alertKeys.workspace(), 'records', query] as const,
  counts: (query: AlertQuery) =>
    [...alertKeys.workspace(), 'counts', { ...query, status: 'all', page: 1, sort: '' }] as const,
  record: (recordId: number) => [...alertKeys.workspace(), 'record', recordId] as const,
  overview: () => [...alertKeys.all, 'notifications', 'overview'] as const,
  rules: () => [...alertKeys.all, 'notifications', 'rules'] as const,
}

/** Unread alerts across the store. A failed refresh keeps the last count; the caller says it is unconfirmed. */
const unreadCountQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.unreadCount(),
    queryFn: ({ signal }) => fetchUnreadCount(clientOf(platform.transport), signal),
    refetchInterval: UNREAD_COUNT_REFRESH_MS,
    retry: false,
  })

/** The open backlog across the whole store, with its critical and high part. */
const backlogQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.backlog(),
    queryFn: ({ signal }) => fetchAlertBacklog(clientOf(platform.transport), signal),
    refetchInterval: ALERTS_REFRESH_MS,
    retry: false,
  })

/** The most recently triggered alerts. */
const latestQuery = (platform: Platform, size: number) =>
  queryOptions({
    queryKey: alertKeys.latest(size),
    queryFn: ({ signal }) => fetchLatestAlerts(clientOf(platform.transport), size, signal),
    refetchInterval: ALERTS_REFRESH_MS,
    retry: false,
  })

/**
 * A page of the workspace's list. Read when the query changes and after every write; new alerts are
 * announced by push, not polled for. A new query shows nothing of the previous one's rows.
 */
const recordsQuery = (platform: Platform, query: AlertQuery) =>
  queryOptions({
    queryKey: alertKeys.records(query),
    queryFn: ({ signal }) => fetchAlertRecords(clientOf(platform.transport), query, Date.now(), signal),
    retry: false,
  })

/** How many alerts each lifecycle state holds under the query's other conditions. */
const countsQuery = (platform: Platform, query: AlertQuery) =>
  queryOptions({
    queryKey: alertKeys.counts(query),
    queryFn: ({ signal }) => fetchLifecycleCounts(clientOf(platform.transport), query, Date.now(), signal),
    retry: false,
  })

/** One alert in full, for the detail. */
const recordQuery = (platform: Platform, recordId: number) =>
  queryOptions({
    queryKey: alertKeys.record(recordId),
    queryFn: ({ signal }) => fetchAlertRecord(clientOf(platform.transport), recordId, signal),
    retry: false,
  })

/** Where notifications went; read when the routing tab opens and after its actions. */
const overviewQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.overview(),
    queryFn: ({ signal }) => fetchNotificationOverview(clientOf(platform.transport), signal),
    retry: false,
  })

const rulesQuery = (platform: Platform) =>
  queryOptions({
    queryKey: alertKeys.rules(),
    queryFn: ({ signal }) => fetchNotificationRules(clientOf(platform.transport), signal),
    retry: false,
  })

export const alertQueries = {
  unreadCount: unreadCountQuery,
  backlog: backlogQuery,
  latest: latestQuery,
  allLatest: alertKeys.allLatest,
  workspace: alertKeys.workspace,
  records: recordsQuery,
  counts: countsQuery,
  record: recordQuery,
  overview: overviewQuery,
  rules: rulesQuery,
}

/** The workspace's writes; the page invalidates `alertQueries.workspace()` after each. */
const acknowledgeMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (recordId: number) => acknowledgeAlert(clientOf(platform.transport), recordId) })

const resolveMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (recordId: number) => resolveAlert(clientOf(platform.transport), recordId) })

const removeMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (recordId: number) => removeAlert(clientOf(platform.transport), recordId) })

const acknowledgeManyMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (recordIds: readonly number[]) => acknowledgeAlerts(clientOf(platform.transport), recordIds),
  })

const resolveManyMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (recordIds: readonly number[]) => resolveAlerts(clientOf(platform.transport), recordIds),
  })

const removeManyMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (recordIds: readonly number[]) => removeAlerts(clientOf(platform.transport), recordIds),
  })

const purgeExpiredMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: () => purgeExpiredAlerts(clientOf(platform.transport)) })

const markNotificationReadMutation = (platform: Platform) =>
  mutationOptions({
    mutationFn: (deliveryId: number) => markNotificationRead(clientOf(platform.transport), deliveryId),
  })

const retryFailedNotificationsMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: () => retryFailedNotifications(clientOf(platform.transport)) })

const saveRuleMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (rule: NotificationRule) => saveNotificationRule(clientOf(platform.transport), rule) })

const removeRuleMutation = (platform: Platform) =>
  mutationOptions({ mutationFn: (ruleId: number) => removeNotificationRule(clientOf(platform.transport), ruleId) })

export const alertMutations = {
  acknowledge: acknowledgeMutation,
  resolve: resolveMutation,
  remove: removeMutation,
  acknowledgeMany: acknowledgeManyMutation,
  resolveMany: resolveManyMutation,
  removeMany: removeManyMutation,
  purgeExpired: purgeExpiredMutation,
  markNotificationRead: markNotificationReadMutation,
  retryFailedNotifications: retryFailedNotificationsMutation,
  saveRule: saveRuleMutation,
  removeRule: removeRuleMutation,
}
