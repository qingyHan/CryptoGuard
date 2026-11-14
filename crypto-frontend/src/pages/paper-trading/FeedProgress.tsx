import type { PaperFeedProgress } from '@/domains/execution'

import { feedFeedback, feedTime } from './feed-feedback'

/** The last persisted check, including failures and partial progress, remains visible after a reload. */
export function FeedProgress({
  progress,
  realtime,
}: {
  progress: PaperFeedProgress
  realtime: boolean
}): React.JSX.Element {
  const feedback = feedFeedback(progress)
  return (
    <section aria-label="实时恢复进度" className="flex flex-col gap-1 rounded-control bg-ink-2 px-4 py-3 text-sm">
      {!realtime && <p className="text-text-2">当前为手动调试；以下保留最后一次实时检查。</p>}
      <p className={feedback.tone === 'warning' ? 'font-medium text-warning-fg' : 'font-medium text-text-1'}>
        {feedback.label}
      </p>
      <p className="text-text-2">{feedback.text}</p>
      <p className="text-xs text-text-3">检查于 {feedTime(progress.checkedAt)}</p>
      {progress.totalRecovered !== undefined && progress.totalRecovered > 0 && (
        <p role="note" className="text-xs text-warning-fg">
          已记录 {String(progress.totalRecovered)} 根离线恢复补算，收益包含离线期间的假设成交。 最近补算范围{' '}
          {feedTime(progress.lastRecoveryFrom)} 至 {feedTime(progress.lastRecoveryTo)}， 实际计算于{' '}
          {feedTime(progress.lastRecoveryAt)}；各笔成交另列计算来源与时间。
        </p>
      )}
    </section>
  )
}
