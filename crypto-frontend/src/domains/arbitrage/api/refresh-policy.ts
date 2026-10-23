/** How often the opportunities are read while pushes arrive: they bring new rows, the read the summary. */
export const OPPORTUNITIES_REFRESH_LIVE_MS = 60_000

/** How often they are read while the realtime link is down: reading is then the only source. */
export const OPPORTUNITIES_REFRESH_POLLING_MS = 30_000
