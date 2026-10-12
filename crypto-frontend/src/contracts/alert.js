/**
 * @typedef {Object} AlertRecord
 * @property {number|string} [id]
 * @property {number|string} [alertId]
 * @property {number|string} [externalAlertId]
 * @property {string} [symbol]
 * @property {string} [severity]
 * @property {string} [lifecycleStatus]
 * @property {boolean} [isRead]
 * @property {string|number} [triggerTime]
 */

/**
 * @typedef {Object} AlertPage
 * @property {AlertRecord[]} records
 * @property {number} total
 * @property {number|undefined} current
 * @property {number|undefined} size
 */
/** Payloads from AlertController; API functions retain ApiResponse around these. */
/** @typedef {{total: number, success: number}} AlertBatchResult */
/** @typedef {{deleted: number, keepDays: number}} AlertCleanupResult */
/** @typedef {{[key: string]: unknown}} NotificationOverview */
/** @typedef {{scanned?: number, delivered?: number, failed?: number, [key: string]: unknown}} NotificationRetryResult */
/** @typedef {{id?: number|string, name?: string, symbolPattern?: string, severityMin?: string, channel?: string, enabled?: boolean, quietHoursMuted?: boolean, maxPerHour?: number, routingReason?: string, createdAt?: string, updatedAt?: string, [key: string]: unknown}} NotificationRule */

export {}
