import { Link } from '@tanstack/react-router'

import { parameterSummary, typeOf, type Strategy } from '@/domains/strategy'
import { Button, Switch, Table, Tag } from '@/shared/ui'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

const OBSERVATION_TIME = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'medium' })

const EVALUATION_LABELS = {
  EVALUATED: '最近一轮已判定',
  PARTIALLY_EVALUATED: '最近一轮部分判定',
  NOT_EVALUATED: '最近一轮未判定',
}

const REASON_LABELS = new Map([
  ['MISSING_QUOTE', '缺少报价'],
  ['QUOTE_STORE_UNAVAILABLE', '报价存储不可用'],
  ['KLINE_INSUFFICIENT', '分钟 K 线样本不足'],
  ['KLINE_QUERY_FAILED', '分钟 K 线查询失败'],
  ['PRICE_HISTORY_WARMUP', '价格历史尚未积累到所需时长'],
  ['COOLDOWN', '冷却期内'],
  ['TARGET_NOT_COLLECTED', '未采集目标'],
  ['INVALID_PARAMETERS', '策略参数不合规或类型不受支持'],
  ['EVALUATION_FAILED', '判定出错'],
])

/** 「全部」, or the first three pairs and how many more. */
function pairsText(symbols: Strategy['symbols']): string {
  if (symbols === 'all') return '全部交易对'
  const [first, second, third, ...rest] = symbols
  return (
    [first, second, third].filter((each) => each !== undefined).join('、') +
    (rest.length > 0 ? ` 等 ${String(symbols.length)} 个` : '')
  )
}

/** When it last fired; with one pair, a link to that pair's alerts (alerts do not name the strategy). */
function LastTrigger({ strategy }: { strategy: Strategy }): React.JSX.Element {
  if (strategy.lastTriggerAt === undefined) return <span className="text-text-3">从未触发</span>
  const time = TIME.format(strategy.lastTriggerAt)
  const [only] = strategy.symbols === 'all' || strategy.symbols.length !== 1 ? [] : strategy.symbols
  return only === undefined ? (
    <span className="tabular">{time}</span>
  ) : (
    <Link
      to="/alerts"
      search={{ symbol: only }}
      className="text-text-1 tabular underline decoration-dotted underline-offset-2 hover:text-brand"
    >
      {time}
      <span className="sr-only">，查看 {only} 的预警</span>
    </Link>
  )
}

export interface StrategyTableProps {
  rows: readonly Strategy[]
  narrow: boolean
  evaluationTime: number
  evaluationUnavailable: boolean
  switching: ReadonlySet<number>
  switchFailures: ReadonlyMap<number, string>
  empty: React.ReactNode
  onToggle: (strategy: Strategy, enabled: boolean) => void
  onEdit: (strategy: Strategy) => void
  onRemove: (strategy: Strategy) => void
}

function EvaluationCell({
  evaluation,
  now,
  unavailable,
}: {
  evaluation: Strategy['evaluation']
  now: number
  unavailable: boolean
}): React.JSX.Element {
  if (unavailable) return <span className="text-xs text-text-3">近期判定暂无法确认</span>
  if (evaluation === undefined || now >= evaluation.validUntil) {
    return <span className="text-xs text-text-3">暂无近期判定观测</span>
  }
  const reasons = [...evaluation.reasons].map(([reason, count]) => {
    const label = REASON_LABELS.get(reason) ?? '其他原因'
    return evaluation.targetCount === 0 ? label : `${label}（${String(count)} 个目标）`
  })
  return (
    <span className="inline-flex flex-col gap-0.5 text-xs whitespace-normal text-text-2">
      <span>
        {EVALUATION_LABELS[evaluation.status]}
        {evaluation.targetCount > 0 &&
          `（${String(evaluation.evaluatedTargetCount)}/${String(evaluation.targetCount)} 个目标）`}
      </span>
      <span className="text-text-3">
        观测于{' '}
        <time dateTime={new Date(evaluation.observedAt).toISOString()}>
          {OBSERVATION_TIME.format(evaluation.observedAt)}
        </time>
      </span>
      {reasons.length > 0 && <span>{reasons.join('；')}</span>}
    </span>
  )
}

function StateCell({
  strategy,
  switching,
  failure,
  evaluationTime,
  evaluationUnavailable,
  onToggle,
}: {
  strategy: Strategy
  switching: boolean
  failure: string | undefined
  evaluationTime: number
  evaluationUnavailable: boolean
  onToggle: StrategyTableProps['onToggle']
}): React.JSX.Element {
  // Whether a type may be switched on is the backend's to say; its refusal shows under the switch.
  const problems =
    strategy.parameterProblems === undefined || strategy.parameterProblems.length === 0
      ? undefined
      : strategy.parameterProblems.map((problem) => problem.message).join('；')
  return (
    <span className="inline-flex flex-col items-start gap-0.5">
      <span className="inline-flex items-center gap-2">
        <Switch
          label={`启用 ${strategy.name}`}
          checked={strategy.enabled}
          disabled={switching}
          onChange={(enabled) => {
            onToggle(strategy, enabled)
          }}
        />
        <span className="text-xs text-text-2">{switching ? '应用中…' : strategy.enabled ? '已启用' : '已停用'}</span>
      </span>
      {problems !== undefined && (
        // The backend's check of the stored parameters: the engine skips the strategy, so on it does nothing;
        // off, switching it on will be refused. The problems are the title and what assistive technology reads.
        <span className="text-xs whitespace-normal text-warning-fg" title={problems}>
          {strategy.enabled ? '参数不合规，未执行' : '参数不合规'}
          <span className="sr-only">：{problems}</span>
        </span>
      )}
      {strategy.enabled && !switching && (
        <EvaluationCell evaluation={strategy.evaluation} now={evaluationTime} unavailable={evaluationUnavailable} />
      )}
      {failure !== undefined && (
        <span role="alert" className="text-xs whitespace-normal text-critical-fg">
          {failure}
        </span>
      )}
    </span>
  )
}

function Actions({
  strategy,
  onEdit,
  onRemove,
}: Pick<StrategyTableProps, 'onEdit' | 'onRemove'> & { strategy: Strategy }): React.JSX.Element {
  return (
    <span className="inline-flex gap-1">
      <Button
        size="sm"
        variant="action"
        aria-label={`编辑 ${strategy.name}`}
        onClick={() => {
          onEdit(strategy)
        }}
      >
        编辑
      </Button>
      <Button
        size="sm"
        variant="action"
        aria-label={`删除 ${strategy.name}`}
        onClick={() => {
          onRemove(strategy)
        }}
      >
        删除
      </Button>
    </span>
  )
}

/** The strategies: what each watches, with which parameters, whether it is on and when it last fired. */
export function StrategyTable({
  rows,
  narrow,
  evaluationTime,
  evaluationUnavailable,
  switching,
  switchFailures,
  empty,
  onToggle,
  onEdit,
  onRemove,
}: StrategyTableProps): React.JSX.Element {
  if (narrow) {
    return rows.length === 0 ? (
      <>{empty}</>
    ) : (
      <ul aria-label="策略列表" className="flex flex-col gap-2">
        {rows.map((strategy) => {
          const type = typeOf(strategy.type)
          return (
            <li key={strategy.id} className="flex flex-col gap-2 rounded-control border border-rule bg-ink-1 p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="font-semibold text-text-1">{strategy.name}</span>
                <Tag tone={type.tone}>{type.label}</Tag>
              </div>
              <p className="text-sm text-text-2">{pairsText(strategy.symbols)}</p>
              <p className="text-xs text-text-2">{parameterSummary(strategy.type, strategy.parameters).join(' · ')}</p>
              <p className="text-xs text-text-3">
                触发 {strategy.triggerCount ?? '—'} 次 · 最后 <LastTrigger strategy={strategy} />
              </p>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <StateCell
                  strategy={strategy}
                  switching={switching.has(strategy.id)}
                  failure={switchFailures.get(strategy.id)}
                  evaluationTime={evaluationTime}
                  evaluationUnavailable={evaluationUnavailable}
                  onToggle={onToggle}
                />
                <Actions strategy={strategy} onEdit={onEdit} onRemove={onRemove} />
              </div>
            </li>
          )
        })}
      </ul>
    )
  }
  return (
    <Table
      caption="策略列表"
      rowKey={(strategy) => String(strategy.id)}
      rows={rows}
      empty={empty}
      columns={[
        {
          key: 'name',
          header: '名称',
          render: (strategy) => <span className="font-semibold text-text-1">{strategy.name}</span>,
        },
        {
          key: 'type',
          header: '类型',
          render: (strategy) => {
            const type = typeOf(strategy.type)
            return <Tag tone={type.tone}>{type.label}</Tag>
          },
        },
        { key: 'symbols', header: '交易对', render: (strategy) => pairsText(strategy.symbols) },
        {
          key: 'parameters',
          header: '参数',
          hideBelow: '6xl',
          render: (strategy) => (
            <span className="text-xs text-text-2">
              {parameterSummary(strategy.type, strategy.parameters).join(' · ')}
            </span>
          ),
        },
        {
          key: 'state',
          header: '状态',
          render: (strategy) => (
            <StateCell
              strategy={strategy}
              switching={switching.has(strategy.id)}
              failure={switchFailures.get(strategy.id)}
              evaluationTime={evaluationTime}
              evaluationUnavailable={evaluationUnavailable}
              onToggle={onToggle}
            />
          ),
        },
        {
          key: 'count',
          header: '触发次数',
          align: 'end',
          hideBelow: '5xl',
          render: (strategy) => strategy.triggerCount ?? '—',
        },
        {
          key: 'last',
          header: '最后触发',
          hideBelow: '5xl',
          render: (strategy) => <LastTrigger strategy={strategy} />,
        },
        {
          key: 'description',
          header: '描述',
          fill: true,
          render: (strategy) => (
            <span className="block truncate text-text-2" title={strategy.description}>
              {strategy.description ?? '—'}
            </span>
          ),
        },
        {
          key: 'actions',
          header: <span className="sr-only">操作</span>,
          render: (strategy) => <Actions strategy={strategy} onEdit={onEdit} onRemove={onRemove} />,
        },
      ]}
    />
  )
}
