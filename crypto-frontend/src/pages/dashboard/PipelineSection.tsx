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

/** One line under a station: short figures, then whatever the station adds at its end. */
interface StationLine {
  figures: readonly string[]
  extra?: React.ReactNode
}

interface Station {
  key: string
  name: string
  icon: typeof BellIcon
  tone: CriterionTone
  state: string
  latency?: React.ReactNode
  /** What the station is doing, under its name: at most two lines, the room for both kept on every station. */
  lines: readonly [] | readonly [StationLine] | readonly [StationLine, StationLine]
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

/**
 * A station: its mark beside its name and status, then two lines for its readings.
 */
function StationView({ station }: { station: Station }): React.JSX.Element {
  const { icon: Icon } = station
  const tone = TONE_CLASS[station.tone]
  return (
    <div className="flex min-w-0 flex-col gap-1.5 @5xl:shrink-0">
      <div className="flex min-w-0 items-center gap-2.5">
        <span className={`grid size-8 shrink-0 place-items-center rounded-full ${tone.soft}`}>
          <Icon size={18} weight="duotone" aria-hidden="true" className={tone.text} />
        </span>
        <p className="flex flex-col whitespace-nowrap">
          <span className="text-sm font-semibold text-text-1">{station.name}</span>
          <span className={`text-xs font-semibold ${tone.text}`}>{station.state}</span>
        </p>
      </div>
      <div className="flex flex-col gap-1 text-xs whitespace-nowrap text-text-2 tabular">
        {station.lines.map((line) => (
          // A station's two lines never say the same; the first may be only its addition (the exchanges).
          <div
            key={`${line.figures.join('|')}${line.extra === undefined ? '' : '+'}`}
            className="flex h-5 items-center gap-x-1.5"
          >
            {line.figures.map((figure, at) => (
              <span key={figure}>
                {at > 0 && (
                  <span aria-hidden="true" className="mr-1.5 text-text-3">
                    ·
                  </span>
                )}
                {figure}
              </span>
            ))}
            {line.figures.length > 0 && line.extra !== undefined && (
              <span aria-hidden="true" className="text-text-3">
                ·
              </span>
            )}
            {line.extra}
          </div>
        ))}
        {station.latency}
      </div>
    </div>
  )
}

function LatencyReading({
  destination,
  latency,
  failed,
}: {
  destination: '融合价' | '预警'
  latency: PipelineLatency | undefined
  failed: boolean
}): React.JSX.Element {
  const value = destination === '融合价' ? latency?.toFusedP95Ms : latency?.toAlertP95Ms
  const samples = destination === '预警' ? latency?.alertSamples : undefined
  return (
    <div className="flex flex-col gap-1">
      <div className="flex min-h-5 flex-wrap items-center gap-x-2">
        <p>
          交易所 → {destination}{' '}
          <span className="text-text-1">
            {latency === undefined ? (failed ? '暂不可用' : '读取中…') : latencyText(value)}
          </span>{' '}
          <abbr title="端到端延迟（95 分位）" className="text-text-3 no-underline">
            P95
          </abbr>
        </p>
        {samples !== undefined && samples > 0 && (
          <details className="relative">
            <summary
              aria-label="样本：预警延迟采样范围"
              className="cursor-pointer list-none rounded-cell px-0.5 text-brand hover:bg-ink-2 [&::-webkit-details-marker]:hidden"
            >
              样本
            </summary>
            <p className="absolute top-full right-0 z-10 mt-1 w-48 rounded-control bg-ink-1 px-3 py-2 whitespace-normal text-text-2 shadow-overlay">
              只含应答的 API 实例最近 {samples} 条预警
            </p>
          </details>
        )}
      </div>
      {failed && latency !== undefined && <p className="text-warning-fg">刷新失败，显示上次读数</p>}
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

function WriteObservationScope({ tables }: { tables: readonly string[] }): React.JSX.Element {
  return (
    <details className="relative">
      <summary
        aria-label="ClickHouse 写入观测范围"
        title="ClickHouse 写入观测范围"
        className="w-fit list-none rounded-cell px-0.5 text-text-2 hover:bg-ink-2 [&::-webkit-details-marker]:hidden"
      >
        范围
      </summary>
      <div className="absolute top-full right-0 z-10 mt-1 w-max max-w-72 rounded-control bg-ink-1 px-3 py-2 whitespace-normal text-text-2 shadow-overlay">
        {tables.length === 0 ? (
          <p>服务未提供写入观测范围，不能据此确认全库吞吐。</p>
        ) : (
          <>
            <p>速率与最近写入仅观测下列表，不是全库写入吞吐。</p>
            <ul>
              {tables.map((table) => (
                <li key={table}>{table}</li>
              ))}
            </ul>
          </>
        )}
      </div>
    </details>
  )
}

/**
 * The data pipeline as it runs: the exchanges feed Kafka, Flink derives from it, ClickHouse stores the
 * results and alerts come out the end. Each station shows the figures and freshness it observes.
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
      latency: <LatencyReading destination="融合价" latency={latency} failed={latencyFailed} />,
      lines:
        sources === undefined
          ? []
          : [
              {
                figures: [],
                extra: (
                  <ul aria-label="交易所" className="flex gap-1">
                    {sources.connections.map((connection) => {
                      const { label, mark } = exchangeOf(connection.name)
                      const state = connectionStateOf(connection, sources)
                      return (
                        // The exchange's mark and name with its state dot; the state is in words for
                        // assistive technology, the last heartbeat in the title.
                        <li
                          key={connection.name}
                          className="flex h-5 items-center gap-1 rounded-control bg-ink-2 px-1.5"
                          title={`${label} · ${CONNECTION_TEXT[state]}${
                            connection.lastSeenAgeMs === undefined
                              ? ''
                              : ` · 心跳 ${formatAge(now - connection.lastSeenAgeMs, now)}`
                          }`}
                        >
                          {mark !== undefined && <img src={mark} alt="" className="size-3.5 rounded-cell" />}
                          <span className="text-text-1">{label}</span>
                          <span aria-hidden="true" className={`size-1.5 rounded-full ${CONNECTION_DOT[state]}`} />
                          <span className="sr-only">：{CONNECTION_TEXT[state]}</span>
                        </li>
                      )
                    })}
                  </ul>
                ),
              },
              {
                figures: [
                  sources.healthySymbols === undefined || sources.activeSymbols === undefined
                    ? '交易对覆盖未知'
                    : `${formatNumber(sources.healthySymbols, 0)} / ${formatNumber(sources.activeSymbols, 0)} 个交易对来源充足`,
                ],
              },
            ],
      outflow: kafka?.ratePerSecond,
    },
    {
      key: 'kafka',
      name: 'Kafka',
      icon: QueueIcon,
      tone: kafka === undefined ? 'unknown' : STAGE_TONE[kafka.health],
      state: kafka === undefined ? unknownStage : STAGE_TEXT[kafka.health],
      lines:
        kafka === undefined
          ? []
          : [
              {
                figures: [
                  kafka.ratePerSecond === undefined ? '速率未知' : rate(kafka.ratePerSecond, '条/秒'),
                  kafka.lag === undefined ? '积压未知' : `积压 ${formatNumber(kafka.lag, 0)}`,
                ],
              },
              { figures: [ago(kafka.lastMessageAt, '最近消息')] },
            ],
      // Kafka consumption by Flink has no edge-specific rate in the overview.
      outflow: undefined,
    },
    {
      key: 'flink',
      name: 'Flink',
      icon: LightningIcon,
      tone: flink === undefined ? 'unknown' : STAGE_TONE[flink.health],
      state: flink === undefined ? unknownStage : STAGE_TEXT[flink.health],
      lines:
        flink === undefined
          ? []
          : [
              {
                figures: [
                  `作业 ${String(flink.runningRequiredJobs.length)} / ${String(flink.requiredJobs.length)}`,
                  flink.klineOutputRatePerSecond === undefined
                    ? '1m K 线输出速率未知'
                    : `1m K 线输出 ${rate(flink.klineOutputRatePerSecond, '条/秒')}`,
                ],
                extra:
                  missing.length === 0 ? undefined : (
                    <MoreAbout label={`${String(missing.length)} 项未运行`} count={missing.length}>
                      <p>未运行：{missing.join('、')}</p>
                    </MoreAbout>
                  ),
              },
              { figures: [ago(flink.lastCheckpointAt, '检查点')] },
            ],
      outflow: clickhouse?.writesPerSecond,
    },
    {
      key: 'clickhouse',
      name: 'ClickHouse',
      icon: DatabaseIcon,
      tone: clickhouse === undefined ? 'unknown' : STAGE_TONE[clickhouse.health],
      state: clickhouse === undefined ? unknownStage : STAGE_TEXT[clickhouse.health],
      lines:
        clickhouse === undefined
          ? []
          : [
              {
                figures: [clickhouse.health === 'failed' ? '速率未知' : rate(clickhouse.writesPerSecond, '行/秒')],
                extra: <WriteObservationScope tables={clickhouse.writeObservationTables} />,
              },
              { figures: [ago(clickhouse.lastWriteAt, '最近写入')] },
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
      latency: <LatencyReading destination="预警" latency={latency} failed={latencyFailed} />,
      lines: backlog === undefined ? [] : [{ figures: [`共 ${formatNumber(backlog.total, 0)} 条`] }],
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
        className="grid grid-cols-1 gap-x-6 gap-y-4 @md:grid-cols-2 @2xl:grid-cols-3 @5xl:flex @5xl:items-start @5xl:gap-0"
      >
        {stations.map((station, index) => {
          const next = stations[index + 1]
          return (
            <li
              key={station.key}
              className={`flex min-w-0 items-start ${next === undefined ? 'shrink-0' : '@5xl:flex-auto'}`}
            >
              <StationView station={station} />
              {next !== undefined && (
                <span className="mt-3 hidden min-w-4 flex-1 items-center px-2 @5xl:flex">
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
