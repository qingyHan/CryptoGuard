import { BellIcon } from '@phosphor-icons/react/dist/csr/Bell'
import { InfoIcon } from '@phosphor-icons/react/dist/csr/Info'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useState, type ReactNode } from 'react'

import { formatSigned } from '@/shared/lib/format'

import {
  Badge,
  Button,
  ConfirmDialog,
  Delta,
  EmptyState,
  ErrorState,
  FreshnessStamp,
  IconButton,
  Kbd,
  KeyValueList,
  Menu,
  MenuContent,
  MenuItem,
  MenuTrigger,
  Notice,
  Num,
  PageHeader,
  Panel,
  PasswordField,
  SegmentedControl,
  SeverityMark,
  Sparkline,
  StatStrip,
  Switch,
  Table,
  Tabs,
  Tag,
  TextField,
  ToleranceBand,
  type BandReading,
} from '@/shared/ui'

/*
 * Every value on this page is an example chosen to show the components in their states; none of it
 * comes from the backend. The page exists so the design can be reviewed in the real build, in both
 * themes and both densities (04 §9).
 */

interface ExampleSource {
  name: string
  price: number
  offset: number
  latencyMs: number
  weight: number
  state: BandReading['state']
}

const SOURCES: readonly ExampleSource[] = [
  { name: 'Binance', price: 67418.2, offset: 0.85, latencyMs: 42, weight: 1, state: 'consensus' },
  { name: 'OKX', price: 67409.8, offset: -0.39, latencyMs: 58, weight: 1, state: 'consensus' },
  { name: 'Bybit', price: 67420.1, offset: 1.14, latencyMs: 65, weight: 0.8, state: 'consensus' },
  { name: 'Coinbase', price: 67401.0, offset: -1.7, latencyMs: 110, weight: 0.8, state: 'consensus' },
  { name: 'Kraken', price: 67455.6, offset: 6.43, latencyMs: 240, weight: 0.5, state: 'drift' },
  { name: 'Bitget', price: 67486.9, offset: 11.06, latencyMs: 380, weight: 0, state: 'quarantine' },
]

const STATE_TAG = {
  consensus: <Tag tone="ok">采纳</Tag>,
  drift: <Tag tone="warning">漂移 · 降权</Tag>,
  quarantine: <Tag tone="quarantine">隔离 · 越界</Tag>,
} as const

const TREND = [66650, 66720, 66690, 66810, 66780, 66920, 67010, 66960, 67120, 67080, 67240, 67310, 67280, 67412]

const SWATCHES: readonly { name: string; className: string }[] = [
  { name: 'ink-0 页面', className: 'bg-ink-0' },
  { name: 'ink-1 面板', className: 'bg-ink-1' },
  { name: 'ink-2 抬升', className: 'bg-ink-2' },
  { name: 'brand 交互', className: 'bg-brand' },
  { name: 'consensus 共识', className: 'bg-consensus' },
  { name: 'warning 警告 / 漂移', className: 'bg-warning' },
  { name: 'high 高', className: 'bg-high' },
  { name: 'critical 严重', className: 'bg-critical' },
  { name: 'quarantine 隔离', className: 'bg-quarantine' },
  { name: 'up 上涨', className: 'bg-up' },
  { name: 'down 下跌', className: 'bg-down' },
  { name: 'info 提示', className: 'bg-info' },
]

function Section({ title, children }: { title: string; children: ReactNode }): React.JSX.Element {
  return (
    <section className="flex flex-col gap-4 border-t border-rule pt-6">
      <h2 className="text-md font-semibold text-text-1">{title}</h2>
      {children}
    </section>
  )
}

/** The design system on one page: tokens, readings, panels, controls and states. */
export function DesignPage(): React.JSX.Element {
  const [period, setPeriod] = useState<'1m' | '5m' | '15m' | '1h'>('15m')
  const [tab, setTab] = useState<'stream' | 'suspicious'>('stream')
  const [live, setLive] = useState(true)
  const [confirmOpen, setConfirmOpen] = useState(false)

  return (
    <div className="flex w-full flex-col gap-8 px-4 pt-6 pb-16 md:px-7">
      <PageHeader
        title="设计走查"
        question="设计系统的令牌与组件，在两种主题和两种密度下核对。页面上的数值均为示例。"
        actions={<Tag tone="brand">示例数据</Tag>}
      />

      <Section title="色彩">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-6">
          {SWATCHES.map((swatch) => (
            <div key={swatch.name} className="flex flex-col gap-2">
              <span className={`h-12 rounded-control border border-rule ${swatch.className}`} />
              <span className="text-xs text-text-2">{swatch.name}</span>
            </div>
          ))}
        </div>
      </Section>

      <Section title="读数与标记">
        <div className="flex flex-wrap items-end gap-8">
          <Num value={67412.5} unit="USDT" size="readout" />
          <Num value={2184} digits={0} unit="条/秒" size="stat" />
          <div className="flex flex-col gap-1 text-sm">
            <Delta value={0.82} />
            <Delta value={-1.32} />
            <Delta value={0.001} />
          </div>
          <Sparkline values={TREND} tone="up" width={160} height={40} label="示例走势，上涨" />
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Tag>中性</Tag>
          <Tag tone="brand">品牌</Tag>
          <Tag tone="ok" dot>
            实时订阅
          </Tag>
          <Tag tone="warning">漂移</Tag>
          <Tag tone="high">高</Tag>
          <Tag tone="critical">严重 2</Tag>
          <Tag tone="quarantine">隔离中</Tag>
          <Tag tone="info">提示</Tag>
          <Badge>运维</Badge>
        </div>
        <div className="flex flex-wrap items-center gap-6">
          <SeverityMark severity="critical" />
          <SeverityMark severity="high" />
          <SeverityMark severity="medium" />
          <SeverityMark severity="low" />
          <FreshnessStamp freshness="fresh" age="3 秒前" source="10 源" />
          <FreshnessStamp freshness="stale" age="2 分钟前" />
          <FreshnessStamp freshness="polling" age="12 秒前" />
          <FreshnessStamp freshness="lost" age="14:02 起" />
        </div>
      </Section>

      <Section title="统计条">
        <StatStrip
          stats={[
            { label: '当前机会', value: '4', note: '净价差 > 0 · 共 6 对' },
            {
              label: '净价差中位数',
              value: <Num value={8.8} digits={1} unit="bps" />,
              note: '已扣手续费、滑点与资金费',
            },
            { label: '待处理预警', value: '23', note: '严重 2 · 高 7' },
            { label: '24h 涨跌', value: <Delta value={0.82} />, note: '融合价' },
          ]}
        />
      </Section>

      <Section title="面板与容差带">
        <div className="grid gap-4 xl:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
          <Panel
            title="融合行情与源一致性"
            question="融合价取各源加权中位数，偏离超出容差的源被隔离"
            primary
            padding="none"
            tools={
              <>
                <FreshnessStamp freshness="fresh" age="实时推送" source="6 源" />
                <SegmentedControl
                  label="K 线周期"
                  name="design-period"
                  value={period}
                  options={[
                    { value: '1m', label: '1m' },
                    { value: '5m', label: '5m' },
                    { value: '15m', label: '15m' },
                    { value: '1h', label: '1h' },
                  ]}
                  onChange={setPeriod}
                />
              </>
            }
          >
            <div className="flex flex-col gap-4 px-[18px] pt-4">
              <div className="flex flex-wrap items-end gap-7">
                <div className="flex flex-col gap-1.5">
                  <span className="text-xs text-text-2">BTC-USDT · 融合价</span>
                  <Num value={67412.5} unit="USDT" size="readout" />
                </div>
                <KeyValueList
                  items={[
                    { key: '采纳源', value: '4 / 6' },
                    { key: '最大偏离', value: '11.06 bps' },
                  ]}
                />
              </div>
              <ToleranceBand
                tolerance={8}
                label="容差 ±8 bps：6 个源，4 个采纳，1 个漂移，1 个隔离"
                readings={SOURCES.map((source) => ({ name: source.name, offset: source.offset, state: source.state }))}
              />
            </div>
            <Table
              caption="各数据源报价与融合状态"
              rows={SOURCES}
              rowKey={(source) => source.name}
              selectedKey="Kraken"
              columns={[
                { key: 'name', header: '数据源', render: (source) => source.name },
                {
                  key: 'price',
                  header: '报价',
                  align: 'end',
                  render: (source) => <Num value={source.price} digits={1} />,
                },
                {
                  key: 'offset',
                  header: '偏离 bps',
                  align: 'end',
                  render: (source) => formatSigned(source.offset),
                },
                {
                  key: 'latency',
                  header: '事件延迟',
                  align: 'end',
                  render: (source) => `${String(source.latencyMs)} ms`,
                },
                { key: 'state', header: '融合状态', render: (source) => STATE_TAG[source.state] },
              ]}
            />
          </Panel>
          <div className="flex flex-col gap-4">
            <Panel title="紧凑容差带" question="表格行与脉搏条中的用法">
              {SOURCES.slice(3).map((source) => (
                <div key={source.name} className="grid grid-cols-[72px_minmax(0,1fr)] items-center gap-3 text-sm">
                  <span className="text-text-2">{source.name}</span>
                  <ToleranceBand
                    compact
                    tolerance={8}
                    label={`${source.name} 偏离 ${String(source.offset)} bps`}
                    readings={[{ name: source.name, offset: source.offset, state: source.state }]}
                  />
                </div>
              ))}
            </Panel>
            <Panel title="空与错" padding="none">
              <EmptyState title="当前没有待处理的预警" action={<Button size="sm">前往预警中心</Button>}>
                新的预警命中规则后会出现在这里。
              </EmptyState>
              <ErrorState title="行情加载失败" onRetry={() => undefined}>
                已显示的数据保留在上次更新的时间；可以稍后重试。
              </ErrorState>
            </Panel>
          </div>
        </div>
      </Section>

      <Section title="提示">
        <div className="grid gap-3 lg:grid-cols-2">
          <Notice icon={<InfoIcon size={16} />} title="说明">
            融合价为加权中位数，不随上方勾选变化。
          </Notice>
          <Notice tone="brand" icon={<BellIcon size={16} />} title="有 3 条新预警">
            点击载入，不打断当前查看。
          </Notice>
          <Notice tone="warning" icon={<WarningIcon size={16} />} title="Flink 作业重启中">
            质量评分延迟约 40 秒；采集与写入不受影响。
          </Notice>
          <Notice tone="critical" icon={<WarningIcon size={16} />} title="整所暂停 Bitget">
            影响 12 个交易对的采集，融合价将由其余 5 源计算。
          </Notice>
        </div>
      </Section>

      <Section title="控件">
        <div className="flex flex-wrap items-center gap-3">
          <Button variant="primary">确认</Button>
          <Button>解除</Button>
          <Button variant="ghost">在 K 线看这一刻</Button>
          <Button size="sm">刷新</Button>
          <Button variant="primary" size="lg">
            登录
          </Button>
          <Button disabled>不可用</Button>
          <IconButton label="通知中心">
            <BellIcon size={18} aria-hidden="true" />
          </IconButton>
          <Switch label="实时订阅" checked={live} onChange={setLive} showLabel />
          <span className="flex items-center gap-1">
            <Kbd>Ctrl</Kbd>
            <Kbd>K</Kbd>
          </span>
          <Menu>
            <MenuTrigger>更多操作</MenuTrigger>
            <MenuContent>
              <MenuItem onClick={() => undefined}>标为已读</MenuItem>
              <MenuItem
                onClick={() => {
                  setConfirmOpen(true)
                }}
              >
                释放人工接管…
              </MenuItem>
            </MenuContent>
          </Menu>
        </div>
        <div className="grid max-w-2xl gap-4 sm:grid-cols-2">
          <TextField label="交易对" defaultValue="BTC-USDT" />
          <TextField label="持续时间" defaultValue="3" error="后端校验：持续时间不得小于 10 秒" />
          <PasswordField label="密码" defaultValue="example" />
        </div>
        <div className="rounded-panel border border-rule bg-ink-1">
          <Tabs
            value={tab}
            onChange={setTab}
            items={[
              {
                value: 'stream',
                label: '隔离流水',
                count: 5,
                content: <p className="px-[18px] py-4 text-sm text-text-2">隔离流水的表格在这里。</p>,
              },
              {
                value: 'suspicious',
                label: '跨源可疑事件',
                count: 2,
                content: <p className="px-[18px] py-4 text-sm text-text-2">跨源可疑事件在这里。</p>,
              },
            ]}
          />
        </div>
      </Section>

      <ConfirmDialog
        open={confirmOpen}
        onOpenChange={setConfirmOpen}
        title="释放人工接管"
        description="采集器将恢复自动处置。"
        confirmLabel="释放人工接管"
        onConfirm={() => {
          setConfirmOpen(false)
        }}
      />
    </div>
  )
}
