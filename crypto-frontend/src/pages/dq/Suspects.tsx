import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'

import { sigmaTone, SUSPECT_HOURS, SUSPECT_MIN_SIGMA, type SuspectSnapshot } from '@/domains/dq'
import { failureText } from '@/shared/lib/errors'
import { Button, Caveat, Notice, Table } from '@/shared/ui'

import { countText, priceText, sigmaText, timeText } from './format'

const SIGMA_CLASS = {
  high: 'font-semibold text-critical-fg',
  notable: 'text-warning-fg',
  plain: 'text-text-1',
} as const

export interface SuspectsProps {
  snapshot: SuspectSnapshot | undefined
  /** The account may not read the suspects. */
  denied: boolean
  failed: boolean
  error: unknown
  fetching: boolean
  /** When the shown suspects were read; with `failed`, they are kept from before. */
  readAt: string | undefined
  source: string | undefined
  onSource: (source: string | undefined) => void
  onRetry: () => void
}

/**
 * Prices an exchange reported far from the consensus of the others. Its failures stay here: the
 * quarantine above does not depend on it.
 */
export function Suspects(props: SuspectsProps): React.JSX.Element {
  const { snapshot, source } = props
  if (props.denied) {
    return (
      <Notice tone="warning" icon={<WarningIcon size={16} />} title="无权读取跨源可疑数据">
        隔离明细与处置状态不受影响。权限调整后点「重新检查可疑数据权限」。
        <Button size="sm" variant="ghost" disabled={props.fetching} onClick={props.onRetry}>
          重新检查可疑数据权限
        </Button>
      </Notice>
    )
  }
  if (snapshot === undefined) {
    return props.failed ? (
      <Notice tone="warning" icon={<WarningIcon size={16} />} title="跨源可疑数据暂不可用（不影响隔离主数据）">
        {failureText(props.error)}
        <Button size="sm" variant="ghost" disabled={props.fetching} onClick={props.onRetry}>
          重试
        </Button>
      </Notice>
    ) : (
      <p aria-busy="true" className="py-6 text-sm text-text-3">
        正在读取跨源可疑数据…
      </p>
    )
  }
  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-text-2">
        CrossSourceValidator 交叉证伪：最近 {String(SUSPECT_HOURS)} 小时、偏离共识 ≥ {String(SUSPECT_MIN_SIGMA)}σ
        的报价。点选来源只看该来源。
      </p>
      {props.failed && <Caveat>可疑数据刷新失败，保留上次快照（{props.readAt ?? '—'}）。</Caveat>}
      {snapshot.sources.length > 0 && (
        <ul aria-label="可疑来源" className="flex flex-wrap gap-2">
          {snapshot.sources.map((each) => (
            <li key={each.source}>
              <button
                type="button"
                aria-pressed={source === each.source}
                onClick={() => {
                  props.onSource(source === each.source ? undefined : each.source)
                }}
                className="hover:bg-ink-3 inline-flex h-8 items-center gap-2 rounded-control bg-ink-2 px-3 text-xs text-text-1 aria-pressed:bg-tint-brand aria-pressed:text-brand"
              >
                <span className="font-semibold">{each.source}</span>
                <span>{countText(each.count)} 次</span>
                <span className="tabular">最大 {sigmaText(each.maxSigma)}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <Table
        caption="跨源可疑事件"
        rows={snapshot.rows}
        rowKey={(row) => row.key}
        empty={
          <p className="px-3.5 py-6 text-sm text-text-3">
            最近 {String(SUSPECT_HOURS)} 小时无 ≥ {String(SUSPECT_MIN_SIGMA)}σ 的跨源偏离事件（数据稀疏是常态）。
          </p>
        }
        columns={[
          { key: 'symbol', header: '交易对', render: (row) => row.symbol ?? '—' },
          { key: 'source', header: '可疑来源', render: (row) => row.source ?? '—' },
          { key: 'source-median', header: '来源中位价', align: 'end', render: (row) => priceText(row.sourceMedian) },
          { key: 'consensus', header: '共识中位价', align: 'end', render: (row) => priceText(row.consensusMedian) },
          {
            key: 'sigma',
            header: '偏离',
            align: 'end',
            render: (row) => <span className={SIGMA_CLASS[sigmaTone(row.sigma)]}>{sigmaText(row.sigma)}</span>,
          },
          { key: 'at', header: '时间', render: (row) => timeText(row.at) },
        ]}
      />
    </div>
  )
}
