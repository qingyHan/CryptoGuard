import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'

import {
  alertMutations,
  alertQueries,
  channelStateText,
  channelText,
  DELIVERY_TEXT,
  routingHealthText,
  routingStateOf,
  SEVERITY_TEXT,
  type NotificationRule,
} from '@/domains/alerts'
import { isAccessDenied, useView } from '@/shared/lib/errors'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, ConfirmDialog, Notice, SeverityMark, StatStrip, Table, Tag } from '@/shared/ui'

import { localTime } from './format'
import { RuleDialog } from './RuleDialog'

const pad = (hour: number): string => `${String(hour).padStart(2, '0')}:00`

/** An event handler that runs `work` and lets it finish on its own; `work` reports its own outcome. */
const later = (work: () => Promise<unknown>) => (): void => {
  void work()
}

/** Whether an action's failure means the account may not do it. */
const deniedText = (error: unknown, otherwise: string): string =>
  isAccessDenied(error) ? '当前账号无权执行此操作' : otherwise

function RulesSection({ platform }: { platform: Platform }): React.JSX.Element {
  const client = useQueryClient()
  const rules = useView(useQuery(alertQueries.rules(platform)))
  const save = useMutation(alertMutations.saveRule(platform))
  const remove = useMutation(alertMutations.removeRule(platform))
  const [editing, setEditing] = useState<NotificationRule | 'new' | undefined>(undefined)
  const [removing, setRemoving] = useState<NotificationRule | undefined>(undefined)
  const [notice, setNotice] = useState<string | undefined>(undefined)
  const refresh = async (): Promise<void> => {
    await Promise.all([
      client.invalidateQueries({ queryKey: alertQueries.rules(platform).queryKey }),
      client.invalidateQueries({ queryKey: alertQueries.overview(platform).queryKey }),
    ])
  }

  return (
    <section aria-labelledby="routing-rules" className="flex flex-col gap-3">
      <div className="flex items-center justify-between gap-3">
        <h3 id="routing-rules" className="text-md font-semibold text-text-1">
          路由规则
        </h3>
        <Button
          size="sm"
          disabled={rules.denied}
          onClick={() => {
            setEditing('new')
          }}
        >
          新建规则
        </Button>
      </div>
      {notice !== undefined && <output className="text-sm text-text-2">{notice}</output>}
      {rules.denied ? (
        <Notice tone="warning">无权读取路由规则。</Notice>
      ) : rules.data === undefined ? (
        <p className="text-sm text-text-3">{rules.failed ? '路由规则暂不可用。' : '读取中…'}</p>
      ) : (
        <Table
          caption="路由规则"
          rows={rules.data}
          rowKey={(rule) => String(rule.id)}
          empty={<p className="px-3.5 py-6 text-sm text-text-3">还没有规则：站内通知照常送达，外部渠道不发送。</p>}
          columns={[
            { key: 'name', header: '名称', render: (rule) => rule.name },
            {
              key: 'symbol',
              header: '交易对',
              render: (rule) => (rule.symbolPattern === '*' ? '全部' : rule.symbolPattern),
            },
            { key: 'severity', header: '最低严重度', render: (rule) => SEVERITY_TEXT[rule.severityMin] },
            { key: 'channel', header: '渠道', render: (rule) => channelText(rule.channel) },
            { key: 'quiet', header: '静默时段', render: (rule) => (rule.quietHoursMuted ? '静音' : '照常发送') },
            { key: 'rate', header: '每小时上限', align: 'end', render: (rule) => String(rule.maxPerHour) },
            {
              key: 'enabled',
              header: '状态',
              render: (rule) => (rule.enabled ? <Tag tone="ok">启用</Tag> : <Tag>停用</Tag>),
            },
            {
              key: 'actions',
              header: <span className="sr-only">操作</span>,
              render: (rule) => (
                <div className="flex justify-end gap-1">
                  <Button
                    size="sm"
                    variant="action"
                    onClick={() => {
                      setEditing(rule)
                    }}
                  >
                    编辑
                  </Button>
                  <Button
                    size="sm"
                    variant="action"
                    onClick={() => {
                      setRemoving(rule)
                    }}
                  >
                    删除
                  </Button>
                </div>
              ),
            },
          ]}
        />
      )}
      <RuleDialog
        open={editing !== undefined}
        rule={editing === 'new' ? undefined : editing}
        pending={save.isPending}
        onOpenChange={(open) => {
          if (!open) setEditing(undefined)
        }}
        onSave={async (rule) => {
          try {
            const saved = await save.mutateAsync(rule)
            setNotice(`规则「${saved.name}」已保存`)
            setEditing(undefined)
          } catch (error) {
            setNotice(deniedText(error, '规则保存失败，请稍后重试'))
          } finally {
            await refresh()
          }
        }}
      />
      <ConfirmDialog
        open={removing !== undefined}
        onOpenChange={(open) => {
          if (!open) setRemoving(undefined)
        }}
        title="删除路由规则"
        description={`删除规则「${removing?.name ?? ''}」后，匹配它的预警不再发送到该渠道。`}
        confirmLabel="删除"
        pending={remove.isPending}
        onConfirm={later(async () => {
          if (removing?.id === undefined) return
          try {
            await remove.mutateAsync(removing.id)
            setNotice(`规则「${removing.name}」已删除`)
          } catch (error) {
            setNotice(deniedText(error, '规则删除失败，请稍后重试'))
          } finally {
            setRemoving(undefined)
            await refresh()
          }
        })}
      />
    </section>
  )
}

/**
 * Where alert notifications went and how they are routed: delivery health, the channels, quiet hours,
 * symbols that alert too often, recent deliveries, and the reader's routing rules. Reading again never
 * resends anything; only the explicit retry does.
 */
export function RoutingPanel({ platform }: { platform: Platform }): React.JSX.Element {
  const client = useQueryClient()
  const query = useQuery(alertQueries.overview(platform))
  const overview = useView(query)
  const state = routingStateOf({
    denied: overview.denied,
    failed: overview.failed,
    hasData: overview.data !== undefined,
    loading: query.isFetching,
  })
  const markRead = useMutation(alertMutations.markNotificationRead(platform))
  const retry = useMutation(alertMutations.retryFailedNotifications(platform))
  const [notice, setNotice] = useState<string | undefined>(undefined)
  const reload = async (): Promise<void> => {
    await client.invalidateQueries({ queryKey: alertQueries.overview(platform).queryKey })
  }
  const data = overview.data

  return (
    <div className="flex flex-col gap-6">
      <section aria-labelledby="routing-overview" aria-busy={state === 'loading'} className="flex flex-col gap-4">
        <div className="flex flex-wrap items-center gap-3">
          <h3 id="routing-overview" className="text-md font-semibold text-text-1">
            投递概况
          </h3>
          <Tag tone={state === 'ready' ? 'ok' : state === 'loading' ? 'neutral' : 'warning'}>
            {routingHealthText(state, data?.summary)}
          </Tag>
          <div className="ml-auto flex gap-2">
            {state !== 'denied' && (
              <Button size="sm" variant="ghost" onClick={() => void reload()}>
                重新读取
              </Button>
            )}
            {state === 'ready' && data !== undefined && data.summary.retryBacklog > 0 && (
              <Button
                size="sm"
                disabled={retry.isPending}
                onClick={later(async () => {
                  try {
                    const outcome = await retry.mutateAsync()
                    setNotice(`已重试 ${String(outcome.scanned)} 条，成功 ${String(outcome.delivered)} 条`)
                    await reload()
                  } catch (error) {
                    setNotice(deniedText(error, '重试失败投递未完成，请稍后再试'))
                  }
                })}
              >
                重试失败投递
              </Button>
            )}
          </div>
        </div>
        {notice !== undefined && <output className="text-sm text-text-2">{notice}</output>}
        {state === 'denied' && <Notice tone="warning">无权读取通知路由，请确认登录状态和访问权限。</Notice>}
        {state === 'error' && (
          <Notice tone="warning">通知路由概况暂不可用。「重新读取」只刷新概况，不会重发通知。</Notice>
        )}
        {state === 'degraded' && <Notice tone="warning">刷新失败，以下为上次成功读取的数据。</Notice>}
        {state === 'loading' && data === undefined && <p className="text-sm text-text-3">正在读取通知路由概况…</p>}
        {data !== undefined && state !== 'denied' && (
          <>
            <StatStrip
              stats={[
                { label: '最近投递成功', value: formatNumber(data.summary.delivered, 0) },
                { label: '待读通知', value: formatNumber(data.summary.unread, 0) },
                { label: '失败', value: formatNumber(data.summary.failed, 0) },
                {
                  label: '已放弃',
                  value:
                    data.summary.deadLettered === undefined ? '未提供' : formatNumber(data.summary.deadLettered, 0),
                },
                { label: '跳过', value: formatNumber(data.summary.skipped, 0) },
                { label: '重试积压', value: formatNumber(data.summary.retryBacklog, 0) },
                { label: '等待发送', value: formatNumber(data.summary.pending, 0) },
              ]}
            />
            <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-2">
              <div>
                <dt className="text-xs text-text-3">订阅交易对</dt>
                <dd className="text-text-1">
                  {data.subscriptions.length === 0 ? '未配置订阅' : data.subscriptions.join('、')}
                </dd>
              </div>
              <div>
                <dt className="text-xs text-text-3">渠道</dt>
                <dd className="flex flex-wrap gap-1.5">
                  {data.channels.map((channel) => (
                    <Tag key={channel.channel} tone={channel.enabled ? 'ok' : 'neutral'}>
                      {channelText(channel.channel)} · {channelStateText(channel.status)}
                    </Tag>
                  ))}
                </dd>
              </div>
              <div>
                <dt className="text-xs text-text-3">静默时段（UTC）</dt>
                <dd className="text-text-1">
                  {data.quietHours === undefined || !data.quietHours.enabled
                    ? '未启用'
                    : `${pad(data.quietHours.startHourUtc)}–${pad(data.quietHours.endHourUtc)}，${data.quietHours.active ? '生效中' : '未生效'}`}
                </dd>
              </div>
              <div>
                <dt className="text-xs text-text-3">疲劳交易对</dt>
                <dd className="text-text-1">
                  {data.fatiguedSymbols.length === 0 ? '无' : data.fatiguedSymbols.join('、')}
                </dd>
              </div>
              <div>
                <dt className="text-xs text-text-3">路由规则</dt>
                <dd className="text-text-1">
                  {data.ruleCount} 条，{data.enabledRuleCount} 条启用
                </dd>
              </div>
            </dl>
            <Table
              caption="最近投递"
              rows={data.deliveries}
              rowKey={(delivery) => String(delivery.id)}
              empty={<p className="px-3.5 py-6 text-sm text-text-3">最近没有投递记录。</p>}
              columns={[
                { key: 'symbol', header: '交易对', render: (delivery) => delivery.symbol ?? '—' },
                {
                  key: 'severity',
                  header: '严重度',
                  render: (delivery) =>
                    delivery.severity === undefined ? '未知' : <SeverityMark severity={delivery.severity} />,
                },
                { key: 'status', header: '投递', render: (delivery) => DELIVERY_TEXT[delivery.status] },
                { key: 'channel', header: '渠道', render: (delivery) => channelText(delivery.channel) },
                { key: 'reason', header: '原因', render: (delivery) => delivery.reason ?? '—' },
                {
                  key: 'time',
                  header: '时间',
                  render: (delivery) => (delivery.createdAt === undefined ? '时间未知' : localTime(delivery.createdAt)),
                },
                {
                  key: 'actions',
                  header: <span className="sr-only">操作</span>,
                  render: (delivery) =>
                    delivery.status === 'delivered' && delivery.channel === 'IN_APP_WEBSOCKET' ? (
                      <Button
                        size="sm"
                        variant="action"
                        disabled={markRead.isPending}
                        onClick={later(async () => {
                          try {
                            await markRead.mutateAsync(delivery.id)
                            setNotice('通知已读')
                            await reload()
                          } catch (error) {
                            setNotice(deniedText(error, '通知已读失败'))
                          }
                        })}
                      >
                        已读
                      </Button>
                    ) : null,
                },
              ]}
            />
          </>
        )}
      </section>
      {state !== 'denied' && <RulesSection platform={platform} />}
    </div>
  )
}
