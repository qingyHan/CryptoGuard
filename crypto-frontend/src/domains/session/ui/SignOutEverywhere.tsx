import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'

import { refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, ConfirmDialog, Notice } from '@/shared/ui'

import { sessionMutations } from '../api/queries'

export interface SignOutEverywhereProps {
  platform: Platform
}

/**
 * Signing out on every device: asks first, then ends every session of the user at the backend, and
 * this one with them. When the backend could not, this browser stays signed in and says that the other
 * devices are still signed in, in the backend's words.
 */
export function SignOutEverywhere({ platform }: SignOutEverywhereProps): React.JSX.Element {
  const [open, setOpen] = useState(false)
  const signOut = useMutation(sessionMutations.logoutEverywhere(platform))
  return (
    <>
      <Button
        onClick={() => {
          signOut.reset()
          setOpen(true)
        }}
      >
        退出所有设备
      </Button>
      <ConfirmDialog
        open={open}
        onOpenChange={setOpen}
        title="退出所有设备"
        description="你在所有设备上的登录都会失效，包括这台浏览器，各处都需要重新登录。"
        confirmLabel="退出所有设备"
        pendingLabel="正在退出…"
        pending={signOut.isPending}
        onConfirm={() => {
          signOut.mutate(undefined, {
            onError: () => {
              setOpen(false)
            },
          })
        }}
      />
      {signOut.isError && (
        <Notice tone="warning" title="其他设备的登录没有结束">
          {`${refusalText(signOut.error)}。这台浏览器仍处于登录状态，可以稍后再试。`}
        </Notice>
      )}
    </>
  )
}
