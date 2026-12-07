import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { useEffect, useEffectEvent, useRef, useState } from 'react'

import {
  alertQueries,
  alertTypeText,
  historicalHitRateText,
  missingEvidenceText,
  type AlertRecord,
} from '@/domains/alerts'
import {
  auditExtraOf,
  byBusinessTime,
  byRelevance,
  caseOutcomeText,
  cognitionMutations,
  cognitionQueries,
  collectionSummary,
  collectionText,
  EVIDENCE_CHANNELS,
  evidenceLineOf,
  feedbackBodyOf,
  marketLocationOf,
  narrativeOf,
  nodeTypeText,
  RATIONALE_LIMIT,
  useLaunchCopilot,
  VERDICT_TEXT,
  type AuditSubject,
  type EvidenceNode,
  type KpiEvent,
  type Verdict,
  type WhyClaim,
  type WhyReport as Report,
} from '@/domains/cognition'
import { isAccessDenied } from '@/shared/lib/errors'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, ErrorState, KeyValueList, Notice, Tag } from '@/shared/ui'

import { EvidenceCard } from './EvidenceCard'
import { localTime, utcTime } from './format'

const PATH_TEXT: Readonly<Record<string, string>> = { SIDECAR: '认知引擎', DETERMINISTIC_FALLBACK: '确定性降级' }
const VERDICTS: readonly Verdict[] = ['ACCEPT', 'REJECT', 'UNSURE']

/** Scrolls an evidence card into view, without motion when the reader asked for less of it. */
function scrollToEvidence(nodeId: string): void {
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches
  document
    .getElementById(`evidence-${nodeId}`)
    ?.scrollIntoView({ behavior: still ? 'auto' : 'smooth', block: 'center' })
}

function Claims({
  title,
  claims,
  empty,
}: {
  title: string
  claims: readonly WhyClaim[]
  empty: string
}): React.JSX.Element {
  return (
    <section aria-label={title} className="flex flex-col gap-2">
      <h3 className="text-sm font-semibold text-text-1">{title}</h3>
      {claims.length === 0 ? (
        <p className="text-sm text-text-3">{empty}</p>
      ) : (
        <ul className="flex flex-col gap-2 text-sm">
          {claims.map((claim) => (
            <li key={claim.claim} className="flex flex-col gap-0.5">
              <span className="text-text-1">{claim.claim}</span>
              <span className="text-xs text-text-3">
                {claim.confidence === undefined ? '' : `置信度 ${formatNumber(claim.confidence, 2)} · `}
                {claim.evidenceIds.length === 0 ? '未引用证据' : `证据 ${claim.evidenceIds.join('、')}`}
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

interface FeedbackProps {
  pending: boolean
  submitted: { verdict: Verdict; at: number } | undefined
  failure: string | undefined
  onSubmit: (verdict: Verdict, rationale: string) => void
}

function FeedbackForm({ pending, submitted, failure, onSubmit }: FeedbackProps): React.JSX.Element {
  const [verdict, setVerdict] = useState<Verdict | undefined>(undefined)
  const [rationale, setRationale] = useState('')
  if (submitted !== undefined) {
    return (
      <output className="text-sm text-text-2">
        已记录为「{VERDICT_TEXT[submitted.verdict]}」· {localTime(submitted.at)}
      </output>
    )
  }
  return (
    <form
      className="flex flex-col gap-2"
      onSubmit={(event) => {
        event.preventDefault()
        if (verdict !== undefined) onSubmit(verdict, rationale)
      }}
    >
      <fieldset className="m-0 flex gap-2 border-0 p-0">
        <legend className="mb-1.5 text-sm font-semibold text-text-1">你的判断</legend>
        {VERDICTS.map((each) => (
          <label
            key={each}
            className="inline-flex h-8 cursor-pointer items-center gap-1.5 rounded-control border border-rule px-3 text-sm has-checked:border-brand has-checked:bg-brand/10"
          >
            <input
              type="radio"
              name="why-verdict"
              value={each}
              checked={verdict === each}
              onChange={() => {
                setVerdict(each)
              }}
            />
            {VERDICT_TEXT[each]}
          </label>
        ))}
      </fieldset>
      <label className="flex flex-col gap-1.5 text-sm text-text-2">
        理由（可选）
        <textarea
          rows={2}
          maxLength={RATIONALE_LIMIT}
          value={rationale}
          onChange={(event) => {
            setRationale(event.target.value)
          }}
          className="field resize-none px-3 py-2"
        />
        <span className="self-end text-xs text-text-3 tabular">
          {rationale.length}/{RATIONALE_LIMIT}
        </span>
      </label>
      <p className="text-xs text-text-3">反馈会记录到该预警的人工判断中。</p>
      {failure !== undefined && <p className="text-sm text-warning-fg">{failure}</p>}
      <Button
        type="submit"
        size="sm"
        variant="primary"
        className="self-start"
        disabled={verdict === undefined || pending}
      >
        {pending ? '提交中…' : '提交反馈'}
      </Button>
    </form>
  )
}

function Audit({ report }: { report: Report }): React.JSX.Element {
  // The fallback path does not measure; on any other path a missing figure is just not given.
  const unmeasured = report.executionPath === 'DETERMINISTIC_FALLBACK' ? '未测量' : '未提供'
  return (
    <section aria-label="审计" className="flex flex-col gap-2">
      <h3 className="text-sm font-semibold text-text-1">审计</h3>
      <KeyValueList
        items={[
          { key: '推理模型', value: report.model ?? '未提供' },
          {
            key: '执行路径',
            value: report.executionPath === undefined ? '路径未知' : (PATH_TEXT[report.executionPath] ?? '路径未知'),
          },
          ...(report.degradedReason === undefined ? [] : [{ key: '降级原因', value: report.degradedReason }]),
          { key: '时延', value: report.latencyMs === undefined ? unmeasured : `${String(report.latencyMs)} ms` },
          {
            key: 'Token',
            value:
              report.tokensIn === undefined || report.tokensOut === undefined
                ? unmeasured
                : `输入 ${String(report.tokensIn)} / 输出 ${String(report.tokensOut)}`,
          },
          { key: '关联 ID', value: <span className="font-mono break-all">{report.correlationId ?? '未提供'}</span> },
        ]}
      />
    </section>
  )
}

export interface WhyReportProps {
  platform: Platform
  /** The alert the report is about (as the list or its full read has it). */
  record: AlertRecord
}

/**
 * The Why report on one alert, in the evidence dock: the conclusion with its citations, the reasons
 * for and against, similar cases, the evidence by channel and by business time, the audit trail, the
 * way on to the investigation or the chart, and the reader's verdict. Its use is recorded as KPI events
 * naming the alert by its business id.
 */
export function WhyReport({ platform, record }: WhyReportProps): React.JSX.Element {
  const client = useQueryClient()
  const navigate = useNavigate()
  const launch = useLaunchCopilot()
  const query = useQuery(cognitionQueries.why(platform, record.recordId))
  const feedback = useMutation(cognitionMutations.feedback(platform))
  const [openedAt] = useState(Date.now)
  const [highlight, setHighlight] = useState<string | undefined>(undefined)
  const [tab, setTab] = useState<'report' | 'timeline'>('report')
  const [submitted, setSubmitted] = useState<{ verdict: Verdict; at: number } | undefined>(undefined)
  const [failure, setFailure] = useState<string | undefined>(undefined)
  const report = query.data

  const subject: AuditSubject = {
    alertId: record.alertId,
    symbol: record.symbol,
    triggeredAt: record.triggeredAt,
    openedAt,
    briefEvidenceIds: record.brief?.evidence.map((item) => item.nodeId) ?? [],
  }
  // Events are sent apart from any component, so one sent as the report closes still goes out.
  const send = (eventType: KpiEvent['eventType'], extra: Record<string, unknown>, latencyMs?: number): void => {
    void client
      .getMutationCache()
      .build(client, cognitionMutations.kpiEvent(platform))
      .execute({
        eventType,
        alertId: record.alertId,
        symbol: record.symbol,
        latencyMs,
        clientTs: Date.now(),
        extra: { ...auditExtraOf(subject, report), ...extra },
      })
  }
  const viewed = useEffectEvent(() => {
    send('alert_view', { interaction: 'DRAWER_OPEN', hasVerdict: false })
  })
  const closed = useEffectEvent(() => {
    send('alert_view_duration', { interaction: 'DRAWER_CLOSE' }, Date.now() - openedAt)
  })
  // Viewed once the report is there (its audit fields filled), not before.
  useEffect(() => {
    if (report !== undefined) viewed()
  }, [report])
  // Closed when the report really goes away. The close is sent a tick later and a remount of the same
  // report cancels it, so React mounting an effect twice (StrictMode, a hidden-then-shown tree) is not
  // counted as a close and a new view.
  const pendingClose = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  useEffect(() => {
    clearTimeout(pendingClose.current)
    return () => {
      pendingClose.current = setTimeout(() => {
        closed()
      }, 0)
    }
  }, [])

  const locate = (node: EvidenceNode): void => {
    const location = marketLocationOf(node, record.symbol)
    if (location === undefined) return
    send('evidence_drilldown', { nodeId: node.nodeId, nodeType: node.nodeType, provenance: node.provenance })
    void navigate({
      to: '/market',
      search: {
        symbol: location.symbol,
        at: location.at,
        alertId: record.alertId,
        evidenceNodeId: node.nodeId,
        evidenceNodeType: node.nodeType,
      },
    })
  }
  const submit = (verdict: Verdict, rationale: string): void => {
    setFailure(undefined)
    send('alert_action', { verdict, hasRationale: rationale.trim() !== '' }, Date.now() - openedAt)
    feedback.mutate(feedbackBodyOf(subject, verdict, rationale, Date.now()), {
      onSuccess: () => {
        setSubmitted({ verdict, at: Date.now() })
      },
      onError: (error) => {
        setFailure(isAccessDenied(error) ? '当前账号无权提交反馈' : '反馈提交失败，请稍后重试')
      },
    })
  }
  const followUp = (nodes: readonly EvidenceNode[], trace: string | undefined): void => {
    const ids = byRelevance(nodes).map((node) => node.nodeId)
    const symbol = record.symbol ?? '未知交易对'
    launch?.({
      kind: 'ALERT',
      symbol: record.symbol,
      alertId: record.alertId,
      alertRecordId: record.recordId,
      at: record.triggeredAt,
      evidenceNodeIds: ids,
      sourceRoute: '/alerts',
      label: `来自智能追因 · ${symbol}${trace === undefined ? '' : ` · 关联 ${trace}`}`,
      initialMessage:
        `请基于预警 ${record.alertId} 的智能追因结果继续深度诊断。当前关联 ID：${trace ?? '未提供'}；` +
        `证据节点：${ids.length === 0 ? '无可用证据节点' : ids.join('、')}。` +
        '请先复核这些证据的时效性与一致性，再给出只读的风险判断和下一步验证建议。',
    })
  }

  const header = (
    <header className="flex flex-col gap-1.5">
      <p className="flex flex-wrap items-center gap-2 text-sm">
        <span className="font-semibold text-text-1">{alertTypeText(record.type)}</span>
        {record.symbol !== undefined && <span className="text-text-2">{record.symbol}</span>}
        {record.triggeredAt !== undefined && (
          <time className="text-xs text-text-3" title={utcTime(record.triggeredAt)}>
            {localTime(record.triggeredAt)}
          </time>
        )}
      </p>
      <p className="text-sm text-text-2">「{record.message}」</p>
      {record.brief !== undefined && (
        <div className="flex flex-col gap-1 rounded-control bg-ink-2 p-2.5 text-sm">
          <p className="flex items-center gap-2">
            <span className="font-semibold text-text-1">自动简报</span>
            {record.brief.advisoryOnly && <Tag tone="info">只读建议</Tag>}
          </p>
          {record.brief.summary !== undefined && <p className="text-text-1">{record.brief.summary}</p>}
          {record.brief.grounded === false && (
            <p className="text-warning-fg">项目证据不可用：{missingEvidenceText(record.brief.dataMissingReason)}</p>
          )}
          {record.brief.hitRate !== undefined && (
            <p className="text-xs text-text-2">
              历史命中率 {`${(record.brief.hitRate.winRate * 100).toFixed(1)}%`}
              {' · '}30 分钟方向对齐收益 {`${(record.brief.hitRate.avgReturn30m * 100).toFixed(2)}%`}
            </p>
          )}
          <p
            className={
              record.brief.hitRateStatus === 'UNAVAILABLE' || record.brief.hitRateStatus === 'UNKNOWN'
                ? 'text-xs text-warning-fg'
                : 'text-xs text-text-3'
            }
          >
            {historicalHitRateText(record.brief.hitRateStatus)}
          </p>
          {record.brief.evidence
            .filter((item) => item.normalized)
            .map((item) => (
              <p key={item.nodeId} className="text-xs text-warning-fg">
                来源标记已规范化：{item.originalProvenance ?? 'UNKNOWN'} → {item.provenance}
              </p>
            ))}
        </div>
      )}
    </header>
  )

  if (query.isError) {
    return (
      <div className="flex flex-col gap-4">
        {header}
        <ErrorState title="追因报告暂不可用" onRetry={() => void query.refetch()} retrying={query.isFetching}>
          {isAccessDenied(query.error) ? '当前账号无权查看这条预警的追因。' : '认知服务没有给出报告，可稍后重试。'}
        </ErrorState>
      </div>
    )
  }
  if (report === undefined) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        {header}
        <p className="text-sm text-text-3">正在构建证据图并生成追因报告…</p>
      </div>
    )
  }

  const known = new Set(report.nodes.map((node) => node.nodeId))
  const summary = collectionSummary(report.collection)
  const groups = [
    ...EVIDENCE_CHANNELS.map((channel) => ({
      key: channel,
      title: nodeTypeText(channel),
      status: collectionText(report.collection[channel]),
      nodes: byRelevance(report.nodes.filter((node) => node.nodeType === channel)),
    })),
    {
      key: 'OTHER',
      title: '其他证据',
      status: undefined,
      nodes: byRelevance(
        report.nodes.filter((node) => !(EVIDENCE_CHANNELS as readonly string[]).includes(node.nodeType)),
      ),
    },
  ].filter((group) => group.key !== 'OTHER' || group.nodes.length > 0)

  return (
    <article aria-label={`预警 ${record.alertId} 的追因报告`} className="flex flex-col gap-5 wrap-anywhere">
      {header}
      <section aria-label="结论" className="flex flex-col gap-2">
        <h3 className="text-sm font-semibold text-text-1">结论</h3>
        <p className="text-sm leading-relaxed text-text-1">
          {narrativeOf(report.summary, known).map((part, index) =>
            part.kind === 'text' ? (
              // The narrative is split once and never reordered.
              <span key={`text-${String(index)}`}>{part.text}</span>
            ) : part.known ? (
              <button
                key={`cite-${String(index)}`}
                type="button"
                className="mx-0.5 rounded-control bg-brand/10 px-1 font-mono text-xs text-text-1 underline decoration-brand underline-offset-2 hover:bg-brand/20"
                onClick={() => {
                  setTab('report')
                  setHighlight(part.nodeId)
                  scrollToEvidence(part.nodeId)
                }}
                onMouseEnter={() => {
                  setHighlight(part.nodeId)
                }}
                onFocus={() => {
                  setHighlight(part.nodeId)
                }}
              >
                [{part.nodeId}]
              </button>
            ) : (
              <span
                key={`cite-${String(index)}`}
                aria-label={`证据 ${part.nodeId} 当前不可用`}
                className="mx-0.5 rounded-control bg-ink-2 px-1 font-mono text-xs text-text-3"
              >
                [{part.nodeId}]
              </span>
            ),
          )}
        </p>
      </section>
      <Claims title="支持" claims={report.drivers} empty="本次没有给出支持理由。" />
      <Claims title="反证" claims={report.counterEvidence} empty="本次没有给出反证。" />
      <section aria-label="相似案例" className="flex flex-col gap-2">
        <h3 className="text-sm font-semibold text-text-1">相似案例</h3>
        {report.analogies.length === 0 ? (
          <p className="text-sm text-text-3">本次没有给出相似案例。</p>
        ) : (
          <ul className="flex flex-col gap-1 text-sm">
            {report.analogies.map((analogy) => (
              <li key={analogy.caseId}>
                <span className="font-mono text-text-1">{analogy.caseId}</span>
                <span className="text-text-2">
                  {' · '}
                  {analogy.similarity === undefined
                    ? '相似度未知'
                    : `L2 距离映射分数 ${analogy.similarity.toFixed(4)}（不是胜率）`}
                  {' · '}事后 30 分钟 {caseOutcomeText(analogy.outcome)}
                </span>
              </li>
            ))}
          </ul>
        )}
      </section>

      <div className="flex gap-4 border-b border-rule">
        {(['report', 'timeline'] as const).map((view) => (
          <button
            key={view}
            type="button"
            aria-pressed={tab === view}
            onClick={() => {
              setTab(view)
            }}
            className="border-b-2 border-transparent py-2 text-sm text-text-2 aria-pressed:border-brand aria-pressed:font-medium aria-pressed:text-text-1"
          >
            {view === 'report' ? '证据' : '证据业务时间'}
          </button>
        ))}
      </div>

      {tab === 'report' ? (
        <section aria-label="证据" className="flex flex-col gap-4">
          <div className="flex flex-col gap-1 text-sm">
            <p className={summary.missing > 0 ? 'text-warning-fg' : 'text-text-2'}>{summary.text}</p>
            <p className="text-xs text-text-3">仅表示本次查询状态，不代表证据质量或结论已获验证。</p>
          </div>
          {groups.map((group) => (
            <div key={group.key} className="flex flex-col gap-2">
              <h4 className="flex flex-wrap items-center gap-2 text-xs font-medium text-text-2">
                {group.title}
                {group.status !== undefined && <span className="font-normal text-text-3">{group.status}</span>}
              </h4>
              {group.nodes.map((node) => (
                <EvidenceCard
                  key={node.nodeId}
                  node={node}
                  highlighted={highlight === node.nodeId}
                  location={marketLocationOf(node, record.symbol)}
                  onLocate={locate}
                />
              ))}
            </div>
          ))}
        </section>
      ) : (
        <section aria-label="证据业务时间" className="flex flex-col gap-2">
          <ol className="flex flex-col gap-2">
            {byBusinessTime(report.nodes).map(({ node, time }) => (
              <li key={node.nodeId} className="flex flex-col gap-0.5 rounded-control border border-rule p-2.5 text-sm">
                <button
                  type="button"
                  className="text-left"
                  onClick={() => {
                    setTab('report')
                    setHighlight(node.nodeId)
                  }}
                >
                  <span className="text-xs text-text-3">
                    {nodeTypeText(node.nodeType)} · <span className="font-mono">{node.nodeId}</span>
                    {node.relevance !== undefined && ` · 节点重要程度 ${(node.relevance * 100).toFixed(0)}%`}
                  </span>
                  <span className="block text-text-1">{evidenceLineOf(node)}</span>
                  <span className="block text-xs text-text-3">
                    {time === undefined
                      ? '业务时间未知'
                      : `${time.label}（本地）：${localTime(time.start)}${time.end === time.start ? '' : ` 至 ${localTime(time.end)}`}`}
                  </span>
                </button>
              </li>
            ))}
          </ol>
        </section>
      )}

      <section aria-label="继续验证" className="flex flex-col gap-2">
        <h3 className="text-sm font-semibold text-text-1">继续验证这条推理链</h3>
        <p className="text-sm text-text-2">
          携带 {report.nodes.length} 个证据节点到研判（以文本形式附在问题里），问题只放进输入框，不会自动发送。
        </p>
        <Button size="sm" className="self-start" onClick={() => followUp(report.nodes, report.correlationId)}>
          携带证据继续研判
        </Button>
      </section>
      <Audit report={report} />
      <section aria-label="反馈" className="flex flex-col gap-2 border-t border-rule pt-4">
        <FeedbackForm pending={feedback.isPending} submitted={submitted} failure={failure} onSubmit={submit} />
      </section>
    </article>
  )
}

export interface AlertWhyProps {
  platform: Platform
  recordId: number
  /** The row as the list has it, used while the full record is read. */
  snapshot: AlertRecord | undefined
}

/** The report on the alert with `recordId`, once the alert itself is known. */
export function AlertWhy({ platform, recordId, snapshot }: AlertWhyProps): React.JSX.Element {
  const read = useQuery(alertQueries.record(platform, recordId))
  const record = read.data ?? snapshot
  if (record === undefined) {
    return read.isError ? (
      <Notice tone="warning">这条预警读取失败，无法追因。</Notice>
    ) : (
      <p className="text-sm text-text-3">读取中…</p>
    )
  }
  return <WhyReport platform={platform} record={record} />
}
