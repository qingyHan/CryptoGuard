import { BellIcon } from '@phosphor-icons/react/dist/csr/Bell'
import { DatabaseIcon } from '@phosphor-icons/react/dist/csr/Database'
import { LightningIcon } from '@phosphor-icons/react/dist/csr/Lightning'
import { PlugsConnectedIcon } from '@phosphor-icons/react/dist/csr/PlugsConnected'
import { QueueIcon } from '@phosphor-icons/react/dist/csr/Queue'
import { WarningCircleIcon } from '@phosphor-icons/react/dist/csr/WarningCircle'

import type { AlertBacklog } from '@/domains/alerts'
import { exchangeOf } from '@/domains/market'
import {
  CONNECTION_TEXT,
  connectionStateOf,
  latencyText,
  missingJobs,
  serviceReadings,
  STAGE_TEXT,
  STAGE_TONE,
  type ConnectionState,
  type PipelineLatency,
  type PipelineOverview,
  type SourcesHealth,
} from '@/domains/monitor'
import { useNow } from '@/shared/lib/clock'
import { formatAge, formatNumber } from '@/shared/lib/format'

import { TONE_CLASS } from './tone'
import type { CriterionTone } from './verdict'

interface Station {
  key: string
  name: string
  icon: typeof BellIcon
  tone: CriterionTone
  state: string
  /** Short figures on one line; a figure's longer wording, when it has one, is its hover title. */
  figures: readonly (string | { text: string; title: string })[]
  /** At the end of the figures' line: which exchanges are online, or a fold of what to look at closer. */
  detail?: React.ReactNode
  /** Records per second flowing into the next station, when known. */
  outflow: number | undefined
}

const WORSE: readonly CriterionTone[] = ['ok', 'warning', 'unknown', 'critical']
const worse = (a: CriterionTone, b: CriterionTone): CriterionTone => (WORSE.indexOf(a) >= WORSE.indexOf(b) ? a : b)

const CONNECTION_DOT: Readonly<Record<ConnectionState, string>> = {
  up: 'bg-consensus-fg',
  late: 'bg-warning-fg',
  down: 'bg-critical-fg',
  unknown: 'bg-text-3',
}

const STROKE: Readonly<Record<CriterionTone, string>> = {
  ok: 'stroke-consensus-fg',
  warning: 'stroke-warning-fg',
  critical: 'stroke-critical-fg',
  unknown: 'stroke-text-3',
}

/**
 * A connector between two stations. Data flows while both ends work, faster when more records pass;
 * a stopped or unknown end stops the flow.
 */
function Flow({ tone, rate }: { tone: CriterionTone; rate: number | undefined }): React.JSX.Element {
  const flowing = (tone === 'ok' || tone === 'warning') && rate !== undefined && rate > 0
  // One record a second takes about 3 s to cross; a thousand a second, about half a second.
  const seconds = flowing ? Math.max(0.45, 3.2 - Math.log10(rate + 1) * 0.9) : undefined
  return (
    <svg aria-hidden="true" className="h-3 w-full overflow-visible">
      <line
        x1="0"
        y1="50%"
        x2="100%"
        y2="50%"
        strokeWidth={2}
        strokeLinecap="round"
        strokeDasharray={flowing ? '2 6' : '4 6'}
        className={`${STROKE[tone]} ${flowing ? 'animate-pipeline-flow' : 'opacity-50'}`}
        style={{ animationDuration: seconds === undefined ? undefined : `${String(seconds)}s` }}
      />
    </svg>
  )
}

/** A rate with its unit, one decimal below 10. */
const rate = (value: number | undefined, unit: string): string =>
  value === undefined ? `${unit}未知` : `${formatNumber(value, value < 10 ? 1 : 0)} ${unit}`

/** A station side by side: its mark, then its name and state over one line of figures. */
function StationView({ station }: { station: Station }): React.JSX.Element {
  const { icon: Icon } = station
  const tone = TONE_CLASS[station.tone]
  return (
    <div className="flex min-w-0 items-center gap-3 @5xl:shrink-0">
      <span className={`grid size-10 shrink-0 place-items-center rounded-full ${tone.soft}`}>
        <Icon size={20} weight="duotone" aria-hidden="true" className={tone.text} />
      </span>
      <div className="flex min-w-0 flex-col gap-0.5">
        <p className="flex items-baseline gap-2 whitespace-nowrap">
          <span className="text-sm font-semibold text-text-1">{station.name}</span>
          <span className={`text-xs font-semibold ${tone.text}`}>{station.state}</span>
        </p>
        {/* The second and last line: the figures, then whatever the station adds (the exchanges, a
            fold of what did not run). */}
        <div className="flex flex-wrap items-center gap-x-1.5 text-xs whitespace-nowrap text-text-2 tabular">
          {station.figures.map((figure, index) => {
            const text = typeof figure === 'string' ? figure : figure.text
            return (
              <span key={text} title={typeof figure === 'string' ? undefined : figure.title}>
                {index > 0 && (
                  <span aria-hidden="true" className="mr-1.5 text-text-3">
                    ·
                  </span>
                )}
                {text}
              </span>
            )
          })}
          {station.figures.length > 0 && station.detail !== undefined && (
            <span aria-hidden="true" className="text-text-3">
              ·
            </span>
          )}
          {station.detail}
        </div>
      </div>
    </div>
  )
}

/**
 * What did not run, folded away: a short count on the station, the names on hover or once opened, so a
 * failure does not make the whole pipeline row taller.
 */
function MoreAbout({
  label,
  count,
  children,
}: {
  label: string
  count: number
  children: React.ReactNode
}): React.JSX.Element {
  return (
    <details className="relative">
      {/* A warning mark and the count keep the line short; the words are its name and title. */}
      <summary
        aria-label={label}
        title={label}
        className="flex w-fit list-none items-center gap-0.5 rounded-cell px-0.5 text-critical-fg hover:bg-ink-2 [&::-webkit-details-marker]:hidden"
      >
        <WarningCircleIcon size={14} weight="fill" aria-hidden="true" />
        {count}
      </summary>
      <div className="absolute top-full left-0 z-10 mt-1 w-max max-w-72 rounded-control bg-ink-1 px-3 py-2 whitespace-normal text-text-2 shadow-overlay">
        {children}
      </div>
    </details>
  )
}

export interface PipelineSectionProps {
  pipeline: PipelineOverview | undefined
  pipelineFailed: boolean
  latency: PipelineLatency | undefined
  latencyFailed: boolean
  sources: SourcesHealth | undefined
  backlog: AlertBacklog | undefined
}

/**
 * The data pipeline as it runs: the exchanges feed Kafka, Flink derives from it, ClickHouse stores the
 * results and alerts come out the end. Every station gives the same kind of figure, a rate per second
 * plus how fresh it is, and says when it cannot be read.
 */
export function PipelineSection({
  pipeline,
  pipelineFailed,
  latency,
  latencyFailed,
  sources,
  backlog,
}: PipelineSectionProps): React.JSX.Element {
  const now = useNow()
  const ago = (at: number | undefined, what: string): string =>
    at === undefined ? `${what}时间未知` : `${what} ${formatAge(at, now)}`

  // The collector station reads as the status center does.
  const [collector] = serviceReadings(pipeline, sources, (name) => exchangeOf(name).label)
  const { kafka, flink, clickhouse } = pipeline ?? {}
  const missing = flink === undefined ? [] : missingJobs(flink)
  const unknownStage = pipelineFailed ? '暂不可用' : '状态未知'

  const stations: Station[] = [
    {
      key: 'collect',
      name: '采集',
      icon: PlugsConnectedIcon,
      tone: collector?.tone ?? 'unknown',
      state: collector?.state ?? '状态未知',
      figures: [],
      detail:
        sources === undefined ? undefined : (
          <ul aria-label="交易所" className="flex gap-1">
            {sources.connections.map((connection) => {
              const { label, mark } = exchangeOf(connection.name)
              const state = connectionStateOf(connection, sources)
              return (
                // Compact: the exchange's mark with its state dot; its name and state are the title and
                // what assistive technology reads.
                <li
                  key={connection.name}
                  className="relative grid size-6 place-items-center rounded-control bg-ink-2"
                  title={`${label} · ${CONNECTION_TEXT[state]}${
                    connection.lastSeenAgeMs === undefined
                      ? ''
                      : ` · 心跳 ${formatAge(now - connection.lastSeenAgeMs, now)}`
                  }`}
                >
                  {mark === undefined ? (
                    <span aria-hidden="true" className="text-2xs text-text-2">
                      {label.slice(0, 1)}
                    </span>
                  ) : (
                    <img src={mark} alt="" className="size-4 rounded-cell" />
                  )}
                  <span
                    aria-hidden="true"
                    className={`absolute -right-0.5 -bottom-0.5 size-2 rounded-full ring-2 ring-ink-1 ${CONNECTION_DOT[state]}`}
                  />
                  <span className="sr-only">
                    {label}：{CONNECTION_TEXT[state]}
                  </span>
                </li>
              )
            })}
          </ul>
        ),
      outflow: kafka?.ratePerSecond,
    },
    {
      key: 'kafka',
      name: 'Kafka',
      icon: QueueIcon,
      tone: kafka === undefined ? 'unknown' : STAGE_TONE[kafka.health],
      state: kafka === undefined ? unknownStage : STAGE_TEXT[kafka.health],
      figures:
        kafka === undefined
          ? []
          : [
              // A failed stage reports zeros it did not measure; they are not shown as figures.
              kafka.health === 'failed' ? '速率未知' : rate(kafka.ratePerSecond, '条/秒'),
              kafka.health === 'failed' || kafka.lag === undefined ? '积压未知' : `积压 ${formatNumber(kafka.lag, 0)}`,
              {
                text: kafka.lastMessageAt === undefined ? '时间未知' : formatAge(kafka.lastMessageAt, now),
                title: ago(kafka.lastMessageAt, '最近消息'),
              },
            ],
      outflow: flink?.ratePerSecond,
    },
    {
      key: 'flink',
      name: 'Flink',
      icon: LightningIcon,
      tone: flink === undefined ? 'unknown' : STAGE_TONE[flink.health],
      state: flink === undefined ? unknownStage : STAGE_TEXT[flink.health],
      figures:
        flink === undefined
          ? []
          : [
              `作业 ${String(flink.runningRequiredJobs.length)} / ${String(flink.requiredJobs.length)}`,
              { text: rate(flink.ratePerSecond, '条/秒'), title: ago(flink.lastCheckpointAt, '检查点') },
            ],
      detail:
        missing.length === 0 ? undefined : (
          <MoreAbout label={`${String(missing.length)} 项未运行`} count={missing.length}>
            <p>未运行：{missing.join('、')}</p>
            <p className="mt-1 text-text-3">{ago(flink?.lastCheckpointAt, '检查点')}</p>
          </MoreAbout>
        ),
      outflow: clickhouse?.writesPerSecond,
    },
    {
      key: 'clickhouse',
      name: 'ClickHouse',
      icon: DatabaseIcon,
      tone: clickhouse === undefined ? 'unknown' : STAGE_TONE[clickhouse.health],
      state: clickhouse === undefined ? unknownStage : STAGE_TEXT[clickhouse.health],
      figures:
        clickhouse === undefined
          ? []
          : [
              clickhouse.health === 'failed' ? '速率未知' : rate(clickhouse.writesPerSecond, '行/秒'),
              {
                text: clickhouse.lastWriteAt === undefined ? '时间未知' : formatAge(clickhouse.lastWriteAt, now),
                title: ago(clickhouse.lastWriteAt, '最近写入'),
              },
            ],
      // Alerts come from rules over the stored data; there is no rate to show between the two.
      outflow: undefined,
    },
    {
      key: 'alerts',
      name: '预警',
      icon: BellIcon,
      tone: backlog === undefined ? 'unknown' : backlog.open > 0 ? 'warning' : 'ok',
      state: backlog === undefined ? '数量未知' : `${String(backlog.open)} 条待处理`,
      figures: backlog === undefined ? [] : [`共 ${formatNumber(backlog.total, 0)} 条`],
      outflow: undefined,
    },
  ]

  return (
    <section
      id="dashboard-pipeline"
      aria-labelledby="dashboard-pipeline-title"
      className="@container flex scroll-mt-28 flex-col gap-4 rounded-panel bg-ink-1 px-6 py-5 shadow-panel"
    >
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 id="dashboard-pipeline-title" className="text-md font-semibold text-text-1">
          数据管道
        </h2>
        <p className="text-xs text-text-3">{ago(pipeline?.at, '读取于')}</p>
      </div>
      {/* One row joined by its flows once the panel is wide enough (a container width, whatever the
          sidebar); otherwise a grid of three, two or one per row, keeping the panel short. */}
      <ol
        aria-label="管道各段"
        className="grid grid-cols-1 gap-x-6 gap-y-4 @md:grid-cols-2 @2xl:grid-cols-3 @5xl:flex @5xl:items-center @5xl:gap-0"
      >
        {stations.map((station, index) => {
          const next = stations[index + 1]
          return (
            <li key={station.key} className={`flex min-w-0 items-center ${next === undefined ? '' : '@5xl:flex-1'}`}>
              <StationView station={station} />
              {next !== undefined && (
                <span className="hidden min-w-8 flex-1 items-center px-3 @5xl:flex">
                  <Flow tone={worse(station.tone, next.tone)} rate={station.outflow} />
                </span>
              )}
            </li>
          )
        })}
      </ol>
      <p className="flex flex-wrap gap-x-5 gap-y-1 text-xs text-text-3">
        <span>端到端延迟（95 分位）</span>
        {latency === undefined ? (
          <span>{latencyFailed ? '暂不可用' : '读取中…'}</span>
        ) : (
          <>
            <span>
              交易所 → 融合价 <span className="text-text-1 tabular">{latencyText(latency.toFusedP95Ms)}</span>
            </span>
            <span>
              交易所 → 预警 <span className="text-text-1 tabular">{latencyText(latency.toAlertP95Ms)}</span>
              {latency.alertSamples !== undefined &&
                latency.alertSamples > 0 &&
                `（只含应答的 API 实例最近 ${String(latency.alertSamples)} 条预警）`}
            </span>
            {latencyFailed && <span className="text-warning-fg">刷新失败，以上为此前读到的数值</span>}
          </>
        )}
      </p>
    </section>
  )
}
