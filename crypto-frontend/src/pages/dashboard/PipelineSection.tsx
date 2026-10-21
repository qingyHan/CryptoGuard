import { BellIcon } from '@phosphor-icons/react/dist/csr/Bell'
import { DatabaseIcon } from '@phosphor-icons/react/dist/csr/Database'
import { LightningIcon } from '@phosphor-icons/react/dist/csr/Lightning'
import { PlugsConnectedIcon } from '@phosphor-icons/react/dist/csr/PlugsConnected'
import { QueueIcon } from '@phosphor-icons/react/dist/csr/Queue'

import type { AlertStatistics } from '@/domains/alerts'
import { exchangeOf } from '@/domains/market'
import {
  CONNECTION_TEXT,
  connectionStateOf,
  missingJobs,
  serviceReadings,
  STAGE_TEXT,
  STAGE_TONE,
  type ConnectionState,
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
  figures: readonly string[]
  /** Extra detail under the figures, such as which exchanges are online. */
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
    <svg aria-hidden="true" className="h-10 w-px shrink-0 overflow-visible lg:h-3 lg:w-full">
      <line
        x1="0"
        y1="0"
        x2="0"
        y2="100%"
        strokeWidth={2}
        strokeLinecap="round"
        strokeDasharray={flowing ? '2 6' : '4 6'}
        className={`lg:hidden ${STROKE[tone]} ${flowing ? 'animate-pipeline-flow' : 'opacity-50'}`}
        style={{ animationDuration: seconds === undefined ? undefined : `${String(seconds)}s` }}
      />
      <line
        x1="0"
        y1="50%"
        x2="100%"
        y2="50%"
        strokeWidth={2}
        strokeLinecap="round"
        strokeDasharray={flowing ? '2 6' : '4 6'}
        className={`hidden lg:inline ${STROKE[tone]} ${flowing ? 'animate-pipeline-flow' : 'opacity-50'}`}
        style={{ animationDuration: seconds === undefined ? undefined : `${String(seconds)}s` }}
      />
    </svg>
  )
}

/** A rate with its unit, one decimal below 10. */
const rate = (value: number | undefined, unit: string): string =>
  value === undefined ? `${unit}未知` : `${formatNumber(value, value < 10 ? 1 : 0)} ${unit}`

function StationView({ station }: { station: Station }): React.JSX.Element {
  const { icon: Icon } = station
  const tone = TONE_CLASS[station.tone]
  return (
    <div className="flex w-full max-w-72 flex-col items-center gap-2 text-center lg:w-36 lg:shrink-0">
      <span className={`grid size-14 place-items-center rounded-full ${tone.soft}`}>
        <Icon size={26} weight="duotone" aria-hidden="true" className={tone.text} />
      </span>
      <span className="text-sm font-semibold text-text-1">{station.name}</span>
      <span className={`text-xs font-semibold ${tone.text}`}>{station.state}</span>
      <span className="flex flex-col text-xs text-text-2 tabular">
        {station.figures.map((figure) => (
          <span key={figure}>{figure}</span>
        ))}
      </span>
      {station.detail}
    </div>
  )
}

export interface PipelineSectionProps {
  pipeline: PipelineOverview | undefined
  pipelineFailed: boolean
  sources: SourcesHealth | undefined
  statistics: AlertStatistics | undefined
}

/**
 * The data pipeline as it runs: the exchanges feed Kafka, Flink derives from it, ClickHouse stores the
 * results and alerts come out the end. Every station gives the same kind of figure, a rate per second
 * plus how fresh it is, and says when it cannot be read.
 */
export function PipelineSection({
  pipeline,
  pipelineFailed,
  sources,
  statistics,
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
          <ul aria-label="交易所" className="flex flex-wrap justify-center gap-1.5">
            {sources.connections.map((connection) => {
              const { label, mark } = exchangeOf(connection.name)
              const state = connectionStateOf(connection, sources)
              return (
                <li
                  key={connection.name}
                  className="flex items-center gap-1 rounded-control bg-ink-2 py-0.5 pr-1.5 pl-0.5 text-xs text-text-2"
                  title={
                    connection.lastSeenAgeMs === undefined
                      ? undefined
                      : `心跳 ${formatAge(now - connection.lastSeenAgeMs, now)}`
                  }
                >
                  {mark !== undefined && <img src={mark} alt="" className="size-4 rounded-cell" />}
                  {label}
                  <span aria-hidden="true" className={`size-1.5 rounded-full ${CONNECTION_DOT[state]}`} />
                  <span className="sr-only">{CONNECTION_TEXT[state]}</span>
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
              ago(kafka.lastMessageAt, '最近消息'),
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
              rate(flink.ratePerSecond, '条/秒'),
              ago(flink.lastCheckpointAt, '检查点'),
            ],
      detail:
        missing.length === 0 ? undefined : (
          <p className="max-w-48 text-xs text-critical-fg">未运行：{missing.join('、')}</p>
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
              ago(clickhouse.lastWriteAt, '最近写入'),
            ],
      // Alerts come from rules over the stored data; there is no rate to show between the two.
      outflow: undefined,
    },
    {
      key: 'alerts',
      name: '预警',
      icon: BellIcon,
      tone: statistics === undefined ? 'unknown' : statistics.open > 0 ? 'warning' : 'ok',
      state: statistics === undefined ? '数量未知' : `${String(statistics.open)} 条待处理`,
      figures: statistics === undefined ? [] : [`共 ${formatNumber(statistics.total, 0)} 条`],
      outflow: undefined,
    },
  ]

  return (
    <section
      id="dashboard-pipeline"
      aria-labelledby="dashboard-pipeline-title"
      className="flex scroll-mt-28 flex-col gap-6 rounded-panel bg-ink-1 p-6 shadow-panel"
    >
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 id="dashboard-pipeline-title" className="text-md font-semibold text-text-1">
          数据管道
        </h2>
        <p className="text-xs text-text-3">{ago(pipeline?.at, '读取于')}</p>
      </div>
      <ol aria-label="管道各段" className="flex flex-col items-center lg:flex-row lg:items-start">
        {stations.map((station, index) => {
          const next = stations[index + 1]
          return (
            <li
              key={station.key}
              className={`flex w-full flex-col items-center lg:w-auto lg:flex-row lg:items-start ${next === undefined ? '' : 'lg:flex-1'}`}
            >
              <StationView station={station} />
              {next !== undefined && (
                <span className="flex items-center lg:mt-7 lg:min-w-0 lg:flex-1 lg:px-2">
                  <Flow tone={worse(station.tone, next.tone)} rate={station.outflow} />
                </span>
              )}
            </li>
          )
        })}
      </ol>
    </section>
  )
}
