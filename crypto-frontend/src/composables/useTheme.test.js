import { beforeEach, describe, expect, it, vi } from 'vitest'

const installMatchMedia = (matches) => {
  Object.defineProperty(window, 'matchMedia', {
    configurable: true,
    value: vi.fn(() => ({
      matches,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn()
    }))
  })
}

describe('useTheme', () => {
  beforeEach(() => {
    vi.resetModules()
    const values = new Map()
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      value: {
        getItem: vi.fn((key) => values.get(key) ?? null),
        setItem: vi.fn((key, value) => values.set(key, String(value))),
        removeItem: vi.fn((key) => values.delete(key)),
        clear: vi.fn(() => values.clear())
      }
    })
    delete document.documentElement.dataset.theme
    document.documentElement.className = ''
    document.documentElement.style.colorScheme = ''
  })

  it('跟随系统偏好并同步 Element Plus dark class', async () => {
    installMatchMedia(true)
    const { initializeTheme, useTheme } = await import('./useTheme')

    initializeTheme()
    const { themePreference, resolvedTheme, chartThemeName } = useTheme()

    expect(themePreference.value).toBe('system')
    expect(resolvedTheme.value).toBe('dark')
    expect(chartThemeName.value).toBe('crypto-guard-dark')
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
  })

  it('持久化显式选择并覆盖系统偏好', async () => {
    installMatchMedia(true)
    const { setThemePreference, useTheme, THEME_STORAGE_KEY } = await import('./useTheme')
    const { resolvedTheme } = useTheme()

    setThemePreference('light')

    expect(resolvedTheme.value).toBe('light')
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('light')
    expect(document.documentElement.dataset.theme).toBe('light')
    expect(document.documentElement.classList.contains('dark')).toBe(false)
  })

  it('非法主题值安全退化为跟随系统', async () => {
    installMatchMedia(false)
    const { setThemePreference, useTheme } = await import('./useTheme')
    const { themePreference, resolvedTheme } = useTheme()

    setThemePreference('neon')

    expect(themePreference.value).toBe('system')
    expect(resolvedTheme.value).toBe('light')
  })

  it('存储失败仍应用主题并公开失败状态，恢复后清除提示', async () => {
    installMatchMedia(false)
    const { useTheme } = await import('./useTheme')
    const theme = useTheme()
    window.localStorage.setItem.mockImplementationOnce(() => {
      throw new Error('blocked')
    })
    theme.setThemePreference('dark')
    expect(theme.themeStorageError.value).toBe(true)
    expect(document.documentElement.dataset.theme).toBe('dark')
    theme.setThemePreference('light')
    expect(theme.themeStorageError.value).toBe(false)
  })
})
