import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import {
  Delta,
  EmptyState,
  ErrorState,
  FreshnessStamp,
  KeyValueList,
  Notice,
  Num,
  Panel,
  SegmentedControl,
  SeverityMark,
  Sparkline,
  StatStrip,
  Switch,
  Table,
  Tabs,
  Tag,
  ToleranceBand,
} from '@/shared/ui'

// Props that keep their identity between renders, as a parent's memoised values would.
const STATS = [{ label: '待处理', value: '23', note: '严重 2' }]
const ITEMS = [{ key: '触发阈值', value: '2.50%' }]
const OPTIONS = [
  { value: '1m', label: '1m' },
  { value: '5m', label: '5m' },
] as const
const ROWS = [{ name: 'Binance' }]
const COLUMNS = [{ key: 'name', header: '数据源', render: (row: (typeof ROWS)[number]) => row.name }]
const TABS = [{ value: 'a', label: '流水', count: 1, content: '流水内容' }] as const
const READINGS = [{ name: 'OKX', offset: 1, state: 'consensus' }] as const
const TREND = [1, 2, 3]
const ICON = <svg />
const ignore = (): void => undefined
const rowKey = (row: (typeof ROWS)[number]): string => row.name

// Not compiled, so every render hands each component new elements with equal props: the components
// themselves must keep what they show.
function Gallery(): React.JSX.Element {
  'use no memo'
  return (
    <>
      <Num value={1} unit="USDT" />
      <Delta value={1} />
      <Tag tone="ok" dot>
        采纳
      </Tag>
      <SeverityMark severity="high" />
      <FreshnessStamp freshness="stale" age="2 分钟前" source="6 源" />
      <Panel title="面板" question="问题" tools="工具">
        内容
      </Panel>
      <StatStrip stats={STATS} />
      <KeyValueList items={ITEMS} />
      <Notice tone="brand" icon={ICON} title="标题">
        说明
      </Notice>
      <EmptyState title="空" action="动作">
        说明
      </EmptyState>
      <ErrorState title="失败" onRetry={ignore}>
        说明
      </ErrorState>
      <Switch label="开关" checked onChange={ignore} />
      <SegmentedControl label="周期" name="gallery-period" value="1m" options={OPTIONS} onChange={ignore} />
      <Table caption="表" columns={COLUMNS} rows={ROWS} rowKey={rowKey} empty="无" />
      <Tabs value="a" onChange={ignore} items={TABS} />
      <ToleranceBand tolerance={8} label="容差带" readings={READINGS} />
      <Sparkline values={TREND} label="走势" />
    </>
  )
}

describe('re-rendering a segmented control with some props changed', () => {
  it('follows the new label and value, keeping the options', () => {
    const { rerender } = render(
      <SegmentedControl label="周期" name="partial" value="1m" options={OPTIONS} onChange={ignore} />,
    )
    rerender(<SegmentedControl label="K 线周期" name="partial" value="1m" options={OPTIONS} onChange={ignore} />)
    expect(screen.getByRole('group', { name: 'K 线周期' })).toBeInTheDocument()
    rerender(<SegmentedControl label="K 线周期" name="partial" value="5m" options={OPTIONS} onChange={ignore} />)
    expect(screen.getByRole('radio', { name: '5m' })).toBeChecked()
  })
})

describe('re-rendering the components with the same props', () => {
  it('keeps everything they show', () => {
    const { rerender, container } = render(<Gallery />)
    const before = container.innerHTML
    rerender(<Gallery />)
    rerender(<Gallery />)

    expect(container.innerHTML).toBe(before)
    expect(screen.getByRole('table', { name: '表' })).toBeInTheDocument()
    expect(screen.getByRole('switch', { name: '开关' })).toBeChecked()
  })
})
