/**
 * The appearance this browser keeps: the theme, the colour convention for rising and falling prices,
 * and the density of tables. Stored in localStorage, so it belongs to the browser rather than the account (07 §0), and
 * applied to <html> as the data attributes the design tokens read (tokens.css).
 */

export type ThemePreference = 'system' | 'light' | 'dark'

/** `green-up` is the default; `red-up` swaps the pair; `blue-orange` stays apart under colour-vision deficiency. */
export type Direction = 'green-up' | 'red-up' | 'blue-orange'

/** Table rows of 36px (`comfortable`) or 28px (`compact`), 04 §4. */
export type Density = 'comfortable' | 'compact'

export interface Appearance {
  theme: ThemePreference
  direction: Direction
  density: Density
}

export interface AppliedAppearance {
  appearance: Appearance
  /** The theme on screen: the preference, or the system's for `system`. */
  theme: 'light' | 'dark'
}

/** Must equal the key read inside applyAppearance, which cannot refer to it (see there). */
export const APPEARANCE_STORAGE_KEY = 'cg.appearance'

/**
 * Applies `appearance` — or, without one, the stored appearance — to the document and reports what it
 * applied. Anything stored that it does not recognise falls back to the defaults.
 *
 * Self-contained (no imports, no module-level names): the build also inlines its source into
 * index.html, where it runs before the first frame, so a light-theme user never sees the dark theme
 * flash first.
 */
export function applyAppearance(appearance?: Appearance): AppliedAppearance {
  let applied = appearance
  if (applied === undefined) {
    let source: unknown = null
    try {
      const text = localStorage.getItem('cg.appearance')
      // The previous frontend kept only the theme, under its own key.
      const legacyTheme = localStorage.getItem('crypto-guard-theme')
      if (text !== null) source = JSON.parse(text) as unknown
      else if (legacyTheme !== null) source = { theme: legacyTheme }
    } catch {
      source = null
    }
    const record = typeof source === 'object' && source !== null ? source : {}
    const theme = 'theme' in record ? record.theme : undefined
    const direction = 'direction' in record ? record.direction : undefined
    const density = 'density' in record ? record.density : undefined
    applied = {
      // Without a stored choice the product opens in the light theme; `system` stays selectable.
      theme: theme === 'dark' || theme === 'system' ? theme : 'light',
      direction: direction === 'red-up' || direction === 'blue-orange' ? direction : 'green-up',
      density: density === 'compact' ? 'compact' : 'comfortable',
    }
  }

  const dark =
    applied.theme === 'dark' || (applied.theme === 'system' && matchMedia('(prefers-color-scheme: dark)').matches)
  const root = document.documentElement
  root.setAttribute('data-theme', dark ? 'dark' : 'light')
  if (applied.direction === 'green-up') root.removeAttribute('data-direction')
  else root.setAttribute('data-direction', applied.direction)
  if (applied.density === 'compact') root.setAttribute('data-density', 'compact')
  else root.removeAttribute('data-density')
  return { appearance: applied, theme: dark ? 'dark' : 'light' }
}

/** Stores the appearance for this browser; false when the browser refuses (private mode, quota, policy). */
export function saveAppearance(appearance: Appearance): boolean {
  try {
    localStorage.setItem(APPEARANCE_STORAGE_KEY, JSON.stringify(appearance))
    return true
  } catch {
    return false
  }
}

/** Calls `listener` when another tab stores an appearance (or clears storage). */
export function onAppearanceStored(listener: () => void): () => void {
  const handle = (event: StorageEvent): void => {
    if (event.storageArea === localStorage && (event.key === APPEARANCE_STORAGE_KEY || event.key === null)) listener()
  }
  window.addEventListener('storage', handle)
  return () => {
    window.removeEventListener('storage', handle)
  }
}
