import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import {
  Caveat,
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
  type BandReading,
} from '@/shared/ui'

const READINGS: readonly BandReading[] = [
  { name: 'Binance', offset: 0.85, state: 'consensus' },
  { name: 'OKX', offset: -0.39, state: 'consensus' },
  { name: 'Bybit', offset: 1.14, state: 'consensus' },
  { name: 'Kraken', offset: 6.43, state: 'drift' },
  { name: 'Bitget', offset: 30, state: 'quarantine' },
]

describe('readings', () => {
  it('Num writes the number with its unit set apart', () => {
    render(<Num value={67412.5} unit="USDT" size="readout" />)
    expect(screen.getByText('67,412.50')).toHaveTextContent('67,412.50USDT')
    expect(screen.getByText('USDT')).toHaveClass('text-text-3')
  })

  it('Num without a unit is just the number', () => {
    const { container } = render(<Num value={2184} digits={0} size="stat" />)
    expect(container).toHaveTextContent(/^2,184$/)
  })

  it('Delta carries an arrow and a sign besides the colour, and none for a flat change', () => {
    const { container } = render(
      <>
        <Delta value={0.82} />
        <Delta value={-1.32} />
        <Delta value={0.001} unit="" />
      </>,
    )
    const [up, down, flat] = [...container.children]
    expect(up).toHaveTextContent('▲ +0.82%')
    expect(up).toHaveClass('text-up-fg')
    expect(down).toHaveTextContent('▼ −1.32%')
    expect(down).toHaveClass('text-down-fg')
    expect(flat).toHaveTextContent(/^0\.00$/)
    expect(flat).toHaveClass('text-text-2')
  })

  it('Tag shows its words, with a dot when asked', () => {
    const { container } = render(
      <>
        <Tag tone="ok" dot>
          实时订阅
        </Tag>
        <Tag>中性</Tag>
        <Tag tone="critical">严重</Tag>
      </>,
    )
    // Meanings are soft tints with their text tone; only critical is a solid fill.
    expect(screen.getByText('实时订阅')).toHaveClass('bg-tint-consensus', 'text-consensus-fg')
    expect(screen.getByText('严重')).toHaveClass('bg-critical', 'text-on-critical')
    expect(container.querySelectorAll('[aria-hidden="true"]')).toHaveLength(1)
    expect(screen.getByText('中性')).toHaveClass('text-text-2')
  })

  it('Caveat keeps its words in the body tone and the colour on a small mark, and is live when asked', () => {
    const { container } = render(
      <>
        <Caveat>读数已过时</Caveat>
        <Caveat live>保存后生效</Caveat>
      </>,
    )
    expect(screen.getByText('读数已过时').closest('p')).toHaveClass('text-text-2')
    expect(container.querySelectorAll('svg.text-warning-fg[aria-hidden="true"]')).toHaveLength(2)
    expect(screen.getByRole('status')).toHaveTextContent('保存后生效')
  })

  it('SeverityMark names each level in words', () => {
    render(
      <>
        <SeverityMark severity="critical" />
        <SeverityMark severity="high" />
        <SeverityMark severity="medium" />
        <SeverityMark severity="low" />
      </>,
    )
    expect(['严重', '高', '中', '低'].map((word) => screen.getByText(word).className.includes('before:'))).toEqual([
      true,
      true,
      true,
      true,
    ])
  })

  it('FreshnessStamp says when the data is late, lost or polled, and where it came from', () => {
    const { container } = render(
      <>
        <FreshnessStamp freshness="fresh" age="3 秒前" source="10 源" />
        <FreshnessStamp freshness="stale" age="2 分钟前" />
        <FreshnessStamp freshness="lost" age="14:02 起" />
        <FreshnessStamp freshness="polling" age="12 秒前" />
      </>,
    )
    expect([...container.children].map((stamp) => stamp.textContent)).toEqual([
      '3 秒前· 10 源',
      '已延迟 ·2 分钟前',
      '已失联 ·14:02 起',
      '轮询中 ·12 秒前',
    ])
  })
})

describe('structure', () => {
  it('Panel is a region named by its title, with its question and tools', () => {
    render(
      <Panel title="数据管道" question="每段同一口径" tools={<button type="button">刷新</button>} primary>
        <p>内容</p>
      </Panel>,
    )
    const region = screen.getByRole('region', { name: '数据管道' })
    expect(within(region).getByText('每段同一口径')).toBeInTheDocument()
    expect(within(region).getByRole('button', { name: '刷新' })).toBeInTheDocument()
  })

  it('Panel sets itself apart by elevation, not a border, and a primary panel by a larger title', () => {
    render(
      <>
        <Panel title="主问题" primary>
          <p>内容</p>
        </Panel>
        <Panel title="旁证">
          <p>内容</p>
        </Panel>
      </>,
    )
    const primary = screen.getByRole('region', { name: '主问题' })
    const ordinary = screen.getByRole('region', { name: '旁证' })
    for (const region of [primary, ordinary]) {
      expect(region).toHaveClass('shadow-panel')
      expect([...region.classList].filter((name) => name.startsWith('border'))).toEqual([])
    }
    expect(within(primary).getByRole('heading', { name: '主问题' })).toHaveClass('text-lg')
    expect(within(ordinary).getByRole('heading', { name: '旁证' })).not.toHaveClass('text-lg')
  })

  it('Panel can run its content to the edges', () => {
    render(
      <Panel title="源对比" padding="none">
        <p>表格</p>
      </Panel>,
    )
    expect(screen.getByText('表格').parentElement).toHaveClass('min-w-0')
    expect(screen.getByText('表格').parentElement).not.toHaveClass('px-[18px]')
  })

  it('StatStrip lists each figure as a term and its value', () => {
    render(
      <StatStrip
        stats={[
          { label: '当前机会', value: '4', note: '共 6 对' },
          { label: '待处理', value: '23' },
        ]}
      />,
    )
    expect(screen.getByText('当前机会').tagName).toBe('DT')
    expect(screen.getByText('4').tagName).toBe('DD')
    expect(screen.getByText('共 6 对')).toBeInTheDocument()
  })

  it('KeyValueList pairs each label with its value', () => {
    render(<KeyValueList items={[{ key: '触发阈值', value: '2.50% / 5 分钟' }]} />)
    expect(screen.getByText('触发阈值').tagName).toBe('DT')
    expect(screen.getByText('2.50% / 5 分钟').tagName).toBe('DD')
  })

  it('Notice leads with its point, and can do without a title or an icon', () => {
    const { container } = render(
      <>
        <Notice tone="warning" icon={<svg />} title="Flink 作业重启中">
          质量评分延迟约 40 秒。
        </Notice>
        <Notice>只是一句说明。</Notice>
      </>,
    )
    expect(container.children[0]).toHaveTextContent('Flink 作业重启中：质量评分延迟约 40 秒。')
    expect(container.children[1]).toHaveTextContent(/^只是一句说明。$/)
  })

  it('EmptyState and ErrorState say what happened and offer the next step [A-W7-42→M69]', async () => {
    const onRetry = vi.fn<() => void>()
    const { rerender } = render(
      <>
        <EmptyState title="当前没有待处理的预警" action={<button type="button">前往预警中心</button>}>
          新的预警会出现在这里。
        </EmptyState>
        <ErrorState title="行情加载失败" onRetry={onRetry}>
          已显示的数据保留。
        </ErrorState>
      </>,
    )
    expect(screen.getByText('新的预警会出现在这里。')).toBeInTheDocument()
    expect(screen.getByRole('alert')).toHaveTextContent('行情加载失败已显示的数据保留。')
    await userEvent.click(screen.getByRole('button', { name: '重试' }))
    expect(onRetry).toHaveBeenCalledOnce()

    rerender(
      <>
        <EmptyState title="空" />
        <ErrorState title="失败" onRetry={onRetry} retrying />
        <ErrorState title="无法重试" />
      </>,
    )
    expect(screen.getByRole('button', { name: '正在重试…' })).toBeDisabled()
    expect(screen.getAllByRole('alert')[1]).not.toContainElement(screen.queryByRole('button', { name: '重试' }))
  })
})

describe('controls', () => {
  it('Switch is a named switch that reports its new state', async () => {
    const onChange = vi.fn<(checked: boolean) => void>()
    const { rerender } = render(<Switch label="实时订阅" checked={false} onChange={onChange} />)
    const control = screen.getByRole('switch', { name: '实时订阅' })
    expect(control).not.toBeChecked()
    await userEvent.click(control)
    expect(onChange).toHaveBeenCalledWith(true)

    rerender(<Switch label="实时订阅" checked onChange={onChange} disabled showLabel />)
    expect(screen.getByRole('switch', { name: '实时订阅' })).toBeDisabled()
    expect(screen.getByText('实时订阅')).not.toHaveClass('sr-only')
  })

  it('SegmentedControl is a named group of radios', async () => {
    const onChange = vi.fn<(value: '1m' | '5m') => void>()
    render(
      <SegmentedControl
        label="K 线周期"
        name="period"
        value="1m"
        options={[
          { value: '1m', label: '1m' },
          { value: '5m', label: '5m' },
        ]}
        onChange={onChange}
      />,
    )
    const group = screen.getByRole('group', { name: 'K 线周期' })
    expect(within(group).getByRole('radio', { name: '1m' })).toBeChecked()
    await userEvent.click(within(group).getByRole('radio', { name: '5m' }))
    expect(onChange).toHaveBeenCalledWith('5m')
  })

  it('Tabs shows one panel at a time and reports the chosen tab', async () => {
    const onChange = vi.fn<(value: 'a' | 'b') => void>()
    const items = [
      { value: 'a', label: '隔离流水', count: 5, content: <p>流水</p> },
      { value: 'b', label: '跨源可疑事件', content: <p>可疑</p> },
    ] as const
    const { rerender } = render(<Tabs value="a" onChange={onChange} items={items} />)
    expect(screen.getByRole('tab', { name: /^隔离流水\s*5$/ })).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByRole('tabpanel')).toHaveTextContent('流水')

    await userEvent.click(screen.getByRole('tab', { name: '跨源可疑事件' }))
    expect(onChange).toHaveBeenCalledWith('b')
    rerender(<Tabs value="b" onChange={onChange} items={items} />)
    expect(screen.getByRole('tabpanel')).toHaveTextContent('可疑')
  })
})

describe('Table', () => {
  const rows = [
    { name: 'Binance', price: 67418.2 },
    { name: 'Kraken', price: 67455.6 },
  ]
  const columns = [
    { key: 'name', header: '数据源', render: (row: (typeof rows)[number]) => row.name },
    { key: 'price', header: '报价', align: 'end' as const, render: (row: (typeof rows)[number]) => String(row.price) },
  ]

  it('is a captioned table whose numbers align right and whose open row is marked', () => {
    render(
      <Table caption="各数据源报价" columns={columns} rows={rows} rowKey={(row) => row.name} selectedKey="Kraken" />,
    )
    const table = screen.getByRole('table', { name: '各数据源报价' })
    expect(within(table).getByRole('columnheader', { name: '报价' })).toHaveClass('text-right')
    expect(within(table).getByRole('cell', { name: '67455.6' })).toHaveClass('text-right')
    const [, binance, kraken] = within(table).getAllByRole('row')
    expect(binance).not.toHaveAttribute('aria-current')
    expect(kraken).toHaveAttribute('aria-current', 'true')
  })

  it('says so when there are no rows', () => {
    render(<Table caption="空表" columns={columns} rows={[]} rowKey={(row) => row.name} empty={<p>暂无数据源</p>} />)
    expect(screen.getByRole('cell', { name: '暂无数据源' })).toHaveAttribute('colspan', '2')
  })
})

describe('charts', () => {
  it('Sparkline gives assistive technology its summary and hides the drawing', () => {
    const { container } = render(<Sparkline values={[1, 3, 2, 5]} tone="up" label="走势上涨" />)
    expect(screen.getByText('走势上涨')).toHaveClass('sr-only')
    expect(container.querySelector('svg')).toHaveAttribute('aria-hidden', 'true')
    expect(container.querySelectorAll('path')).toHaveLength(2)
  })

  it('Sparkline draws a flat series and draws nothing for no data', () => {
    const { container, rerender } = render(<Sparkline values={[4, 4, 4]} label="持平" />)
    expect(container.querySelector('circle')).toHaveAttribute('cy', '16')
    rerender(<Sparkline values={[]} label="无数据" />)
    expect(container.querySelector('path')).toBeNull()
  })

  it('ToleranceBand names every reading, marks the quarantined one hollow and keeps labels apart', () => {
    const { container } = render(<ToleranceBand tolerance={8} label="容差 ±8 bps：5 个源" readings={READINGS} />)
    expect(screen.getByText('容差 ±8 bps：5 个源')).toHaveClass('sr-only')
    const names = [...container.querySelectorAll('text')].map((text) => text.textContent)
    expect(names).toEqual(expect.arrayContaining(['Binance', 'OKX', 'Bybit', 'Kraken', 'Bitget', '−8', '+8', 'bps']))
    expect(container.querySelector('rect.stroke-quarantine-fg')).toHaveAttribute('fill', 'none')
    // Binance, OKX and Bybit sit within 2 bps of each other: their names are pushed apart, not stacked.
    const placed = [...container.querySelectorAll('text')]
      .filter((text) => ['Binance', 'OKX', 'Bybit'].includes(text.textContent))
      .map((text) => ({ x: Number(text.getAttribute('x')), half: ((text.textContent ?? '').length * 6.2) / 2 }))
      .toSorted((a, b) => a.x - b.x)
    for (let i = 1; i < placed.length; i += 1) {
      const left = placed[i - 1]
      const right = placed[i]
      expect(left === undefined || right === undefined || right.x - right.half >= left.x + left.half).toBe(true)
    }
    expect(container.querySelectorAll('path.stroke-rule-strong').length).toBeGreaterThan(0)
  })

  it('ToleranceBand in its compact form has no labels', () => {
    const { container } = render(
      <ToleranceBand
        compact
        tolerance={8}
        label="Kraken 偏离 6.43 bps"
        readings={[{ name: 'Kraken', offset: 6.43, state: 'drift' }]}
      />,
    )
    expect(container.querySelectorAll('text')).toHaveLength(0)
  })
})
