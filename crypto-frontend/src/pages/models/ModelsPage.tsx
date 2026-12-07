import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { CopyIcon } from '@phosphor-icons/react/dist/csr/Copy'
import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'

import {
  analysisQueries,
  GATE_STATUS_TEXT,
  GATE_TONE,
  GOVERNANCE_TEXT,
  GOVERNANCE_WINDOWS,
  reasonText,
  RECOMMENDATION_TEXT,
  REGISTRY_ACTION_TEXT,
  registryActionOf,
  type Governance,
  type RegistryAction,
  type Scorecard,
  type ScoreRow,
  type TransitionResult,
} from '@/domains/analysis'
import { COINS, marketQueries } from '@/domains/market'
import { hasAnyRole, sessionQueries } from '@/domains/session'
import { formatNumber, formatSigned } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import {
  Button,
  IconButton,
  KeyValueList,
  Notice,
  PageHeader,
  ReadPanel,
  ScrollArea,
  SegmentedControl,
  Select,
  Tag,
} from '@/shared/ui'

import { TransitionDialog, type Transition } from './TransitionDialog'

const UNKNOWN = '未提供'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})
const timeText = (at: number | undefined): string => (at === undefined ? '时间未知' : TIME.format(at))
const shareText = (value: number | undefined, digits = 1): string =>
  value === undefined ? UNKNOWN : `${formatNumber(value * 100, digits)}%`
const bpsText = (value: number | undefined): string => (value === undefined ? UNKNOWN : `${formatSigned(value)} bps`)
const flagText = (value: boolean | undefined, yes: string, no: string): string =>
  value === undefined ? UNKNOWN : value ? yes : no
const named = (table: Readonly<Record<string, string>>, value: string | undefined): string =>
  value === undefined ? UNKNOWN : (table[value] ?? value)

/** A long hash shortened for the eye: its first 10 and last 4 characters. */
const shortHash = (hash: string): string => (hash.length > 14 ? `${hash.slice(0, 10)}…${hash.slice(-4)}` : hash)

function CurrentState({ governance }: { governance: Governance }): React.JSX.Element {
  const { decision } = governance
  const roles = [
    { label: '冠军（champion）', role: governance.champion },
    { label: '挑战者（challenger）', role: governance.challenger },
  ]
  return (
    <div className="flex flex-col gap-4">
      <div className="grid gap-3 md:grid-cols-2">
        {roles.map(({ label, role }) => (
          <section key={label} aria-label={label} className="flex flex-col gap-1 rounded-control bg-ink-2 px-4 py-3">
            <p className="flex items-center justify-between text-xs text-text-3">
              {label}
              {role?.active === true && (
                <span className="flex items-center gap-1 text-consensus-fg">
                  <CheckCircleIcon size={14} weight="fill" aria-hidden="true" />
                  生效中
                </span>
              )}
            </p>
            <p className="text-md font-semibold text-text-1">{role?.model ?? UNKNOWN}</p>
            <p className="text-xs break-all text-text-2">
              版本 {role?.version ?? UNKNOWN} · 训练窗口 {role?.trainingWindow ?? UNKNOWN}
            </p>
            <p className="text-xs text-text-2 tabular">流量 {shareText(role?.traffic, 0)}</p>
          </section>
        ))}
      </div>
      <p className="text-sm text-text-2">挑战者流量比例 {shareText(governance.canaryRatio, 0)}</p>
      <section aria-label="治理决策" className="flex flex-col gap-2">
        <p className="flex flex-wrap items-center gap-2">
          <Tag
            tone={
              decision.status === 'ROLLBACK_TO_CHAMPION' || decision.status === 'MANUAL_REVIEW' ? 'warning' : 'neutral'
            }
          >
            {named(GOVERNANCE_TEXT, decision.status)}
          </Tag>
          <span className="text-sm text-text-2">动作 {decision.action ?? UNKNOWN}</span>
        </p>
        <KeyValueList
          items={[
            { key: '建议回滚', value: flagText(decision.rollbackRecommended, '是', '否') },
            { key: '需人工复核', value: flagText(decision.manualReviewRequired, '是', '否') },
            { key: '可自动决策', value: flagText(decision.automatedDecisionReady, '是', '否') },
            { key: '挑战者达标', value: flagText(decision.challengerEligible, '是', '否') },
            { key: '允许切换', value: flagText(decision.switchAllowed, '是', '否') },
          ]}
        />
        {decision.reasons.length > 0 && (
          <ul className="flex flex-wrap gap-1.5">
            {decision.reasons.map((reason) => (
              <li key={reason}>
                <Tag>{reasonText(reason)}</Tag>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  )
}

const GATE_HISTORY_TEXT: Readonly<Record<Governance['historyStatus'], string | undefined>> = {
  AVAILABLE: undefined,
  PARTIAL: '门控变更历史仅部分可读取',
  EMPTY: '暂无门控变更记录',
  UNAVAILABLE: '门控变更历史暂不可用',
  NOT_APPLICABLE: '当前没有适用的门控变更历史',
  UNREPORTED: '门控变更历史的读取状态未提供',
}

function GateView({ governance }: { governance: Governance }): React.JSX.Element {
  const { gate } = governance
  const historyText = GATE_HISTORY_TEXT[governance.historyStatus]
  return (
    <div className="flex flex-col gap-4">
      <p className="flex flex-wrap items-center gap-2">
        <Tag tone={gate.status === undefined ? 'neutral' : (GATE_TONE[gate.status] ?? 'neutral')}>
          {named(GATE_STATUS_TEXT, gate.status)}
        </Tag>
        <span className="text-sm text-text-2">
          推荐 {named(RECOMMENDATION_TEXT, gate.recommendation)} · 选中 {gate.selectedModel ?? UNKNOWN}
        </span>
      </p>
      <p className="text-xs text-text-2 tabular">
        样本 {gate.sampleCount ?? UNKNOWN} · 命中率 {shareText(gate.hitRate, 2)} · 方向对齐收益{' '}
        {bpsText(gate.avgAlignedReturnBps)}
      </p>
      {historyText !== undefined && <p className="text-xs text-text-2">{historyText}</p>}
      {governance.history.length > 0 && (
        <ol aria-label="门控变更历史" className="flex flex-col gap-2 border-l border-rule pl-4">
          {governance.history.map((change, index) => (
            <li key={`${String(change.updatedAt)}-${String(index)}`} className="flex flex-col text-xs">
              <span className="text-text-3">{timeText(change.updatedAt)}</span>
              <span className="text-text-1">
                {change.change ?? '变更'} · {named(GATE_STATUS_TEXT, change.status)} · 选中{' '}
                {change.selectedModel ?? UNKNOWN}
              </span>
            </li>
          ))}
        </ol>
      )}
    </div>
  )
}

type SortKey = 'hitRate' | 'avgAlignedReturnBps'

function ScoreTable({ title, rows }: { title: string; rows: readonly ScoreRow[] }): React.JSX.Element {
  const [sort, setSort] = useState<SortKey | undefined>(undefined)
  const sorted = sort === undefined ? rows : rows.toSorted((a, b) => (b[sort] ?? -Infinity) - (a[sort] ?? -Infinity))
  const header = (key: SortKey, label: string): React.JSX.Element => (
    <th scope="col" aria-sort={sort === key ? 'descending' : 'none'} className="py-1 text-right font-normal">
      <button
        type="button"
        onClick={() => {
          setSort(sort === key ? undefined : key)
        }}
        className="underline decoration-dotted underline-offset-2 hover:text-text-1"
      >
        {label}
      </button>
    </th>
  )
  return (
    <ScrollArea label={title} className="overflow-x-auto">
      <table className="w-full text-xs tabular [&_th]:whitespace-nowrap">
        <caption className="pb-1 text-left text-sm font-medium text-text-1">{title}</caption>
        <thead className="text-left text-text-3">
          <tr>
            <th scope="col" className="py-1 font-normal">
              模型
            </th>
            <th scope="col" className="py-1 text-right font-normal">
              窗口
            </th>
            <th scope="col" className="py-1 text-right font-normal">
              样本
            </th>
            {header('hitRate', '命中率')}
            {header('avgAlignedReturnBps', '对齐收益')}
            <th scope="col" className="py-1 text-right font-normal">
              MAE
            </th>
            <th scope="col" className="py-1 pl-4 font-normal">
              最近评估
            </th>
          </tr>
        </thead>
        <tbody>
          {sorted.length === 0 ? (
            <tr>
              <td colSpan={7} className="py-2 text-text-3">
                暂无评分
              </td>
            </tr>
          ) : (
            sorted.map((row, index) => (
              <tr key={`${row.model}-${String(row.horizonMinutes)}-${String(index)}`} className="border-t border-rule">
                <th scope="row" className="py-1 text-left font-medium text-text-1">
                  {row.model}
                </th>
                <td className="py-1 text-right">
                  {row.horizonMinutes === undefined ? UNKNOWN : `${String(row.horizonMinutes)}m`}
                </td>
                <td className="py-1 text-right">{row.sampleCount ?? UNKNOWN}</td>
                <td className="py-1 text-right">{shareText(row.hitRate, 2)}</td>
                <td className="py-1 text-right">{bpsText(row.avgAlignedReturnBps)}</td>
                <td className="py-1 text-right">
                  {row.avgMaeBps === undefined ? UNKNOWN : `${formatNumber(row.avgMaeBps)} bps`}
                </td>
                <td className="py-1 pl-4">{timeText(row.latestAt)}</td>
              </tr>
            ))
          )}
        </tbody>
      </table>
    </ScrollArea>
  )
}

function ScorecardView({ scorecard }: { scorecard: Scorecard }): React.JSX.Element {
  const { recommendation } = scorecard
  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-text-2">
        评分卡推荐 {named(RECOMMENDATION_TEXT, recommendation.status)}
        {recommendation.model !== undefined && ` · ${recommendation.model}`}
        {recommendation.reason !== undefined && ` · ${recommendation.reason}`}
      </p>
      <ScoreTable title="线上生效评分卡" rows={scorecard.active} />
      <ScoreTable title="模型对比评分卡" rows={scorecard.compared} />
    </div>
  )
}

function HashCell({ hash }: { hash: string | undefined }): React.JSX.Element {
  const [copy, setCopy] = useState<'idle' | 'copied' | 'failed'>('idle')
  if (hash === undefined) return <span>{UNKNOWN}</span>
  const copyHash = async (): Promise<void> => {
    try {
      await navigator.clipboard.writeText(hash)
      setCopy('copied')
    } catch {
      setCopy('failed')
    }
  }
  return (
    <span className="flex items-center gap-1">
      <span className="font-mono" title={hash}>
        {copy === 'failed' ? hash : shortHash(hash)}
      </span>
      <IconButton
        size="sm"
        label="复制 Artifact 哈希"
        onClick={() => {
          void copyHash()
        }}
      >
        <CopyIcon size={14} aria-hidden="true" />
      </IconButton>
      {copy !== 'idle' && (
        <output className="text-text-3">{copy === 'copied' ? '已复制' : '无法自动复制，请手动选择'}</output>
      )}
    </span>
  )
}

function registryAuditSummary({ audits, auditStatus }: Governance['registry']): string {
  const count = audits.length
  const rowCount = `${String(count)} 条审计`
  return {
    AVAILABLE: rowCount,
    EMPTY: rowCount,
    PARTIAL: `已读取 ${rowCount}（仅部分可读取）`,
    UNAVAILABLE: '审计记录暂不可用',
    NOT_APPLICABLE: '当前没有适用的物理审计记录',
    UNREPORTED: count > 0 ? `${rowCount}（读取状态未提供）` : '审计记录的读取状态未提供',
  }[auditStatus]
}

function RegistryView({
  governance,
  operator,
  onAction,
}: {
  governance: Governance
  /** ADMIN or OPS: the reader may change the registry. */
  operator: boolean
  onAction: (transition: Transition) => void
}): React.JSX.Element {
  const { registry } = governance
  if (!registry.reported) return <Notice tone="warning">模型 Registry 暂不可用</Notice>
  return (
    <div className="flex flex-col gap-4">
      <p className="flex flex-wrap items-center gap-2 text-sm">
        <Tag tone={registry.ready === true ? 'ok' : registry.ready === false ? 'warning' : 'neutral'}>
          Registry {registry.status ?? UNKNOWN}
        </Tag>
        <span className="text-text-2">
          {registry.physical === false ? '使用配置兜底（未启用物理 Registry）' : '物理 Registry'} ·{' '}
          {registry.entries.length} 个模型条目 / {registryAuditSummary(registry)}
        </span>
      </p>
      {registry.reasons.length > 0 && (
        <ul className="flex flex-wrap gap-1.5">
          {registry.reasons.map((reason) => (
            <li key={reason}>
              <Tag tone="warning">{reason}</Tag>
            </li>
          ))}
        </ul>
      )}
      <ScrollArea label="模型条目" className="overflow-x-auto">
        <table className="w-full text-xs [&_th]:whitespace-nowrap">
          <caption className="pb-1 text-left text-sm font-medium text-text-1">模型条目</caption>
          <thead className="text-left text-text-3">
            <tr>
              {['角色', '模型', '版本', '特征版本', '训练窗口', '状态', 'Artifact 哈希', '登记人', '晋升时间'].map(
                (label) => (
                  <th key={label} scope="col" className="py-1 pr-3 font-normal">
                    {label}
                  </th>
                ),
              )}
              {operator && (
                <th scope="col" className="py-1 font-normal">
                  操作
                </th>
              )}
            </tr>
          </thead>
          <tbody>
            {registry.entries.map((entry) => {
              const action: RegistryAction | undefined = registryActionOf(entry)
              return (
                <tr key={`${entry.model}-${entry.version}`} className="border-t border-rule align-top">
                  <td className="py-1 pr-3">{entry.role ?? UNKNOWN}</td>
                  <th scope="row" className="py-1 pr-3 text-left font-medium text-text-1">
                    {entry.model}
                  </th>
                  <td className="py-1 pr-3 break-all">{entry.version}</td>
                  <td className="py-1 pr-3">{entry.featureVersion ?? UNKNOWN}</td>
                  <td className="py-1 pr-3 break-all">{entry.trainingWindow ?? UNKNOWN}</td>
                  <td className="py-1 pr-3">{entry.status ?? UNKNOWN}</td>
                  <td className="py-1 pr-3">
                    <HashCell hash={entry.sha256} />
                  </td>
                  <td className="py-1 pr-3">{entry.registeredBy ?? UNKNOWN}</td>
                  <td className="py-1 pr-3">{entry.promotedAt === undefined ? '—' : timeText(entry.promotedAt)}</td>
                  {operator && (
                    <td className="py-1">
                      {action === undefined ? (
                        <span className="text-text-3">—</span>
                      ) : (
                        <Button
                          size="sm"
                          variant="secondary"
                          onClick={() => {
                            onAction({ action, entry })
                          }}
                        >
                          {REGISTRY_ACTION_TEXT[action]}
                        </Button>
                      )}
                    </td>
                  )}
                </tr>
              )
            })}
          </tbody>
        </table>
      </ScrollArea>
      <ScrollArea label="审计记录" className="overflow-x-auto">
        <table className="w-full text-xs [&_th]:whitespace-nowrap">
          <caption className="pb-1 text-left text-sm font-medium text-text-1">审计记录</caption>
          <thead className="text-left text-text-3">
            <tr>
              {['时间', '变更', '模型', '状态', '操作人', '原因'].map((label) => (
                <th key={label} scope="col" className="py-1 pr-3 font-normal">
                  {label}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {registry.audits.map((audit, index) => (
              <tr key={`${String(audit.at)}-${String(index)}`} className="border-t border-rule">
                <td className="py-1 pr-3 tabular">{timeText(audit.at)}</td>
                <td className="py-1 pr-3">{audit.change ?? UNKNOWN}</td>
                <td className="py-1 pr-3 break-all">
                  {audit.model ?? UNKNOWN} {audit.version ?? ''}
                </td>
                <td className="py-1 pr-3">{audit.status ?? UNKNOWN}</td>
                <td className="py-1 pr-3 text-text-1">{audit.operator ?? UNKNOWN}</td>
                <td className="py-1 pr-3">{audit.reason ?? UNKNOWN}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </ScrollArea>
      {!operator && <p className="text-xs text-text-3">审批、晋升与回滚仅 ADMIN / OPS 可用。</p>}
    </div>
  )
}

/** What the address says, as text; the page reads and checks it. */
export interface ModelsAddress {
  symbol?: string | undefined
  hours?: string | undefined
}

export interface ModelsPageProps {
  platform: Platform
  address: ModelsAddress
  onAddress: (next: ModelsAddress) => void
}

const pairOf = (text: string | undefined): string | undefined => {
  const pair = text?.trim().toUpperCase()
  return pair !== undefined && /^[A-Z0-9]{2,15}-[A-Z0-9]{2,10}$/.test(pair) ? pair : undefined
}

/**
 * Model governance: which model is in force, whether it should and may change, the scorecards behind
 * that, and the registry with its audit. ADMIN and OPS may approve, promote and roll back artifacts;
 * each change states what it acts on and why, and the result names the operator the server recorded.
 */
export function ModelsPage({ platform, address, onAddress }: ModelsPageProps): React.JSX.Element {
  const symbol = pairOf(address.symbol) ?? 'BTC-USDT'
  const hours = GOVERNANCE_WINDOWS.find((each) => String(each) === address.hours) ?? 72
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const profile = useQuery(sessionQueries.me(platform))
  const operator = hasAnyRole(profile.data?.roles ?? [], ['ROLE_ADMIN', 'ROLE_OPS'])
  const choices = [...new Set([symbol, ...(watchlist.data?.selected ?? COINS.map((coin) => coin.symbol))])]
  const governance = useQuery(analysisQueries.governanceFull(platform, symbol, hours))
  const scorecard = useQuery(analysisQueries.scorecard(platform, symbol, hours))
  const [transition, setTransition] = useState<Transition | undefined>(undefined)
  const [done, setDone] = useState<{ result: TransitionResult; action: RegistryAction } | undefined>(undefined)

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="模型治理"
        actions={
          <>
            <label className="flex items-center gap-2 text-sm text-text-2">
              交易对
              <Select
                value={symbol}
                onChange={(event) => {
                  onAddress({ ...address, symbol: event.target.value })
                }}
              >
                {choices.map((choice) => (
                  <option key={choice} value={choice}>
                    {choice}
                  </option>
                ))}
              </Select>
            </label>
            <SegmentedControl
              label="评估窗口"
              name="models-window"
              value={String(hours)}
              options={GOVERNANCE_WINDOWS.map((each) => ({ value: String(each), label: `${String(each)}h` }))}
              onChange={(value) => {
                onAddress({ ...address, hours: value })
              }}
            />
          </>
        }
      />
      {done !== undefined && (
        <Notice tone="brand" icon={<CheckCircleIcon size={16} />} title={`已${REGISTRY_ACTION_TEXT[done.action]}`}>
          {done.result.target === undefined
            ? '服务端已执行。'
            : `${done.result.target.model} ${done.result.target.version} 现为 ${done.result.target.status ?? UNKNOWN}。`}
          操作人 {done.result.operator ?? UNKNOWN}（服务端记录）· {timeText(done.result.changedAt)}
          {done.result.retired.length > 0 &&
            ` · 同时退役 ${done.result.retired.map((entry) => `${entry.model} ${entry.version}`).join('、')}`}
        </Notice>
      )}
      <div className="grid grid-cols-1 gap-6 xl:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
        <ReadPanel id="models-current" title="当前状态" primary read={governance} subject="模型治理">
          {(data) => <CurrentState governance={data} />}
        </ReadPanel>
        <ReadPanel id="models-gate" title="门控" read={governance} subject="门控">
          {(data) => <GateView governance={data} />}
        </ReadPanel>
      </div>
      <ReadPanel
        id="models-scorecard"
        title="评分卡"
        question={`近 ${String(hours)} 小时`}
        read={scorecard}
        subject="评分卡"
      >
        {(data) => <ScorecardView scorecard={data} />}
      </ReadPanel>
      <ReadPanel id="models-registry" title="模型 Registry" read={governance} subject="Registry">
        {(data) => <RegistryView governance={data} operator={operator} onAction={setTransition} />}
      </ReadPanel>
      {operator && (
        <TransitionDialog
          platform={platform}
          transition={transition}
          onClose={() => {
            setTransition(undefined)
          }}
          onDone={(result, action) => {
            setTransition(undefined)
            setDone({ result, action })
          }}
        />
      )}
    </div>
  )
}
