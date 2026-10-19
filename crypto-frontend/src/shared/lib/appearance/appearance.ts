import { createContext, use, useSyncExternalStore } from 'react'

import {
  applyAppearance,
  onAppearanceStored,
  saveAppearance,
  type Appearance,
  type AppliedAppearance,
} from '../storage'

export interface AppearanceState extends AppliedAppearance {
  /** False when this browser refused to store the last change: it holds for this page only. */
  persisted: boolean
}

/** The browser's appearance, kept in step with other tabs and with the system theme. */
export interface AppearanceController {
  current: () => AppearanceState
  /** Applies the appearance at once, everywhere in this tab, and stores it for the others. */
  set: (appearance: Appearance) => void
  subscribe: (listener: () => void) => () => void
  /**
   * Follows other tabs and the system theme until the returned function is called. It can be called
   * again after stopping, as an effect that React runs twice in development does.
   */
  watch: () => () => void
}

export function createAppearanceController(): AppearanceController {
  let state: AppearanceState = { ...applyAppearance(), persisted: true }
  const listeners = new Set<() => void>()
  const publish = (next: AppearanceState): void => {
    state = next
    for (const listener of listeners) listener()
  }

  // The system switched between light and dark: matters only while following it.
  const followSystem = (): void => {
    if (state.appearance.theme === 'system')
      publish({ ...applyAppearance(state.appearance), persisted: state.persisted })
  }

  return {
    current: () => state,
    set: (appearance) => {
      const persisted = saveAppearance(appearance)
      publish({ ...applyAppearance(appearance), persisted })
    },
    subscribe: (listener) => {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
    watch: () => {
      // Another tab chose an appearance: take the stored one.
      const stopWatchingStorage = onAppearanceStored(() => {
        publish({ ...applyAppearance(), persisted: true })
      })
      const systemTheme = matchMedia('(prefers-color-scheme: dark)')
      systemTheme.addEventListener('change', followSystem)
      return () => {
        stopWatchingStorage()
        systemTheme.removeEventListener('change', followSystem)
      }
    },
  }
}

const AppearanceContext = createContext<AppearanceController | undefined>(undefined)

/**
 * Makes `value` the appearance controller of everything below it. The workspace shell provides it:
 * before sign-in nothing changes the appearance, and the first frame is themed by the inline script.
 */
export const AppearanceProvider = AppearanceContext

export function useAppearanceController(): AppearanceController {
  const controller = use(AppearanceContext)
  if (controller === undefined) throw new Error('useAppearanceController needs an AppearanceProvider above it.')
  return controller
}

/** The current appearance, re-rendering when it changes here, in another tab, or in the system. */
export function useAppearance(controller: AppearanceController): AppearanceState {
  return useSyncExternalStore(controller.subscribe, controller.current)
}
