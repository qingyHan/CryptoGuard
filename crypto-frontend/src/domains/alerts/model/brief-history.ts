import type { HitRateStatus } from './record'

const HISTORY_TEXT: Record<HitRateStatus, string> = {
  AVAILABLE: '同方向 1 分钟模型的历史回标统计，跨模型与特征版本；收益未扣执行成本。',
  EMPTY: '简报生成时，尚无同方向已回标样本。',
  UNAVAILABLE: '简报生成时，历史统计读取失败或数据不合格。',
  NOT_APPLICABLE: '未识别到方向信号，不计算历史命中率。',
  UNKNOWN: '这份简报未提供有效的历史统计资格。',
}

/** 简报生成时的统计资格，不能据旧简报推断当前依赖状态。 */
export const historicalHitRateText = (status: HitRateStatus): string => HISTORY_TEXT[status]
