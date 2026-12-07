import { AlertDialog } from '@base-ui/react/alert-dialog'
import { Dialog as BaseDialog } from '@base-ui/react/dialog'
import { cva } from 'class-variance-authority'
import { useState } from 'react'

import { Button } from '../button'
import { OVERLAY_SURFACE } from '../surface'
import type { ConfirmDialogProps, DialogProps } from './types'

const BACKDROP =
  'fixed inset-0 z-40 bg-scrim transition-opacity duration-150 ease-out data-ending-style:opacity-0 data-starting-style:opacity-0'

const popupVariants = cva(
  `${OVERLAY_SURFACE} fixed z-50 flex flex-col transition-[opacity,translate,scale] duration-200 ease-out outline-none data-ending-style:opacity-0 data-ending-style:duration-100 data-starting-style:opacity-0`,
  {
    variants: {
      placement: {
        /** A decision or a short form, centred. */
        center:
          'top-1/2 left-1/2 max-h-[calc(100dvh-4rem)] -translate-x-1/2 -translate-y-1/2 data-ending-style:scale-[0.97] data-starting-style:scale-[0.97]',
        /** A search surface, near the top where the eye already is. */
        top: 'top-[12vh] left-1/2 max-h-[min(32rem,76dvh)] -translate-x-1/2 data-ending-style:-translate-y-1 data-starting-style:-translate-y-1',
        /** Navigation on narrow screens, sliding in from the left edge. */
        left: 'inset-y-0 left-0 rounded-l-none data-ending-style:-translate-x-4 data-starting-style:-translate-x-4',
        /** A side panel over the page on narrow screens, sliding in from the right edge. */
        right: 'inset-y-0 right-0 rounded-r-none data-ending-style:translate-x-4 data-starting-style:translate-x-4',
        fullscreen: 'inset-0 h-dvh w-dvw overflow-hidden rounded-none',
      },
      width: {
        sm: 'w-[min(26rem,calc(100vw-2rem))]',
        md: 'w-[min(36rem,calc(100vw-2rem))]',
        rail: 'w-[min(17.5rem,calc(100vw-3rem))]',
        panel: 'w-[min(30rem,100vw)]',
      },
    },
    defaultVariants: { placement: 'center', width: 'sm' },
  },
)

/** Base UI implementation of Dialog, loaded the first time a dialog opens. */
export function DialogImpl({
  open,
  onOpenChange,
  title,
  hideTitle = false,
  placement,
  width,
  children,
}: DialogProps): React.JSX.Element {
  return (
    <BaseDialog.Root
      open={open}
      onOpenChange={(next) => {
        onOpenChange(next)
      }}
    >
      <BaseDialog.Portal>
        <BaseDialog.Backdrop className={BACKDROP} />
        <BaseDialog.Popup className={popupVariants({ placement, width: placement === 'fullscreen' ? null : width })}>
          <BaseDialog.Title className={hideTitle ? 'sr-only' : 'px-5 pt-5 text-md font-semibold text-text-1'}>
            {title}
          </BaseDialog.Title>
          {children}
        </BaseDialog.Popup>
      </BaseDialog.Portal>
    </BaseDialog.Root>
  )
}

/** Base UI implementation of ConfirmDialog, loaded the first time one opens. */
export function ConfirmDialogImpl({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  cancelLabel = '取消',
  onConfirm,
  pending = false,
  pendingLabel,
  confirmWord,
}: ConfirmDialogProps): React.JSX.Element {
  const [typed, setTyped] = useState('')
  // Each opening starts with an empty word: this implementation stays mounted between openings.
  const [shownOpen, setShownOpen] = useState(open)
  if (shownOpen !== open) {
    setShownOpen(open)
    setTyped('')
  }
  const armed = confirmWord === undefined || typed.trim() === confirmWord
  return (
    <AlertDialog.Root
      open={open}
      onOpenChange={(next) => {
        onOpenChange(next)
      }}
    >
      <AlertDialog.Portal>
        <AlertDialog.Backdrop className={BACKDROP} />
        <AlertDialog.Popup className={popupVariants({ placement: 'center', width: 'sm' })}>
          <div className="flex flex-col gap-2 px-5 pt-5">
            <AlertDialog.Title className="text-md font-semibold text-text-1">{title}</AlertDialog.Title>
            <AlertDialog.Description className="text-text-2">{description}</AlertDialog.Description>
            {confirmWord !== undefined && (
              <label className="mt-2 flex flex-col gap-1.5 text-sm text-text-2">
                请输入「{confirmWord}」以确认
                <input
                  value={typed}
                  onChange={(event) => {
                    setTyped(event.target.value)
                  }}
                  autoComplete="off"
                  className="h-9 field px-3"
                />
              </label>
            )}
          </div>
          <div className="flex justify-end gap-2 px-5 pt-6 pb-5">
            <AlertDialog.Close render={<Button />}>{cancelLabel}</AlertDialog.Close>
            <Button variant="primary" disabled={pending || !armed} onClick={onConfirm}>
              {pending ? (pendingLabel ?? confirmLabel) : confirmLabel}
            </Button>
          </div>
        </AlertDialog.Popup>
      </AlertDialog.Portal>
    </AlertDialog.Root>
  )
}
