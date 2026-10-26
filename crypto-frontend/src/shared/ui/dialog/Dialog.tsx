/**
 * Dialogs of the design system. Their implementation (Base UI, with focus trapping and positioning)
 * is a separate chunk loaded the first time any dialog opens, so pages and the shell do not carry it
 * in their first screen; once loaded it stays mounted, so closing still animates.
 */
import { lazy, Suspense, useState } from 'react'

import type { ConfirmDialogProps, DialogProps } from './types'

const DialogImpl = lazy(() => import('./dialog-impl').then((module) => ({ default: module.DialogImpl })))
const ConfirmDialogImpl = lazy(() => import('./dialog-impl').then((module) => ({ default: module.ConfirmDialogImpl })))

/** Starts loading the dialog implementation ahead of the first open, e.g. while the browser is idle. */
export function preloadDialogs(): void {
  void import('./dialog-impl')
}

/**
 * What shows while a dialog's implementation loads the first time: a dimmed page and a line saying
 * what is opening, so a click on a slow network is answered at once.
 */
function Opening({ title }: { title: string }): React.JSX.Element {
  return (
    <div className="fixed inset-0 z-50 grid place-items-center bg-ink-0/50">
      <output className="rounded-overlay bg-ink-1 px-5 py-3 text-sm text-text-2 shadow-overlay">
        正在打开{title}…
      </output>
    </div>
  )
}

/** True from the first time `open` is true; a dialog that never opened renders nothing at all. */
function useOpenedOnce(open: boolean): boolean {
  const [opened, setOpened] = useState(open)
  if (open && !opened) setOpened(true)
  return opened || open
}

/**
 * A modal surface: focus is trapped inside, Escape and the backdrop close it, and focus returns to
 * whatever had it before the dialog opened.
 */
export function Dialog(props: DialogProps): React.JSX.Element | null {
  const opened = useOpenedOnce(props.open)
  if (!opened) return null
  return (
    <Suspense fallback={props.open ? <Opening title={props.title} /> : null}>
      <DialogImpl {...props} />
    </Suspense>
  )
}

/**
 * Asks before an action that ends something (signing out, releasing a takeover). Focus starts on
 * cancel, so Enter alone never confirms; the backdrop does not dismiss it.
 */
export function ConfirmDialog(props: ConfirmDialogProps): React.JSX.Element | null {
  const opened = useOpenedOnce(props.open)
  if (!opened) return null
  return (
    <Suspense fallback={props.open ? <Opening title={props.title} /> : null}>
      <ConfirmDialogImpl {...props} />
    </Suspense>
  )
}
