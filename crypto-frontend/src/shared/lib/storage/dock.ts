/**
 * How wide a reader keeps the evidence dock, in this browser: a preference like the theme, kept across
 * sessions. Out-of-range or unreadable values fall back to the default.
 */

export const DOCK_WIDTH = { min: 360, max: 560, initial: 440 } as const

const KEY = 'cg.dock.width'

/** The width within the allowed range. */
export const clampDockWidth = (width: number): number =>
  Math.round(Math.min(DOCK_WIDTH.max, Math.max(DOCK_WIDTH.min, width)))

export function readDockWidth(): number {
  try {
    const stored = Number(localStorage.getItem(KEY))
    return Number.isFinite(stored) && stored >= DOCK_WIDTH.min && stored <= DOCK_WIDTH.max ? stored : DOCK_WIDTH.initial
  } catch {
    return DOCK_WIDTH.initial
  }
}

export function saveDockWidth(width: number): void {
  try {
    localStorage.setItem(KEY, String(clampDockWidth(width)))
  } catch {
    // Storage refused (quota, privacy mode): the width holds for this page view only.
  }
}
