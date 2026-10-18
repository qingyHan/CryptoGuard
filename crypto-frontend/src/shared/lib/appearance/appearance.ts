import { useSyncExternalStore } from 'react'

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
  dispose: () => void
}

export function createAppearanceController(): AppearanceController {
  let state: AppearanceState = { ...applyAppearance(), persisted: true }
  const listeners = new Set<() => void>()
  const publish = (next: AppearanceState): void => {
    state = next
    for (const listener of listeners) listener()
  }

  // Another tab chose an appearance: take the stored one.
  const stopWatchingStorage = onAppearanceStored(() => {
    publish({ ...applyAppearance(), persisted: true })
  })
  // The system switched between light and dark: matters only while following it.
  const systemTheme = matchMedia('(prefers-color-scheme: dark)')
  const followSystem = (): void => {
    if (state.appearance.theme === 'system')
      publish({ ...applyAppearance(state.appearance), persisted: state.persisted })
  }
  systemTheme.addEventListener('change', followSystem)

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
    dispose: () => {
      stopWatchingStorage()
      systemTheme.removeEventListener('change', followSystem)
      listeners.clear()
    },
  }
}

/** The current appearance, re-rendering when it changes here, in another tab, or in the system. */
export function useAppearance(controller: AppearanceController): AppearanceState {
  return useSyncExternalStore(controller.subscribe, controller.current)
}
