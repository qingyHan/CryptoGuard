import { useState } from 'react'

import { exchangeLabel, type Candidate, type CandidateQuery, type QuoteCurrency } from '@/domains/symbols'
import { failureText } from '@/shared/lib/errors'
import { Button, ErrorState, SelectField, Switch, Table, Tag, TextField } from '@/shared/ui'

export interface CandidatesViewProps {
  query: CandidateQuery
  onQuery: (query: CandidateQuery) => void
  candidates: readonly Candidate[] | undefined
  /** Shown while the candidates are being read again: none are offered for import meanwhile. */
  fetching: boolean
  failed: boolean
  error: unknown
  onRetry: () => void
  quoteCurrencies: readonly QuoteCurrency[]
  /** Candidates chosen for import, by pair; kept to the rows shown. */
  selected: ReadonlySet<string>
  onSelect: (symbols: ReadonlySet<string>) => void
  switching: ReadonlySet<string>
  busy: boolean
  onToggle: (candidate: Candidate, enabled: boolean) => void
  onImport: (candidates: readonly Candidate[]) => void
}

function Filters(props: Pick<CandidatesViewProps, 'query' | 'onQuery' | 'quoteCurrencies'>): React.JSX.Element {
  const { query, onQuery } = props
  const [keyword, setKeyword] = useState(query.keyword ?? '')
  const quotes = [
    ...props.quoteCurrencies.map((quote) => ({
      value: quote.quoteCurrency,
      label: `${quote.quoteCurrency}（${quote.symbolCount === undefined ? '—' : String(quote.symbolCount)}）`,
    })),
    ...(query.quoteCurrency !== undefined &&
    !props.quoteCurrencies.some((quote) => quote.quoteCurrency === query.quoteCurrency)
      ? [{ value: query.quoteCurrency, label: query.quoteCurrency }]
      : []),
  ]
  return (
    <search aria-label="筛选候选交易对">
      <form
        onSubmit={(event) => {
          event.preventDefault()
          onQuery({ ...query, keyword: keyword.trim() === '' ? undefined : keyword.trim().toUpperCase() })
        }}
        className="flex flex-wrap items-end gap-3"
      >
        <TextField
          label="关键词"
          placeholder="交易对或币种"
          value={keyword}
          onChange={(event) => {
            setKeyword(event.target.value)
          }}
          className="w-40"
        />
        <Button type="submit">搜索</Button>
        <SelectField
          label="计价货币"
          value={query.quoteCurrency}
          any="全部计价货币"
          options={quotes}
          onChange={(quoteCurrency) => {
            onQuery({ ...query, quoteCurrency })
          }}
        />
        <SelectField
          label="至少几个交易所"
          value={String(query.minExchanges)}
          options={[1, 2, 3, 4, 5].map((count) => ({ value: String(count), label: `${String(count)} 个` }))}
          onChange={(count) => {
            onQuery({ ...query, minExchanges: Number(count ?? 1) })
          }}
        />
        <SelectField
          label="范围"
          value={query.onlyMissing ? 'missing' : 'all'}
          options={[
            { value: 'missing', label: '仅未入池' },
            { value: 'all', label: '全部候选' },
          ]}
          onChange={(scope) => {
            onQuery({ ...query, onlyMissing: scope !== 'all' })
          }}
        />
      </form>
    </search>
  )
}

/** The exchanges that list a candidate: those where the listing is on, solid; the rest outlined. */
function Exchanges({ candidate }: { candidate: Candidate }): React.JSX.Element {
  return (
    <span className="flex flex-wrap gap-1">
      {candidate.allExchanges.map((exchange) =>
        candidate.activeExchanges.includes(exchange) ? (
          <Tag key={exchange} tone="ok">
            {exchangeLabel(exchange)}
          </Tag>
        ) : (
          <span
            key={exchange}
            title="该交易所的映射已停用"
            className="inline-flex h-[22px] items-center rounded-control border border-rule px-2 text-xs text-text-3"
          >
            {exchangeLabel(exchange)}
          </span>
        ),
      )}
    </span>
  )
}

/**
 * Candidates from the exchange mapping centre: how many exchanges list each and where the listing is on,
 * its switch in the mapping centre, and a choice to import. While they are read again the list and the
 * choice are cleared, so nothing chosen from an older list is imported.
 */
export function CandidatesView(props: CandidatesViewProps): React.JSX.Element {
  const { candidates, selected } = props
  const rows = props.fetching ? [] : (candidates ?? [])
  const chosen = rows.filter((row) => selected.has(row.symbol))
  const allChosen = rows.length > 0 && chosen.length === rows.length
  const toggleRow = (symbol: string): void => {
    const next = new Set(selected)
    if (next.has(symbol)) next.delete(symbol)
    else next.add(symbol)
    props.onSelect(next)
  }
  return (
    <div className="flex flex-col gap-4">
      <Filters
        key={props.query.keyword ?? ''}
        query={props.query}
        onQuery={props.onQuery}
        quoteCurrencies={props.quoteCurrencies}
      />
      {props.failed && !props.fetching ? (
        <ErrorState title="候选池读取失败" onRetry={props.onRetry}>
          {failureText(props.error)}
        </ErrorState>
      ) : (
        <div aria-busy={props.fetching} className="flex flex-col gap-4">
          <div className="flex flex-wrap items-center gap-3">
            <Button
              size="sm"
              variant="primary"
              disabled={chosen.length === 0 || props.busy}
              onClick={() => {
                props.onImport(chosen)
              }}
            >
              导入选中（{String(chosen.length)}）
            </Button>
            <span className="text-xs text-text-3">导入的交易对会启用并开始采集。</span>
          </div>
          {props.fetching ? (
            <p className="py-6 text-sm text-text-3">正在读取候选交易对…</p>
          ) : (
            <Table
              caption="候选交易对"
              rows={rows}
              rowKey={(row) => row.symbol}
              empty={<p className="px-3.5 py-6 text-sm text-text-3">没有符合条件的候选交易对。</p>}
              columns={[
                {
                  key: 'select',
                  header: (
                    <input
                      type="checkbox"
                      aria-label="选择全部候选"
                      checked={allChosen}
                      onChange={() => {
                        props.onSelect(allChosen ? new Set() : new Set(rows.map((row) => row.symbol)))
                      }}
                    />
                  ),
                  render: (row) => (
                    <input
                      type="checkbox"
                      aria-label={`选择 ${row.symbol}`}
                      checked={selected.has(row.symbol)}
                      onChange={() => {
                        toggleRow(row.symbol)
                      }}
                    />
                  ),
                },
                { key: 'symbol', header: '交易对', render: (row) => <span className="font-medium">{row.symbol}</span> },
                { key: 'quote', header: '计价货币', render: (row) => row.quoteCurrency ?? '—', hideBelow: '3xl' },
                {
                  key: 'sources',
                  header: '启用 / 上架交易所',
                  align: 'end',
                  render: (row) => `${String(row.activeExchanges.length)} / ${String(row.allExchanges.length)}`,
                },
                {
                  key: 'exchanges',
                  header: '交易所',
                  render: (row) => <Exchanges candidate={row} />,
                  hideBelow: '4xl',
                },
                {
                  key: 'enabled',
                  header: '映射启用',
                  render: (row) => (
                    <Switch
                      label={`${row.symbol} 映射启用状态`}
                      checked={row.enabled === true}
                      disabled={props.switching.has(row.symbol)}
                      onChange={(next) => {
                        props.onToggle(row, next)
                      }}
                    />
                  ),
                },
              ]}
            />
          )}
        </div>
      )}
    </div>
  )
}
