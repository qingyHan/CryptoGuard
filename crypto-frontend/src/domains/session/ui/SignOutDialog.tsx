import { useMutation } from '@tanstack/react-query'

import type { Platform } from '@/shared/lib/platform'
import { ConfirmDialog } from '@/shared/ui'

import { sessionMutations } from '../api/queries'

export interface SignOutDialogProps {
  platform: Platform
  open: boolean
  onOpenChange: (open: boolean) => void
}

/**
 * Confirms signing out, then signs out at the backend and in every tab. Ending the session reloads the
 * page into the sign-in page (the application's invalidation handler), so nothing here navigates.
 */
export function SignOutDialog({ platform, open, onOpenChange }: SignOutDialogProps): React.JSX.Element {
  const signOut = useMutation(sessionMutations.logout(platform))
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title="退出登录"
      description="确定要退出登录吗？这台浏览器上其他标签页也会一并退出。"
      confirmLabel="退出登录"
      pendingLabel="正在退出…"
      pending={signOut.isPending}
      onConfirm={() => {
        signOut.mutate()
      }}
    />
  )
}
