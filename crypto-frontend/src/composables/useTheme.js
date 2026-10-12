import { computed, readonly, ref } from 'vue'

export const THEME_PREFERENCES = Object.freeze(['system', 'light', 'dark'])
export const THEME_STORAGE_KEY = 'crypto-guard-theme'

const themePreference = ref('system')
const themeStorageError = ref(false)
const systemPrefersDark = ref(false)
const resolvedTheme = computed(() =>
  themePreference.value === 'system'
    ? systemPrefersDark.value
      ? 'dark'
      : 'light'
    : themePreference.value
)
const chartThemeName = computed(() => `crypto-guard-${resolvedTheme.value}`)

let initialized = false
let mediaQuery = null

const isBrowser = () => typeof window !== 'undefined' && typeof document !== 'undefined'

const readStoredPreference = () => {
  if (!isBrowser()) return 'system'
  try {
    const value = window.localStorage.getItem(THEME_STORAGE_KEY)
    return THEME_PREFERENCES.includes(value) ? value : 'system'
  } catch {
    themeStorageError.value = true
    return 'system'
  }
}

const applyResolvedTheme = () => {
  if (!isBrowser()) return
  const theme = resolvedTheme.value
  document.documentElement.dataset.theme = theme
  document.documentElement.classList.toggle('dark', theme === 'dark')
  document.documentElement.style.colorScheme = theme
}

const handleSystemThemeChange = (event) => {
  systemPrefersDark.value = Boolean(event.matches)
  if (themePreference.value === 'system') applyResolvedTheme()
}

export const initializeTheme = () => {
  if (!isBrowser() || initialized) return
  initialized = true
  mediaQuery = window.matchMedia?.('(prefers-color-scheme: dark)') || null
  systemPrefersDark.value = Boolean(mediaQuery?.matches)
  themePreference.value = readStoredPreference()
  applyResolvedTheme()
  mediaQuery?.addEventListener?.('change', handleSystemThemeChange)
}

export const setThemePreference = (preference) => {
  const normalized = THEME_PREFERENCES.includes(preference) ? preference : 'system'
  themePreference.value = normalized
  if (isBrowser()) {
    try {
      window.localStorage.setItem(THEME_STORAGE_KEY, normalized)
      themeStorageError.value = false
    } catch {
      // 存储不可用时仍保留当前会话主题。
      themeStorageError.value = true
    }
  }
  applyResolvedTheme()
}

export const useTheme = () => {
  initializeTheme()
  return {
    themePreference: readonly(themePreference),
    resolvedTheme: readonly(resolvedTheme),
    chartThemeName: readonly(chartThemeName),
    themeStorageError: readonly(themeStorageError),
    setThemePreference
  }
}
