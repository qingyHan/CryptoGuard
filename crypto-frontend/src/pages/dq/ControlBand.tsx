import {
  autonomyTone,
  exchangeName,
  incidentTone,
  lifecycleTone,
  minutesLeft,
  overrideTone,
  reasonText,
  remediationTone,
  stateText,
  verdictOf,
  type ControlTone,
  type DqAutonomy,
  type DqControl,
  type Verdict,
} from '@/domains/dq'

import { clockText } from './format'

const TONE: Readonly<Record<ControlTone, { text: string; mark: string }>> = {
  critical: { text: 'text-critical-fg', mark: 'border-critical-fg' },
  warning: { text: 'text-warning-fg', mark: 'border-warning-fg' },
  calm: { text: 'text-text-1', mark: 'border-rule-strong' },
}

function verdictWords(verdict: Verdict): { title: string; tone: ControlTone } {
  if (verdict.kind === 'override')
    return {
      title: verdict.minutes === undefined ? '人工接管生效中' : `人工接管生效中，剩余 ${String(verdict.minutes)} 分钟`,
      tone: 'warning',
    }
  const words: Readonly<Record<Exclude<Verdict['kind'], 'override'>, { title: string; tone: ControlTone }>> = {
    collector: { title: '需要处置：采集器未执行处置计划', tone: 'critical' },
    acknowledge: { title: '需要确认事件', tone: 'warning' },
    'evidence-pending': { title: '证据待核对，已有处置保留至到期', tone: 'warning' },
    remediation: { title: '自动处置生效中，无需人工操作', tone: 'calm' },
    none: { title: '无需操作', tone: 'calm' },
    unknown: { title: '事件状态未知', tone: 'calm' },
  }
  return words[verdict.kind]
}

interface Cell {
  term: string
  value: string
  note: string
  tone: ControlTone
}

function cellsOf(control: DqControl, autonomy: DqAutonomy | undefined, autonomyFailed: boolean): Cell[] {
  const { incident, remediation, manualOverride, acknowledgement } = control
  const suppressed = remediation.suppressedSymbols?.length ?? 0
  return [
    {
      term: '自动升级态',
      value: stateText(incident.status ?? 'STARTING'),
      note: reasonText(incident.statusReason, '等待评估'),
      tone: incidentTone(incident),
    },
    {
      term: '事件生命周期',
      value: stateText(incident.lifecycleStatus),
      note: incident.operatorActionRequired === true ? '待确认 / 处置' : reasonText(incident.lifecycleReason, '稳定'),
      tone: lifecycleTone(incident),
    },
    {
      term: '自动处置',
      value: remediation.active === true ? stateText(remediation.action) : '无',
      note:
        remediation.active === true
          ? `${remediation.exchange === undefined ? '全局' : exchangeName(remediation.exchange)} / ${String(suppressed)} 对`
          : reasonText(remediation.reason, '稳定'),
      tone: remediationTone(remediation),
    },
    autonomy === undefined
      ? {
          term: '采集执行闭环',
          value: autonomyFailed ? '暂不可用' : '读取中',
          note: autonomyFailed ? '自治校验读取失败' : '—',
          tone: 'calm',
        }
      : {
          term: '采集执行闭环',
          value: stateText(autonomy.status),
          note:
            autonomy.collectorCompliant === true
              ? '采集器已执行'
              : autonomy.reasons[0] !== undefined
                ? reasonText(autonomy.reasons[0])
                : autonomy.collectorReachable === true
                  ? '等待命令观测'
                  : '采集器不可达',
          tone: autonomyTone(autonomy),
        },
    {
      term: '人工接管',
      value: manualOverride.active === true ? stateText(manualOverride.action) : '自动',
      note:
        manualOverride.active === true
          ? `${manualOverride.exchange === undefined ? '全局' : exchangeName(manualOverride.exchange)} / ${manualOverride.operator ?? '人工'}`
          : '未接管',
      tone: overrideTone(manualOverride),
    },
    {
      term: '事件确认',
      value: acknowledgement.active === true ? '已确认' : '待确认',
      note:
        acknowledgement.active === true
          ? `${acknowledgement.operator ?? 'ops'} / ${acknowledgement.ticketId ?? 'no-ticket'}`
          : '待人工确认',
      tone: acknowledgement.active === true ? 'warning' : 'calm',
    },
  ]
}

export interface ControlBandProps {
  control: DqControl
  autonomy: DqAutonomy | undefined
  autonomyFailed: boolean
  now: number
}

/**
 * The answer first — does someone have to act, and why — then the six parts of the control plane it is
 * drawn from, each with its state and one line of reason. Colour repeats what the words say.
 */
export function ControlBand({ control, autonomy, autonomyFailed, now }: ControlBandProps): React.JSX.Element {
  const verdict = verdictOf(control, autonomy, now)
  const words = verdictWords(verdict)
  const until = control.manualOverride.active === true ? control.manualOverride.expireAt : undefined
  return (
    <section aria-labelledby="dq-verdict" className="flex flex-col gap-4 rounded-panel bg-ink-1 p-5 shadow-panel">
      <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1">
        <h2 id="dq-verdict" className={`text-lg font-semibold ${TONE[words.tone].text}`}>
          {words.title}
        </h2>
        <p className="text-sm text-text-2">
          事件{stateText(control.incident.status)} · {reasonText(control.incident.statusReason, '等待评估')}
          {verdict.kind === 'evidence-pending' &&
            control.remediation.expireAt !== undefined &&
            ` · 处置至 ${clockText(control.remediation.expireAt)}`}
          {until !== undefined && minutesLeft(until, now) !== undefined && ` · 接管至 ${clockText(until)}`}
        </p>
      </div>
      <section aria-label="处置状态">
        <dl className="@container grid grid-cols-2 gap-x-5 gap-y-4 sm:grid-cols-3 2xl:grid-cols-6">
          {cellsOf(control, autonomy, autonomyFailed).map((cell) => (
            // The rule at the left repeats the tone of the value; the words carry it.
            <div key={cell.term} className={`min-w-0 border-l-2 pl-2.5 ${TONE[cell.tone].mark}`}>
              <dt className="text-xs text-text-3">{cell.term}</dt>
              <dd className={`text-md font-semibold ${TONE[cell.tone].text}`}>{cell.value}</dd>
              <dd className="truncate text-xs text-text-2" title={cell.note}>
                {cell.note}
              </dd>
            </div>
          ))}
        </dl>
      </section>
    </section>
  )
}
