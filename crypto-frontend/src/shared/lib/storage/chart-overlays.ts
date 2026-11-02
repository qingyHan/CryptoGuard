/**
 * Which overlays a reader keeps on the market chart (signals, price levels), for this tab's session:
 * a choice made once stays while they move between pages, and a new tab starts with both shown.
 */

export type ChartOverlay = 'signals' | 'levels'

const keyOf = (overlay: ChartOverlay): string => `cg.chart-overlay.${overlay}`

/** Whether `overlay` is shown; shown unless the reader turned it off, or when storage cannot be read. */
export function readChartOverlay(overlay: ChartOverlay): boolean {
  try {
    return sessionStorage.getItem(keyOf(overlay)) !== 'off'
  } catch {
    return true
  }
}

export function saveChartOverlay(overlay: ChartOverlay, shown: boolean): void {
  try {
    sessionStorage.setItem(keyOf(overlay), shown ? 'on' : 'off')
  } catch {
    // Storage refused (quota, privacy mode): the choice holds for this page view only.
  }
}
