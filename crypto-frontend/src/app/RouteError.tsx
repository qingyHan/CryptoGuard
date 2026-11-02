import { Link, useRouter, type ErrorComponentProps } from '@tanstack/react-router'
import { useEffect } from 'react'

import { reportFrontendError } from '@/shared/lib/telemetry'
import { Button } from '@/shared/ui'

/** The backend's trace id, when the failure was a request it answered. */
function traceOf(error: unknown): string | undefined {
  return typeof error === 'object' && error !== null && 'traceId' in error && typeof error.traceId === 'string'
    ? error.traceId
    : undefined
}

/**
 * A page that failed to load or to draw: said plainly, reported, and recoverable without reloading the
 * tab. The workspace around it (navigation, top bar, the evidence dock) stays.
 */
export function RouteError({ error, reset }: ErrorComponentProps): React.JSX.Element {
  const router = useRouter()
  useEffect(() => {
    reportFrontendError('route', error)
  }, [error])
  const trace = traceOf(error)
  return (
    <div role="alert" className="flex flex-col items-start gap-3 px-4 pt-12 pb-20 lg:px-8">
      <h1 className="text-xl font-semibold text-text-1">这一页没有打开</h1>
      <p className="max-w-xl text-sm text-text-2">
        页面在读取或绘制时遇到了意外错误，其他页面不受影响。可以重试，或先去别的页面。
        {trace === undefined ? '' : `（追踪号 ${trace}）`}
      </p>
      <div className="flex flex-wrap gap-2">
        <Button
          onClick={() => {
            reset()
            void router.invalidate()
          }}
        >
          重试
        </Button>
        <Link
          to="/"
          className="inline-flex h-9 items-center rounded-control px-3 text-sm text-text-2 hover:bg-ink-2 hover:text-text-1"
        >
          回到首页
        </Link>
      </div>
    </div>
  )
}
