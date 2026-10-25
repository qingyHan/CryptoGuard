import { XIcon } from '@phosphor-icons/react/dist/csr/X'

import { exchangeName, hasConditions, WINDOWS, type ArbitrageQuery } from '@/domains/arbitrage'
import { Button, SegmentedControl } from '@/shared/ui'

import { pctText } from './format'

const SELECT =
  'h-8 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1 focus:border-brand focus:outline-none'

/** Net spreads worth filtering at, in percent; one from the address is added when it is not among them. */
const MINIMUMS = [0, 0.05, 0.1, 0.2, 0.3, 0.5, 1] as const

interface SelectProps {
  label: string
  value: string | undefined
  any: string
  options: readonly { value: string; label: string }[]
  onChange: (value: string | undefined) => void
}

function Select({ label, value, any, options, onChange }: SelectProps): React.JSX.Element {
  return (
    <label className="flex flex-col gap-1 text-xs text-text-3">
      {label}
      <select
        className={SELECT}
        value={value ?? ''}
        onChange={(event) => {
          onChange(event.target.value === '' ? undefined : event.target.value)
        }}
      >
        <option value="">{any}</option>
        {options.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  )
}

export interface ArbitrageFiltersProps {
  query: ArbitrageQuery
  /** Pairs offered as a condition. */
  symbols: readonly string[]
  /** Exchanges offered as a condition. */
  exchanges: readonly string[]
  /** A new query; it applies at once and goes to the address. */
  onQuery: (query: ArbitrageQuery) => void
}

/** The conditions: each applies as soon as it is chosen, and each can be cleared on its own. */
export function ArbitrageFilters({ query, symbols, exchanges, onQuery }: ArbitrageFiltersProps): React.JSX.Element {
  const change = (next: Partial<ArbitrageQuery>): void => {
    onQuery({ ...query, ...next })
  }
  const minimums = (MINIMUMS as readonly number[]).includes(query.minNet)
    ? MINIMUMS
    : [...MINIMUMS, query.minNet].toSorted((a, b) => a - b)
  const chips = [
    ...(query.symbol === undefined ? [] : [{ key: 'symbol', text: query.symbol, clear: { symbol: undefined } }]),
    ...(query.exchange === undefined
      ? []
      : [{ key: 'exchange', text: `任一腿在 ${exchangeName(query.exchange)}`, clear: { exchange: undefined } }]),
    ...(query.route === undefined
      ? []
      : [
          {
            key: 'route',
            text: `${exchangeName(query.route.low)} 买入 → ${exchangeName(query.route.high)} 卖出`,
            clear: { route: undefined },
          },
        ]),
    ...(query.minNet > 0 ? [{ key: 'min', text: `净价差 ≥ ${pctText(query.minNet)}`, clear: { minNet: 0 } }] : []),
  ]
  return (
    <section aria-label="筛选条件" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-end gap-3">
        <Select
          label="交易对"
          value={query.symbol}
          any="全部交易对"
          options={symbols.map((symbol) => ({ value: symbol, label: symbol }))}
          onChange={(symbol) => {
            change({ symbol })
          }}
        />
        <Select
          label="交易所（任一腿）"
          value={query.exchange}
          any="全部交易所"
          options={exchanges.map((exchange) => ({ value: exchange, label: exchangeName(exchange) }))}
          onChange={(exchange) => {
            // An exchange and a route do not combine: choosing one lets go of the other.
            change({ exchange, route: undefined })
          }}
        />
        <label className="flex flex-col gap-1 text-xs text-text-3">
          最小净价差
          <select
            className={SELECT}
            value={String(query.minNet)}
            onChange={(event) => {
              change({ minNet: Number(event.target.value) })
            }}
          >
            {minimums.map((minimum) => (
              <option key={minimum} value={String(minimum)}>
                {minimum === 0 ? '不限' : `≥ ${pctText(minimum)}`}
              </option>
            ))}
          </select>
        </label>
        <SegmentedControl
          label="时间窗口"
          name="arbitrage-window"
          value={String(query.hours)}
          options={WINDOWS.map((hours) => ({ value: String(hours), label: `${String(hours)} 小时` }))}
          onChange={(value) => {
            change({ hours: WINDOWS.find((hours) => String(hours) === value) ?? query.hours })
          }}
        />
      </div>
      {hasConditions(query) && (
        <div className="flex flex-wrap items-center gap-2">
          <ul aria-label="当前条件" className="flex flex-wrap gap-2">
            {chips.map((chip) => (
              <li key={chip.key}>
                <button
                  type="button"
                  aria-label={`清除条件：${chip.text}`}
                  onClick={() => {
                    change(chip.clear)
                  }}
                  className="hover:bg-ink-3 inline-flex h-7 items-center gap-1 rounded-control bg-ink-2 px-2 text-xs text-text-1"
                >
                  {chip.text}
                  <XIcon size={12} aria-hidden="true" />
                </button>
              </li>
            ))}
          </ul>
          <Button
            size="sm"
            variant="ghost"
            onClick={() => {
              onQuery({ symbol: undefined, exchange: undefined, route: undefined, minNet: 0, hours: query.hours })
            }}
          >
            清除全部条件
          </Button>
        </div>
      )}
    </section>
  )
}
