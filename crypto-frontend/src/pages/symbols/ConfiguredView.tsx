import { useState } from 'react'

import { PAGE_SIZES, type ConfiguredQuery, type SymbolConfig, type SymbolPage } from '@/domains/symbols'
import { failureText } from '@/shared/lib/errors'
import { formatNumber } from '@/shared/lib/format'
import { Button, ErrorState, SelectField, Switch, Table, Tag, TextField } from '@/shared/ui'

import { priceRangeText, timeText } from './format'

export interface ConfiguredViewProps {
  query: ConfiguredQuery
  onQuery: (query: ConfiguredQuery) => void
  page: SymbolPage | undefined
  failed: boolean
  error: unknown
  fetching: boolean
  onRetry: () => void
  /** Rows chosen for a batch, by id; kept to the rows shown. */
  selected: ReadonlySet<number>
  onSelect: (ids: ReadonlySet<number>) => void
  /** Rows whose switch is being applied, with the state asked for. */
  switching: ReadonlyMap<number, boolean>
  busy: boolean
  onToggle: (config: SymbolConfig, isActive: boolean) => void
  onEdit: (config: SymbolConfig) => void
  onRemove: (configs: readonly SymbolConfig[]) => void
}

function Filters({ query, onQuery }: Pick<ConfiguredViewProps, 'query' | 'onQuery'>): React.JSX.Element {
  const [keyword, setKeyword] = useState(query.keyword ?? '')
  return (
    <search aria-label="筛选已入池交易对">
      <form
        onSubmit={(event) => {
          event.preventDefault()
          onQuery({ ...query, keyword: keyword.trim() === '' ? undefined : keyword.trim().toUpperCase(), page: 1 })
        }}
        className="flex flex-wrap items-end gap-3"
      >
        <TextField
          label="交易对"
          placeholder="如 BTC"
          value={keyword}
          onChange={(event) => {
            setKeyword(event.target.value)
          }}
          className="w-40"
        />
        <Button type="submit">搜索</Button>
        <SelectField
          label="状态"
          value={query.status}
          any="全部状态"
          options={[
            { value: 'active', label: '已启用' },
            { value: 'inactive', label: '已停用' },
          ]}
          onChange={(status) => {
            onQuery({ ...query, status, page: 1 })
          }}
        />
        <SelectField
          label="每页"
          value={String(query.size)}
          options={PAGE_SIZES.map((size) => ({ value: String(size), label: `${String(size)} 条` }))}
          onChange={(size) => {
            onQuery({ ...query, size: PAGE_SIZES.find((each) => String(each) === size) ?? query.size, page: 1 })
          }}
        />
      </form>
    </search>
  )
}

/** The configured pairs, a page at a time: each row's switch, its collection and price rules, and its actions. */
export function ConfiguredView(props: ConfiguredViewProps): React.JSX.Element {
  const { query, page, selected, switching } = props
  const rows = page?.rows ?? []
  const shownSelection = rows.filter((row) => selected.has(row.id))
  const allSelected = rows.length > 0 && shownSelection.length === rows.length
  const pages = page === undefined ? undefined : Math.max(1, Math.ceil(page.total / query.size))
  const toggleRow = (id: number): void => {
    const next = new Set(selected)
    if (next.has(id)) next.delete(id)
    else next.add(id)
    props.onSelect(next)
  }
  return (
    <div className="flex flex-col gap-4">
      <Filters key={query.keyword ?? ''} query={query} onQuery={props.onQuery} />
      {page === undefined ? (
        props.failed ? (
          <ErrorState title="已入池交易对读取失败" onRetry={props.onRetry} retrying={props.fetching}>
            {failureText(props.error)}
          </ErrorState>
        ) : (
          <p aria-busy="true" className="py-6 text-sm text-text-3">
            正在读取已入池交易对…
          </p>
        )
      ) : (
        <>
          {props.failed && (
            <p className="text-sm text-warning-fg">
              刷新失败，下面是上次读到的列表：{failureText(props.error)}
              <Button size="sm" variant="ghost" disabled={props.fetching} onClick={props.onRetry}>
                重试
              </Button>
            </p>
          )}
          <div className="flex flex-wrap items-center gap-3">
            <Button
              size="sm"
              variant="ghost"
              disabled={shownSelection.length === 0 || props.busy}
              onClick={() => {
                props.onRemove(shownSelection)
              }}
            >
              删除选中（{String(shownSelection.length)}）
            </Button>
            <span className="text-xs text-text-3">选择只针对本页。</span>
          </div>
          <Table
            caption="已入池交易对"
            rows={rows}
            rowKey={(row) => String(row.id)}
            empty={
              <p className="px-3.5 py-6 text-sm text-text-3">
                {query.keyword !== undefined || query.status !== undefined
                  ? '当前条件没有匹配的交易对。'
                  : '当前没有交易对配置，可新增或从候选中导入。'}
              </p>
            }
            columns={[
              {
                key: 'select',
                header: (
                  <input
                    type="checkbox"
                    aria-label="选择本页全部交易对"
                    checked={allSelected}
                    onChange={() => {
                      props.onSelect(allSelected ? new Set() : new Set(rows.map((row) => row.id)))
                    }}
                  />
                ),
                render: (row) => (
                  <input
                    type="checkbox"
                    aria-label={`选择 ${row.symbol}`}
                    checked={selected.has(row.id)}
                    onChange={() => {
                      toggleRow(row.id)
                    }}
                  />
                ),
              },
              {
                key: 'symbol',
                header: '交易对',
                render: (row) => (
                  <span className="flex flex-col">
                    <span className="font-medium text-text-1">{row.symbol}</span>
                    {row.displayName !== undefined && row.displayName !== row.symbol && (
                      <span className="text-xs text-text-3">{row.displayName}</span>
                    )}
                  </span>
                ),
              },
              {
                key: 'currencies',
                header: '基础 / 计价',
                render: (row) => `${row.baseCurrency ?? '—'} / ${row.quoteCurrency ?? '—'}`,
                hideBelow: '3xl',
              },
              {
                key: 'active',
                header: '启用',
                render: (row) => {
                  const asked = switching.get(row.id)
                  return (
                    <Switch
                      label={`${row.symbol} 启用状态`}
                      checked={asked ?? row.isActive === true}
                      disabled={asked !== undefined}
                      onChange={(next) => {
                        props.onToggle(row, next)
                      }}
                    />
                  )
                },
              },
              {
                key: 'collect',
                header: '采集',
                render: (row) => (row.collectEnabled === true ? <Tag tone="ok">采集中</Tag> : <Tag>不采集</Tag>),
              },
              {
                key: 'price',
                header: '价格区间',
                align: 'end',
                render: (row) => priceRangeText(row),
                hideBelow: '4xl',
              },
              {
                key: 'precision',
                header: '精度',
                align: 'end',
                render: (row) => (row.pricePrecision === undefined ? '—' : `${String(row.pricePrecision)} 位`),
                hideBelow: '5xl',
              },
              { key: 'created', header: '创建时间', render: (row) => timeText(row.createdAt), hideBelow: '6xl' },
              {
                key: 'actions',
                header: <span className="sr-only">操作</span>,
                render: (row) => (
                  <span className="flex gap-1">
                    <Button size="sm" variant="action" disabled={props.busy} onClick={() => props.onEdit(row)}>
                      编辑
                    </Button>
                    <Button size="sm" variant="action" disabled={props.busy} onClick={() => props.onRemove([row])}>
                      删除
                    </Button>
                  </span>
                ),
              },
            ]}
          />
          {pages !== undefined && page.total > 0 && (
            <nav aria-label="分页" className="flex flex-wrap items-center justify-end gap-3 text-sm text-text-2">
              <span>
                共 {formatNumber(page.total, 0)} 个 · 第 {query.page} / {pages} 页
              </span>
              <Button
                size="sm"
                disabled={query.page <= 1}
                onClick={() => {
                  props.onQuery({ ...query, page: query.page - 1 })
                }}
              >
                上一页
              </Button>
              <Button
                size="sm"
                disabled={query.page >= pages}
                onClick={() => {
                  props.onQuery({ ...query, page: query.page + 1 })
                }}
              >
                下一页
              </Button>
            </nav>
          )}
        </>
      )}
    </div>
  )
}
