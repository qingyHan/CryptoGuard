import { useCanGoBack, useLocation, useRouter } from '@tanstack/react-router'

import { Button } from '@/shared/ui'

/** Shown for any address that no route matches. */
export function NotFoundPage(): React.JSX.Element {
  const router = useRouter()
  const canGoBack = useCanGoBack()
  const pathname = useLocation({ select: (location) => location.pathname })

  return (
    <main className="mx-auto flex min-h-dvh max-w-xl flex-col justify-center gap-6 px-6 py-16">
      <OffScaleMark />
      <div className="flex flex-col gap-2">
        <h1 className="text-xl font-bold text-text-1">这个页面不存在</h1>
        <p className="text-text-2">
          地址 <code className="rounded-cell bg-ink-2 px-1.5 py-0.5 font-mono text-sm text-text-1">{pathname}</code>{' '}
          没有对应的页面。检查链接是否完整{canGoBack ? '，或返回上一页' : ''}。
        </p>
      </div>
      {canGoBack && (
        <div>
          <Button onClick={() => router.history.back()}>返回上一页</Button>
        </div>
      )}
    </main>
  )
}

/** A calibration scale whose reading falls outside the tolerance band: the address could not be located. */
function OffScaleMark() {
  return (
    <svg width="132" height="36" viewBox="0 0 132 36" fill="none" aria-hidden="true" className="text-text-3">
      <line x1="0" y1="18" x2="132" y2="18" stroke="currentColor" strokeOpacity="0.5" />
      <rect x="34" y="8" width="52" height="20" stroke="currentColor" strokeDasharray="3 3" />
      <line x1="60" y1="4" x2="60" y2="32" className="stroke-text-2" strokeWidth="2" />
      <rect x="114" y="10" width="5" height="16" className="stroke-brand" strokeWidth="1.5" />
    </svg>
  )
}
