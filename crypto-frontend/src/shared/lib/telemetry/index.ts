import { createErrorReporter, type FrontendError } from './reporter'

export { createErrorReporter, type FrontendError } from './reporter'

/** Where new reports go; nowhere until the application names a destination. */
let destination: ((record: FrontendError) => void) | undefined

/** The page's reporter: every catcher in the application reports here. */
const reporter = createErrorReporter({
  now: () => Date.now(),
  url: () => location.href,
  userAgent: navigator.userAgent,
  send: (record) => {
    destination?.(record)
  },
})

export const reportFrontendError = reporter.report
export const recentFrontendErrors = reporter.recent

/** Sends each new report to `send` from now on; undefined sends them nowhere (the composition root decides). */
export function reportFrontendErrorsTo(send: ((record: FrontendError) => void) | undefined): void {
  destination = send
}

const onError = (event: ErrorEvent): void => {
  reportFrontendError('window', event.error ?? event.message, { source: event.filename, line: event.lineno })
}
const onRejection = (event: PromiseRejectionEvent): void => {
  reportFrontendError('promise', event.reason)
}

/** Reports what nothing else caught: errors thrown outside React and promises nobody awaited. */
export function reportUncaughtErrors(): () => void {
  window.addEventListener('error', onError)
  window.addEventListener('unhandledrejection', onRejection)
  return () => {
    window.removeEventListener('error', onError)
    window.removeEventListener('unhandledrejection', onRejection)
  }
}
