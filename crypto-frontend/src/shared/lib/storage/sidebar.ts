/**
 * How a reader keeps the navigation sidebar, in this browser: open or folded to its icon rail, and how
 * wide it is when open. A preference like the theme, kept across sessions. Out-of-range or unreadable
 * values fall back to the defaults; a fold never chosen is left to the screen width.
 */

export const SIDEBAR_WIDTH = { min: 208, max: 320, initial: 240, rail: 64 } as const

const KEY = 'cg.sidebar'

export interface SidebarPreference {
  /** Undefined until the reader folds or unfolds it: the screen width decides meanwhile. */
  folded: boolean | undefined
  width: number
}

/** The width within the allowed range. */
export const clampSidebarWidth = (width: number): number =>
  Math.round(Math.min(SIDEBAR_WIDTH.max, Math.max(SIDEBAR_WIDTH.min, width)))

const DEFAULTS: SidebarPreference = { folded: undefined, width: SIDEBAR_WIDTH.initial }

export function readSidebar(): SidebarPreference {
  try {
    const stored: unknown = JSON.parse(localStorage.getItem(KEY) ?? 'null')
    if (typeof stored !== 'object' || stored === null) return DEFAULTS
    const folded = 'folded' in stored && typeof stored.folded === 'boolean' ? stored.folded : undefined
    const width =
      'width' in stored &&
      typeof stored.width === 'number' &&
      stored.width >= SIDEBAR_WIDTH.min &&
      stored.width <= SIDEBAR_WIDTH.max
        ? stored.width
        : SIDEBAR_WIDTH.initial
    return { folded, width }
  } catch {
    return DEFAULTS
  }
}

export function saveSidebar(preference: SidebarPreference): void {
  try {
    localStorage.setItem(KEY, JSON.stringify({ folded: preference.folded, width: clampSidebarWidth(preference.width) }))
  } catch {
    // Storage refused (quota, privacy mode): the choice holds for this page view only.
  }
}
