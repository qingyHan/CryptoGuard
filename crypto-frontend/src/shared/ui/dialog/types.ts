import type { ReactNode } from 'react'

export interface DialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  /** The dialog's accessible name; shown as its heading unless `hideTitle` is set. */
  title: string
  /** For surfaces whose content already says what they are, like a search box. */
  hideTitle?: boolean
  /**
   * `center` for a decision or short form, `top` for a search surface, `left` for narrow-screen
   * navigation, `right` for a side panel, and `fullscreen` for a viewport-sized workspace.
   */
  placement?: 'center' | 'top' | 'left' | 'right' | 'fullscreen'
  width?: 'sm' | 'md' | 'rail' | 'panel'
  children: ReactNode
}

export interface ConfirmDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  title: string
  /** What happens if the user confirms: the consequence, not a question. */
  description: string
  /** Names the action with the same verb as the control that opened the dialog. */
  confirmLabel: string
  cancelLabel?: string
  onConfirm: () => void
  /** While the action runs, the confirm button is disabled and says so. */
  pending?: boolean
  pendingLabel?: string
  /**
   * For an action that cannot be undone and touches many records: the word the reader must type before
   * the confirm button works.
   */
  confirmWord?: string
}
