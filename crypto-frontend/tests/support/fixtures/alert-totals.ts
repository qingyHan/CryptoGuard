/**
 * Whole-store alert totals as `GET /alerts?size=1` answers them: the backlog the dashboard counts is
 * four such reads (everything, open, open critical, open high). The page shape is the one captured
 * from the backend on 2026-10-21; only `total` is read. Shared by MSW and the E2E routes.
 */
export interface AlertTotals {
  total: number
  open: number
  openCritical: number
  openHigh: number
}

export const BACKLOG: AlertTotals = { total: 14, open: 9, openCritical: 2, openHigh: 3 }

/** Whether a read of `/api/alerts` with these search parameters asks only for a total (one row). */
export const isTotalRead = (search: URLSearchParams): boolean => search.get('size') === '1'

/** Whether it is the first of the four backlog reads (no filter): one per refresh of the backlog. */
export const isBacklogRound = (search: URLSearchParams): boolean =>
  isTotalRead(search) && !search.has('lifecycleStatus')

function totalFor(search: URLSearchParams, totals: AlertTotals): number {
  if (search.get('lifecycleStatus') !== 'OPEN') return totals.total
  if (search.get('severity') === 'CRITICAL') return totals.openCritical
  if (search.get('severity') === 'HIGH') return totals.openHigh
  return totals.open
}

interface TotalPage {
  code: 200
  message: string
  data: { current: 1; size: 1; total: number; pages: number; records: []; hasPrevious: false; hasNext: boolean }
  timestamp: string
  success: true
}

/** The backend's response body to a total read under `totals`. */
export function totalPageBody(search: URLSearchParams, totals: AlertTotals = BACKLOG): TotalPage {
  const total = totalFor(search, totals)
  return {
    code: 200,
    message: 'Success',
    data: { current: 1, size: 1, total, pages: total, records: [], hasPrevious: false, hasNext: total > 1 },
    timestamp: '2026-10-21T03:40:03Z',
    success: true,
  }
}
