import {
  getAlerts,
  getAlertDetail,
  getUnreadCount,
  markAlertAsRead,
  resolveAlert,
  deleteAlert,
  batchMarkAsRead,
  batchDeleteAlerts,
  deleteExpiredAlerts
} from '../../src/api/alert'

// Never executed: compile-time consumers must use the preserved response envelope.
async function checkAlertApi() {
  const page = await getAlerts({ page: 1 })
  const detail = await getAlertDetail(1)
  const count = await getUnreadCount()
  const read = await markAlertAsRead(1)
  const resolved = await resolveAlert(1)
  const deleted = await deleteAlert(1)
  const batchRead = await batchMarkAsRead([1])
  const batchDelete = await batchDeleteAlerts([1])
  const cleanup = await deleteExpiredAlerts()
  page.data?.records.forEach((record) => {
    void record.symbol
  })
  detail.data?.symbol?.toUpperCase()
  count.data?.toFixed()
  batchRead.data?.success.toFixed()
  batchDelete.data?.total.toFixed()
  cleanup.data?.deleted.toFixed()
  /** @type {null} */
  const empty = read.data
  void [empty, resolved.data, deleted.data]
  // @ts-expect-error envelope is not a page
  page.records
  // @ts-expect-error identifiers do not exist on the envelope
  detail.id
  // @ts-expect-error count is numeric, not a string
  count.data?.toUpperCase()
  // @ts-expect-error action returns no record
  read.data.id
  // @ts-expect-error batch counters are numeric
  batchRead.data?.success.toUpperCase()
  // @ts-expect-error cleanup has deleted/keepDays, not batch counters
  cleanup.data?.success
}
void checkAlertApi
