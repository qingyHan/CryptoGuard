import type { PaperFeedProgress, PaperFeedReason } from '@/domains/execution'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

const REASONS: Readonly<Record<PaperFeedReason, string>> = {
  'no-new-bar': '没有新的已收盘 Bar。',
  'no-closed-bar': '等待当前周期的已收盘 K 线，不用报价代替。',
  'missing-bar': '缺少下一根已收盘 K 线，未跳过缺口。',
  'insufficient-history': '策略所需的连续历史不足，未执行待处理信号。',
  'cursor-misaligned': '历史游标不符合账户周期，未自动改写；请使用新账户继续实时观察。',
  'cursor-ahead': '账户已处理时间晚于已收盘目标，未回写历史。',
  'interval-mismatch': '历史记录与账户策略周期冲突，未自动改写；请使用新账户继续实时观察。',
  'unsupported-strategy': '旧账户的策略不可用，未作为人工策略继续执行。',
}

export const feedTime = (at: number | undefined): string => (at === undefined ? '未记录' : TIME.format(at))

export function feedFeedback(progress: PaperFeedProgress): {
  label: string
  tone: 'brand' | 'neutral' | 'warning'
  text: string
} {
  const processed =
    progress.processed === undefined ? '本批推进数量未记录' : `本批推进 ${String(progress.processed)} 根`
  const reason = progress.reason === undefined ? '' : ` ${REASONS[progress.reason]}`
  switch (progress.status) {
    case 'current':
      return {
        label: '上次检查已追平',
        tone: 'brand',
        text: `${processed}，检查目标 ${feedTime(progress.targetBarAt)}。${reason}`,
      }
    case 'recovering':
      return {
        label: '恢复计算中',
        tone: 'warning',
        text: `${processed}，尚未追平。下一根 ${feedTime(progress.nextBarAt)}，目标 ${feedTime(progress.targetBarAt)}。`,
      }
    case 'waiting':
      return {
        label: '等待已收盘数据',
        tone: 'neutral',
        text: `${processed}，等待 ${feedTime(progress.nextBarAt)}。${reason === '' ? '原因未提供或无法识别。' : reason}`,
      }
    case 'gap':
      return {
        label: '实时推进已受阻',
        tone: 'warning',
        text: `${processed}，停在 ${feedTime(progress.nextBarAt)}。${reason === '' ? '原因未提供或无法识别。' : reason}`,
      }
    case undefined:
    default:
      return { label: '恢复状态未知', tone: 'warning', text: '后端未提供可识别的恢复状态，不能确认已追平。' }
  }
}
