import { bandZoneOf, kdjZoneOf, rsiZoneOf, SENTIMENT_TEXT, type Driver, type Report } from '@/domains/analysis'
import { Tag } from '@/shared/ui'

import { DirectionMark } from './ConfluencePanel'
import { numberText, percentText, priceText, shareText, timeText, UNKNOWN } from './format'

const NOT_ENOUGH = '样本不足'

const SENTIMENT_TONE = {
  'extreme-greed': 'ok',
  optimistic: 'ok',
  neutral: 'neutral',
  pessimistic: 'critical',
  'extreme-fear': 'critical',
} as const

function Figure({ label, value, note }: { label: string; value: string; note?: string }): React.JSX.Element {
  return (
    <div className="flex min-w-0 flex-col gap-0.5 rounded-control bg-ink-2 px-3 py-2">
      <dt className="text-xs text-text-3">{label}</dt>
      <dd className="m-0 text-md font-semibold text-text-1 tabular">{value}</dd>
      {note !== undefined && <dd className="m-0 text-xs text-text-2">{note}</dd>}
    </div>
  )
}

const RSI_NOTE = { overbought: '超买（> 70）', oversold: '超卖（< 30）', neutral: '中性区间' } as const
const BAND_NOTE = { above: '触及上轨', below: '触及下轨', inside: '区间内' } as const
const KDJ_NOTE = { overbought: '超买区（J > 80）', oversold: '超卖区（J < 20）', golden: '金叉', dead: '死叉' } as const

function DriverBar({ driver, scale }: { driver: Driver; scale: number }): React.JSX.Element {
  const width = driver.contribution === undefined || scale <= 0 ? 0 : (driver.contribution / scale) * 100
  return (
    <li className="grid grid-cols-[4rem_1fr_3rem] items-center gap-2 text-xs">
      <span className="text-text-2">{driver.name}</span>
      <svg viewBox="0 0 100 6" preserveAspectRatio="none" className="h-2 w-full" aria-hidden="true">
        <rect width={100} height={6} className="fill-ink-2" />
        <rect
          width={width}
          height={6}
          className={driver.direction === 'up' ? 'fill-up' : driver.direction === 'down' ? 'fill-down' : 'fill-text-3'}
        />
      </svg>
      <span className="text-right text-text-1 tabular">{numberText(driver.contribution, 1)}</span>
    </li>
  )
}

/** Pivot levels from R2 down to S2, with the price's distance to the nearest of each side. */
function Levels({ report }: { report: Report }): React.JSX.Element {
  const { levels } = report
  const rows = [
    { label: 'R2', value: levels.resistance2 },
    { label: 'R1', value: levels.resistance1, note: levels.toResistance },
    { label: '枢轴', value: levels.pivot },
    { label: 'S1', value: levels.support1, note: levels.toSupport },
    { label: 'S2', value: levels.support2 },
  ]
  return (
    <table className="w-full text-sm tabular">
      <caption className="pb-1 text-left text-xs text-text-3">
        价位（经典枢轴，24 小时）· 当前价 {priceText(report.price)}
      </caption>
      <tbody>
        {rows.map((row) => (
          <tr key={row.label} className="border-t border-rule">
            <th scope="row" className="py-1.5 text-left font-medium text-text-2">
              {row.label}
            </th>
            <td className="py-1.5 text-right text-text-1">{priceText(row.value)}</td>
            <td className="py-1.5 text-right text-xs text-text-3">
              {row.note === undefined ? '' : `距当前价 ${percentText(row.note)}`}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** Trend, sentiment, volatility, indicators and levels of the comprehensive report. */
export function TechnicalView({ report }: { report: Report }): React.JSX.Element {
  const { trend, sentiment, volatility } = report
  const scale = Math.max(1, ...sentiment.drivers.map((driver) => driver.contribution ?? 0))
  const rsi = report.rsi
  const bands = report.bollinger
  return (
    <div className="flex flex-col gap-5">
      <p className="text-xs text-text-3">报告生成于 {timeText(report.generatedAt)}</p>
      <dl className="grid grid-cols-1 gap-2 sm:grid-cols-3">
        <div className="flex min-w-0 flex-col gap-0.5 rounded-control bg-ink-2 px-3 py-2">
          <dt className="text-xs text-text-3">趋势</dt>
          <dd className="m-0 text-md font-semibold">
            {trend.direction === undefined ? (
              (trend.rawDirection ?? UNKNOWN)
            ) : (
              <DirectionMark direction={trend.direction} />
            )}
          </dd>
          <dd className="m-0 text-xs text-text-2 tabular">
            强度 {numberText(trend.strength, 0)} · 相对 MA20 {shareText(trend.fromMa20, 2)}
          </dd>
        </div>
        <div className="flex min-w-0 flex-col gap-0.5 rounded-control bg-ink-2 px-3 py-2">
          <dt className="text-xs text-text-3">情绪</dt>
          <dd className="m-0 flex items-center gap-2 text-md font-semibold text-text-1">
            {sentiment.label === undefined ? (
              (sentiment.rawLabel ?? UNKNOWN)
            ) : (
              <Tag tone={SENTIMENT_TONE[sentiment.label]}>{SENTIMENT_TEXT[sentiment.label]}</Tag>
            )}
            <span className="tabular">{numberText(sentiment.score, 0)} / 100</span>
          </dd>
          <dd className="m-0 text-xs text-text-2">{sentiment.signal ?? '信号未提供'}</dd>
        </div>
        <Figure
          label="波动率（24 小时）"
          value={shareText(volatility.current, 3)}
          note={`历史平均 ${shareText(volatility.average, 3)}${volatility.riskLevel === undefined ? '' : ` · ${volatility.riskLevel}`}`}
        />
      </dl>
      {sentiment.drivers.length > 0 && (
        <section aria-label="情绪驱动因子" className="flex flex-col gap-1.5">
          <p className="text-xs text-text-3">情绪驱动因子（加权贡献）</p>
          <ul className="flex flex-col gap-1">
            {sentiment.drivers.map((driver) => (
              <DriverBar key={driver.name} driver={driver} scale={scale} />
            ))}
          </ul>
        </section>
      )}
      <dl className="grid grid-cols-2 gap-2 lg:grid-cols-4">
        <Figure
          label="RSI(14)"
          value={rsi === undefined ? NOT_ENOUGH : numberText(rsi)}
          {...(rsi === undefined ? {} : { note: RSI_NOTE[rsiZoneOf(rsi)] })}
        />
        <Figure
          label="MACD 柱"
          value={report.macd === undefined ? NOT_ENOUGH : numberText(report.macd.histogram, 4)}
          {...(report.macd === undefined
            ? {}
            : {
                note: `DIF ${numberText(report.macd.dif, 2)} · DEA ${numberText(report.macd.dea, 2)} · ${report.macd.histogram > 0 ? '多头' : '空头'}`,
              })}
        />
        <Figure
          label="布林带(20)"
          value={bands === undefined ? NOT_ENOUGH : `${priceText(bands.lower)} – ${priceText(bands.upper)}`}
          {...(bands === undefined || report.price === undefined
            ? {}
            : { note: `中轨 ${priceText(bands.middle)} · ${BAND_NOTE[bandZoneOf(report.price, bands)]}` })}
        />
        <Figure
          label="KDJ(9,3,3)"
          value={report.kdj === undefined ? NOT_ENOUGH : `J ${numberText(report.kdj.j, 1)}`}
          {...(report.kdj === undefined
            ? {}
            : {
                note: `K ${numberText(report.kdj.k, 1)} · D ${numberText(report.kdj.d, 1)} · ${KDJ_NOTE[kdjZoneOf(report.kdj)]}`,
              })}
        />
      </dl>
      <Levels report={report} />
    </div>
  )
}
