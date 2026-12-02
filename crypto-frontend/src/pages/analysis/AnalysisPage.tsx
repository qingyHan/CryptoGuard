import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { QuestionIcon } from '@phosphor-icons/react/dist/csr/Question'
import { SirenIcon } from '@phosphor-icons/react/dist/csr/Siren'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useQuery } from '@tanstack/react-query'
import { lazy, Suspense, useState, type ReactNode } from 'react'

import { analysisQueries, MAX_CORRELATION_SYMBOLS, SIGNAL_TIMEFRAMES } from '@/domains/analysis'
import { CopilotLaunchButton } from '@/domains/cognition'
import { COINS, marketQueries } from '@/domains/market'
import { monitorQueries, type HealthTone } from '@/domains/monitor'
import { hasAnyRole, sessionQueries } from '@/domains/session'
import { viewOf } from '@/shared/lib/errors'
import { useSeen } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'
import { PageHeader, Panel, ReadPanel, SegmentedControl, Select } from '@/shared/ui'

import { conclusionOf, type Criterion } from './conclusion'
import { ConfluenceView } from './ConfluencePanel'
import { DriftView, GovernanceView, OutcomesView, SignalTimelineView } from './ModelPanel'
import { RiskDecisionView } from './RiskPanel'
import { TechnicalView } from './TechnicalPanel'

// Sections below the fold that the reader opens: their code and their reads wait until then.
const ContextSection = lazy(() => import('./ContextSection').then((module) => ({ default: module.ContextSection })))
const QualitySection = lazy(() => import('./QualitySection').then((module) => ({ default: module.QualitySection })))
const AttributionSection = lazy(() =>
  import('./AttributionSection').then((module) => ({ default: module.AttributionSection })),
)

/** The timeframes the backend's model and confluence serve; the first is the default. */
const ANALYSIS_TIMEFRAMES = SIGNAL_TIMEFRAMES

/** What the address says, as text; the page reads and checks it. */
export interface AnalysisAddress {
  symbol?: string | undefined
  tf?: string | undefined
  /** Pairs to compare, comma-separated. */
  compare?: string | undefined
  /** A backtest run to attribute. */
  run?: string | undefined
}

const TONE_CLASS: Readonly<Record<HealthTone, { text: string; fill: string }>> = {
  ok: { text: 'text-consensus-fg', fill: 'bg-consensus' },
  warning: { text: 'text-warning-fg', fill: 'bg-warning' },
  critical: { text: 'text-critical-fg', fill: 'bg-critical' },
  unknown: { text: 'text-text-3', fill: 'bg-text-3' },
}

const ICON: Readonly<Record<HealthTone, typeof CheckCircleIcon>> = {
  ok: CheckCircleIcon,
  warning: WarningIcon,
  critical: SirenIcon,
  unknown: QuestionIcon,
}

const ANCHOR: Readonly<Record<Criterion['id'], string>> = {
  confluence: '#analysis-confluence',
  risk: '#analysis-risk',
  model: '#analysis-model',
  data: '#analysis-data',
}

/** The four criteria in a sentence each, each linking to where it is shown in full. */
function ConclusionBand({ criteria }: { criteria: readonly Criterion[] }): React.JSX.Element {
  return (
    <ul aria-label="结论" className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
      {criteria.map((criterion) => {
        const Icon = ICON[criterion.tone]
        return (
          <li key={criterion.id}>
            <a
              href={ANCHOR[criterion.id]}
              aria-label={`${criterion.label}：${criterion.state}，${criterion.figure}`}
              className="group flex h-full gap-3 rounded-panel bg-ink-1 px-4 py-3 shadow-panel"
            >
              <span aria-hidden="true" className={`w-1 shrink-0 rounded-full ${TONE_CLASS[criterion.tone].fill}`} />
              <span className="flex min-w-0 flex-col">
                <span className="text-xs text-text-3">{criterion.label}</span>
                <span
                  className={`flex items-center gap-1.5 text-md font-semibold ${TONE_CLASS[criterion.tone].text} group-hover:underline`}
                >
                  <Icon size={16} weight="fill" aria-hidden="true" />
                  {criterion.state}
                </span>
                <span className="text-xs text-text-2 tabular">{criterion.figure}</span>
              </span>
            </a>
          </li>
        )
      })}
    </ul>
  )
}

/** A section the reader opens; its content (and its reads) start only once opened. */
function Expandable({
  title,
  note,
  initiallyOpen,
  children,
}: {
  title: string
  note: string
  initiallyOpen: boolean
  children: ReactNode
}): React.JSX.Element {
  const [open, setOpen] = useState(initiallyOpen)
  return (
    <details
      open={open}
      onToggle={(event) => {
        setOpen(event.currentTarget.open)
      }}
      className="rounded-panel bg-ink-1 shadow-panel"
    >
      <summary className="flex cursor-pointer flex-wrap items-baseline gap-x-3 px-5 py-4">
        <span className="text-md font-semibold text-text-1">{title}</span>
        <span className="text-xs text-text-3">{note}</span>
      </summary>
      {open && (
        <div className="px-5 pb-5">
          <Suspense fallback={<p className="text-sm text-text-3">正在加载…</p>}>{children}</Suspense>
        </div>
      )}
    </details>
  )
}

/** The pairs named in the address, known ones only, each once. */
function pairsOf(text: string | undefined): string[] {
  const named = (text ?? '').split(',').map((part) => part.trim().toUpperCase())
  return [...new Set(named.filter((part) => /^[A-Z0-9]{2,15}-[A-Z0-9]{2,10}$/.test(part)))]
}

export interface AnalysisPageProps {
  platform: Platform
  address: AnalysisAddress
  onAddress: (next: AnalysisAddress) => void
}

/** What a read brings for the conclusion: nothing when its latest attempt failed. */
const current = <T,>(read: { data: T | undefined; isError: boolean }): T | undefined =>
  read.isError ? undefined : read.data

/**
 * Deep analysis of one pair: do the timeframes, the model and risk agree, and can the data be trusted.
 * The conclusion comes first; risk is the main panel. Every panel reads, fails and is retried on its
 * own; panels below the fold read when the reader gets near them, sections when opened.
 */
export function AnalysisPage({ platform, address, onAddress }: AnalysisPageProps): React.JSX.Element {
  const symbol = pairsOf(address.symbol)[0] ?? 'BTC-USDT'
  const timeframe = ANALYSIS_TIMEFRAMES.find((each) => each === address.tf) ?? '1m'
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const profile = useQuery(sessionQueries.me(platform))
  const operator = hasAnyRole(profile.data?.roles ?? [], ['ROLE_ADMIN', 'ROLE_OPS'])
  const followed = watchlist.data?.selected ?? COINS.map((coin) => coin.symbol)
  const choices = [...new Set([symbol, ...followed])]
  const compare = address.compare === undefined ? [symbol] : pairsOf(address.compare)
  const correlated = choices.slice(0, MAX_CORRELATION_SYMBOLS)
  const set = (next: Partial<AnalysisAddress>): void => {
    onAddress({ ...address, ...next })
  }

  const report = useQuery(analysisQueries.report(platform, symbol))
  const confluence = useQuery(analysisQueries.confluence(platform, symbol))
  const risk = useQuery(analysisQueries.riskDecision(platform, symbol))
  const timeline = useQuery(analysisQueries.timeline(platform, symbol, timeframe))
  const governance = useQuery(analysisQueries.governance(platform, symbol))
  const incident = useQuery(monitorQueries.incident(platform))
  const quality = useQuery(monitorQueries.quality(platform))
  const sources = useQuery(monitorQueries.sources(platform))
  const [watchModel, modelSeen] = useSeen()
  const drift = useQuery({ ...analysisQueries.drift(platform, symbol), enabled: modelSeen })
  const outcomes = useQuery({ ...analysisQueries.outcomes(platform, symbol), enabled: modelSeen })

  // A criterion whose latest read failed or was refused is unknown: an earlier answer may no longer
  // hold, and one the account may not read is not shown at all.
  const criteria = conclusionOf({
    confluence: current(confluence),
    risk: current(risk),
    governance: current(governance),
    incident: current(incident),
    quality: current(quality),
    sources: current(sources),
  })

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="深度分析"
        actions={
          <>
            <label className="flex items-center gap-2 text-sm text-text-2">
              交易对
              <Select
                value={symbol}
                onChange={(event) => {
                  set({ symbol: event.target.value })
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
              label="分析周期"
              name="analysis-timeframe"
              value={timeframe}
              options={ANALYSIS_TIMEFRAMES.map((each) => ({ value: each, label: each }))}
              onChange={(value) => {
                set({ tf: value })
              }}
            />
            <CopilotLaunchButton
              input={{
                kind: 'ANALYSIS',
                symbol,
                sourceRoute: '/analysis',
                label: `来自深度分析 · ${symbol}`,
                initialMessage: '请复核当前技术指标、模型信号、数据质量和市场上下文，给出证据约束的只读研判。',
              }}
            />
          </>
        }
      />
      <ConclusionBand criteria={criteria} />
      <div className="grid grid-cols-1 gap-6 xl:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
        <ReadPanel
          id="analysis-risk"
          title="实时风控决策"
          primary
          read={risk}
          shouldKeepStaleData={false}
          subject="风控决策"
        >
          {(data) => <RiskDecisionView risk={data} />}
        </ReadPanel>
        <ReadPanel
          id="analysis-confluence"
          title="多周期共振"
          question="1m · 5m · 15m · 1h"
          read={confluence}
          subject="多周期共振"
        >
          {(data) => <ConfluenceView confluence={data} />}
        </ReadPanel>
      </div>
      <ReadPanel id="analysis-technical" title="技术面" read={report} subject="综合报告">
        {(data) => <TechnicalView report={data} />}
      </ReadPanel>
      <div id="analysis-model" ref={watchModel} className="grid scroll-mt-24 grid-cols-1 gap-6 xl:grid-cols-2">
        <ReadPanel
          id="analysis-signals"
          title="模型信号"
          question={`周期 ${timeframe}`}
          read={timeline}
          subject="模型信号"
        >
          {(data) => <SignalTimelineView timeline={data} />}
        </ReadPanel>
        <ReadPanel id="analysis-governance" title="模型治理决策" read={governance} subject="治理决策">
          {(data) => <GovernanceView governance={data} />}
        </ReadPanel>
        <ReadPanel id="analysis-outcomes" title="信号后验" read={outcomes} subject="信号后验">
          {(data) => <OutcomesView outcomes={data} />}
        </ReadPanel>
        <ReadPanel id="analysis-drift" title="特征漂移" read={drift} subject="特征漂移">
          {(data) => <DriftView drift={data} />}
        </ReadPanel>
      </div>
      <div id="analysis-data" className="scroll-mt-24">
        <Panel title="数据可信度" question="与外壳状态中心同一组读数">
          <p className="text-sm text-text-2">
            {criteria.find((criterion) => criterion.id === 'data')?.figure}
            。数据管道与行情源的明细见运行总览与状态中心。
          </p>
        </Panel>
      </div>
      <Expandable title="市场上下文" note="相关性 · 链上流向 · 多币种对比 · 异常检测" initiallyOpen={false}>
        <div className="flex flex-col gap-4">
          <fieldset className="m-0 flex flex-wrap items-center gap-2 border-0 p-0">
            <legend className="mb-1.5 text-sm text-text-2">对比的交易对（最多 4 个）</legend>
            {choices.map((choice) => {
              const chosen = compare.includes(choice)
              return (
                <label key={choice} className="flex items-center gap-1.5 text-sm text-text-2">
                  <input
                    type="checkbox"
                    checked={chosen}
                    disabled={!chosen && compare.length >= 4}
                    onChange={() => {
                      const next = chosen ? compare.filter((each) => each !== choice) : [...compare, choice]
                      set({ compare: next.join(',') })
                    }}
                  />
                  {choice}
                </label>
              )
            })}
          </fieldset>
          <ContextSection
            platform={platform}
            symbol={symbol}
            correlated={correlated}
            compare={compare}
            report={viewOf(report).data}
          />
        </div>
      </Expandable>
      {operator && (
        <Expandable title="决策质量" note="仅 ADMIN / OPS · 来源 × 指标" initiallyOpen={false}>
          <QualitySection platform={platform} symbol={symbol} timeframe={timeframe} />
        </Expandable>
      )}
      <Expandable title="回测归因" note="Run ID 写入地址，可直接分享" initiallyOpen={address.run !== undefined}>
        <AttributionSection
          platform={platform}
          runId={address.run}
          onRun={(run) => {
            set({ run })
          }}
        />
      </Expandable>
    </div>
  )
}
