import { useQuery } from '@tanstack/react-query'

import {
  alertQueries,
  alertTypeText,
  factsOf,
  historicalHitRateText,
  LIFECYCLE_TEXT,
  missingEvidenceText,
  sourceText,
  type AlertBrief,
  type AlertRecord,
} from '@/domains/alerts'
import { useView } from '@/shared/lib/errors'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, Caveat, KeyValueList, Markdown, Notice, SeverityMark, Tag } from '@/shared/ui'

import { changeText, localTime, priceText, utcTime } from './format'

const at = (moment: number | undefined): string => (moment === undefined ? '未提供' : localTime(moment))

/** 仅格式化已获资格的比例；未知由简报状态表达。 */
const shareText = (value: number, digits: number): string => `${formatNumber(value * 100, digits)}%`

/** Which tool and source a piece of evidence came from. */
function whereOf(tool: string | undefined, source: string | undefined): string {
  const parts = [tool, source].filter((part) => part !== undefined)
  return parts.length === 0 ? '来源未提供' : parts.join(' · ')
}

function BriefCard({ brief }: { brief: AlertBrief }): React.JSX.Element {
  const ungrounded = brief.grounded === false
  return (
    <section aria-label="自动简报" className="flex flex-col gap-3 rounded-control border border-rule p-3">
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="text-sm font-semibold text-text-1">自动简报</h3>
        {brief.advisoryOnly && <Tag tone="info">只读建议</Tag>}
      </div>
      {brief.summary !== undefined && <p className="text-sm text-text-1">{brief.summary}</p>}
      {ungrounded && (
        <Notice tone="warning" title="项目证据不可用">
          {missingEvidenceText(brief.dataMissingReason)}
        </Notice>
      )}
      {brief.hitRate !== undefined && (
        <KeyValueList
          items={[
            { key: '历史命中率', value: shareText(brief.hitRate.winRate, 1) },
            {
              key: '样本数',
              value: String(brief.hitRate.sampleCount),
            },
            { key: '30 分钟方向对齐收益', value: shareText(brief.hitRate.avgReturn30m, 2) },
          ]}
        />
      )}
      <p
        className={
          brief.hitRateStatus === 'UNAVAILABLE' || brief.hitRateStatus === 'UNKNOWN'
            ? 'text-xs text-warning-fg'
            : 'text-xs text-text-3'
        }
      >
        {historicalHitRateText(brief.hitRateStatus)}
      </p>
      {brief.recommendation !== undefined && <p className="text-sm text-text-2">{brief.recommendation}</p>}
      {brief.evidence.length > 0 && (
        <div className="flex flex-col gap-1.5">
          <h4 className="text-xs font-medium text-text-3">{ungrounded ? '审计锚点' : '证据来源'}</h4>
          <ul className="flex flex-col gap-2 text-xs">
            {brief.evidence.map((item) => (
              <li key={item.nodeId} className="flex flex-col gap-0.5">
                <span className="flex flex-wrap items-center gap-2">
                  <span className="font-mono break-all text-text-1">{item.nodeId}</span>
                  <Tag
                    tone={
                      item.provenance === 'OBSERVED' ? 'ok' : item.provenance === 'SYNTHETIC' ? 'warning' : 'neutral'
                    }
                  >
                    {item.provenance}
                  </Tag>
                </span>
                <span className="text-text-2">
                  {whereOf(item.toolName, item.source)}
                  {item.observedAt !== undefined && ` · 观测于 ${localTime(item.observedAt)}`}
                </span>
                {item.provenance === 'SYNTHETIC' && <span className="text-warning-fg">合成证据，仅作降级参考</span>}
                {item.normalized && (
                  <span className="text-warning-fg">
                    来源标记已规范化：{item.originalProvenance ?? 'UNKNOWN'} → {item.provenance}
                  </span>
                )}
              </li>
            ))}
          </ul>
        </div>
      )}
    </section>
  )
}

export interface AlertDetailProps {
  platform: Platform
  recordId: number
  /** The row as the list has it, shown while the full record is read. */
  snapshot: AlertRecord | undefined
  busy: boolean
  onAcknowledge: (record: AlertRecord) => void
  onResolve: (record: AlertRecord) => void
  onExplain: (record: AlertRecord) => void
  /** Opens the alert's Why report. */
  onTrace: (record: AlertRecord) => void
  onChart: (record: AlertRecord) => void
  /** Asks to delete the alert. */
  onRemove: (record: AlertRecord) => void
  /** Ends the detail: the address forgets the alert. */
  onClose: () => void
}

/**
 * One alert in full, in the evidence dock: what fired, the type's own readings, where it came from, its
 * lifecycle and deduplication, the automatic brief and the investigation's explanation.
 */
export function AlertDetail({
  platform,
  recordId,
  snapshot,
  busy,
  onAcknowledge,
  onResolve,
  onExplain,
  onTrace,
  onChart,
  onRemove,
  onClose,
}: AlertDetailProps): React.JSX.Element {
  const read = useView(useQuery(alertQueries.record(platform, recordId)))
  if (read.denied) return <Notice tone="warning">当前账号无权查看这条预警。</Notice>
  const record = read.data ?? snapshot
  if (record === undefined) {
    return read.failed ? (
      <Notice tone="warning">这条预警读取失败，可能已被删除。</Notice>
    ) : (
      <p className="text-sm text-text-3">读取中…</p>
    )
  }
  const facts = factsOf(record)
  return (
    <article aria-label={`预警 ${record.alertId}`} className="flex flex-col gap-4">
      <header className="flex flex-col gap-2">
        <p className="flex flex-wrap items-center gap-2 text-sm">
          {record.severity === undefined ? (
            <span className="text-text-3">级别未知</span>
          ) : (
            <SeverityMark severity={record.severity} />
          )}
          <span className="font-semibold text-text-1">{alertTypeText(record.type)}</span>
          {record.symbol !== undefined && <span className="text-text-2">{record.symbol}</span>}
          <Tag tone={record.lifecycle === 'resolved' ? 'neutral' : record.lifecycle === 'acked' ? 'info' : 'warning'}>
            {LIFECYCLE_TEXT[record.lifecycle]}
          </Tag>
        </p>
        <p className="text-sm text-text-1">{record.message === '' ? '（无说明）' : record.message}</p>
        {read.data === undefined && !read.failed && <p className="text-xs text-text-3">读取完整记录…</p>}
        {read.failed && <Caveat>完整记录读取失败，以下为列表中的内容。</Caveat>}
      </header>
      <div className="flex flex-wrap gap-2">
        {record.lifecycle === 'open' && (
          <Button size="sm" disabled={busy} onClick={() => onAcknowledge(record)}>
            确认
          </Button>
        )}
        {record.lifecycle !== 'resolved' && (
          <Button size="sm" disabled={busy} onClick={() => onResolve(record)}>
            解除
          </Button>
        )}
        {record.symbol !== undefined && (
          <Button size="sm" variant="ghost" onClick={() => onChart(record)}>
            在 K 线看这一刻
          </Button>
        )}
        <Button size="sm" variant="ghost" onClick={() => onTrace(record)}>
          追因
        </Button>
        <Button size="sm" variant="ghost" onClick={() => onExplain(record)}>
          让研判解释
        </Button>
        <Button size="sm" variant="ghost" onClick={() => onRemove(record)}>
          删除
        </Button>
        <Button size="sm" variant="ghost" className="ml-auto" onClick={onClose}>
          关闭详情
        </Button>
      </div>
      <KeyValueList
        items={[
          {
            key: '触发时间',
            value:
              record.triggeredAt === undefined
                ? '未提供'
                : `${localTime(record.triggeredAt)}（${utcTime(record.triggeredAt)}）`,
          },
          { key: '价格', value: record.price === undefined ? '未提供' : priceText(record.price) },
          { key: '涨跌', value: record.changePercent === undefined ? '未提供' : changeText(record.changePercent) },
          { key: '数据来源', value: sourceText(record.sourceExchange) },
          { key: '数据质量分', value: record.dqScore === undefined ? '未提供' : formatNumber(record.dqScore, 3) },
          { key: '聚合', value: `${String(record.dedupCount)} 次` },
          { key: '首次出现', value: at(record.firstSeenAt) },
          { key: '最近出现', value: at(record.lastSeenAt) },
          { key: '降噪截止', value: at(record.suppressedUntil) },
          { key: '路由通道', value: record.routingChannel ?? 'realtime' },
          { key: '业务 ID', value: <span className="font-mono break-all">{record.alertId}</span> },
        ]}
      />
      {record.sourceExchange === 'composite' && (
        <Notice>来源口径：跨交易所市场分析，不代表单一交易所可执行报价；套利各腿来源见明细。</Notice>
      )}
      {facts.length > 0 && (
        <section aria-label="类型明细" className="flex flex-col gap-2">
          <h3 className="text-sm font-semibold text-text-1">类型明细</h3>
          <KeyValueList
            items={facts.map((fact) => ({
              key: fact.label,
              value: fact.notable === true ? <strong className="text-warning-fg">{fact.value}</strong> : fact.value,
            }))}
          />
        </section>
      )}
      {record.brief !== undefined && <BriefCard brief={record.brief} />}
      {record.explanation !== undefined && (
        <section aria-label="AI 归因分析" className="flex flex-col gap-2">
          <h3 className="text-sm font-semibold text-text-1">AI 归因分析</h3>
          <Markdown>{record.explanation}</Markdown>
        </section>
      )}
    </article>
  )
}
