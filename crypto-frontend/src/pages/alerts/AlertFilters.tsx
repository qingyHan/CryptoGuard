import { XIcon } from '@phosphor-icons/react/dist/csr/X'

import {
  ALERT_TYPES,
  alertTypeText,
  hasConditions,
  PAGE_SIZES,
  SEVERITY_TEXT,
  type AlertQuery,
  type AlertSeverity,
  type AlertSort,
  type ReadFilter,
  type SinceFilter,
} from '@/domains/alerts'
import { Button } from '@/shared/ui'

const SELECT =
  'h-8 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1 focus:border-brand focus:outline-none'

const READ_TEXT: Readonly<Record<ReadFilter, string>> = { unread: '未读', read: '已读' }
const SINCE_TEXT: Readonly<Record<SinceFilter, string>> = { '1h': '近 1 小时', '24h': '近 24 小时', '7d': '近 7 天' }
const SORT_TEXT: Readonly<Record<AlertSort, string>> = {
  'trigger_time.desc': '触发时间：新 → 旧',
  'trigger_time.asc': '触发时间：旧 → 新',
  'severity.desc': '严重度：高 → 低',
  'created_at.desc': '记录时间：新 → 旧',
}
const SEVERITIES: readonly AlertSeverity[] = ['critical', 'high', 'medium', 'low']
const SORTS: readonly AlertSort[] = ['trigger_time.desc', 'trigger_time.asc', 'severity.desc', 'created_at.desc']

interface SelectProps<T extends string> {
  label: string
  value: T | undefined
  /** The choice that means no condition; absent when one of `options` must be chosen. */
  any?: string
  options: readonly { value: T; label: string }[]
  onChange: (value: T | undefined) => void
}

function Select<T extends string>({ label, value, any, options, onChange }: SelectProps<T>): React.JSX.Element {
  return (
    <label className="flex flex-col gap-1 text-xs text-text-3">
      {label}
      <select
        className={SELECT}
        value={value ?? ''}
        onChange={(event) => {
          onChange(options.find((option) => option.value === event.target.value)?.value)
        }}
      >
        {any !== undefined && <option value="">{any}</option>}
        {options.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  )
}

export interface AlertFiltersProps {
  query: AlertQuery
  /** The pairs offered as conditions on the symbol. */
  symbols: readonly string[]
  /** A new query; conditions apply at once, and any change but paging goes back to page 1. */
  onQuery: (query: AlertQuery) => void
}

/** The list's conditions: each applies as soon as it is chosen, and is written to the address. */
export function AlertFilters({ query, symbols, onQuery }: AlertFiltersProps): React.JSX.Element {
  const change = (next: Partial<AlertQuery>): void => {
    onQuery({ ...query, ...next, page: 1 })
  }
  const pairs = query.symbol === undefined || symbols.includes(query.symbol) ? symbols : [query.symbol, ...symbols]
  const chips: { key: string; text: string; clear: Partial<AlertQuery> }[] = [
    ...(query.symbol === undefined ? [] : [{ key: 'symbol', text: query.symbol, clear: { symbol: undefined } }]),
    ...(query.type === undefined ? [] : [{ key: 'type', text: alertTypeText(query.type), clear: { type: undefined } }]),
    ...(query.severity === undefined
      ? []
      : [{ key: 'severity', text: `严重度 ${SEVERITY_TEXT[query.severity]}`, clear: { severity: undefined } }]),
    ...(query.read === undefined ? [] : [{ key: 'read', text: READ_TEXT[query.read], clear: { read: undefined } }]),
    ...(query.since === undefined
      ? []
      : [{ key: 'since', text: SINCE_TEXT[query.since], clear: { since: undefined } }]),
  ]
  return (
    <div className="flex flex-col gap-3">
      <fieldset className="flex flex-wrap items-end gap-3">
        <legend className="sr-only">筛选预警</legend>
        <Select
          label="交易对"
          value={query.symbol}
          any="全部交易对"
          options={pairs.map((symbol) => ({ value: symbol, label: symbol }))}
          onChange={(symbol) => {
            change({ symbol })
          }}
        />
        <Select
          label="类型"
          value={query.type}
          any="全部类型"
          options={ALERT_TYPES.map((type) => ({ value: type, label: alertTypeText(type) }))}
          onChange={(type) => {
            change({ type })
          }}
        />
        <Select
          label="严重度"
          value={query.severity}
          any="全部严重度"
          options={SEVERITIES.map((severity) => ({ value: severity, label: SEVERITY_TEXT[severity] }))}
          onChange={(severity) => {
            change({ severity })
          }}
        />
        <Select
          label="阅读状态"
          value={query.read}
          any="全部"
          options={(['unread', 'read'] as const).map((read) => ({ value: read, label: READ_TEXT[read] }))}
          onChange={(read) => {
            change({ read })
          }}
        />
        <Select
          label="触发时间"
          value={query.since}
          any="不限"
          options={(['1h', '24h', '7d'] as const).map((since) => ({ value: since, label: SINCE_TEXT[since] }))}
          onChange={(since) => {
            change({ since })
          }}
        />
        <Select
          label="排序"
          value={query.sort}
          options={SORTS.map((sort) => ({ value: sort, label: SORT_TEXT[sort] }))}
          onChange={(sort) => {
            change({ sort: sort ?? 'trigger_time.desc' })
          }}
        />
        <Select
          label="每页"
          value={String(query.size)}
          options={PAGE_SIZES.map((size) => ({ value: String(size), label: `${String(size)} 条` }))}
          onChange={(size) => {
            change({ size: PAGE_SIZES.find((each) => String(each) === size) ?? 20 })
          }}
        />
      </fieldset>
      {hasConditions(query) && (
        <ul aria-label="已生效的筛选条件" className="flex flex-wrap items-center gap-2">
          {chips.map((chip) => (
            <li key={chip.key}>
              <button
                type="button"
                aria-label={`清除条件：${chip.text}`}
                onClick={() => {
                  change(chip.clear)
                }}
                className="hover:bg-ink-3 inline-flex h-7 items-center gap-1.5 rounded-control bg-ink-2 px-2.5 text-xs text-text-1"
              >
                {chip.text}
                <XIcon size={12} aria-hidden="true" />
              </button>
            </li>
          ))}
          <li>
            <Button
              size="sm"
              variant="ghost"
              onClick={() => {
                change({ symbol: undefined, type: undefined, severity: undefined, read: undefined, since: undefined })
              }}
            >
              清空筛选
            </Button>
          </li>
        </ul>
      )}
    </div>
  )
}
