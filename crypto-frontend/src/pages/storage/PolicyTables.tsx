import { Fragment } from 'react'

import {
  bytesText,
  JOB_STATUS_TEXT,
  JOB_TYPE_TEXT,
  policiesByStore,
  type JobStatus,
  type LifecycleJob,
  type RetentionPolicy,
} from '@/domains/storage'
import { Button, KeyValueList, Table, Tag } from '@/shared/ui'

import { timeText } from './format'

/** `CLICKHOUSE_DWD_TRADE_NORM` → `DWD_TRADE_NORM`; a layer of no known store keeps its whole name. */
const layerName = (layer: string): string => layer.replace(/^(CLICKHOUSE|LAKEHOUSE|MYSQL)_/i, '')

const flagText = (value: boolean | undefined): string => (value === undefined ? '—' : value ? '是' : '否')

export interface PolicyTablesProps {
  policies: readonly RetentionPolicy[]
  /** Who may change a policy now; undefined hides the 「编辑」 action. */
  onEdit: ((policy: RetentionPolicy) => void) | undefined
  busy: boolean
}

/** The retention policies by store: how long each layer keeps and whether the clean-up runs for it. */
export function PolicyTables({ policies, onEdit, busy }: PolicyTablesProps): React.JSX.Element {
  const groups = policiesByStore(policies)
  return (
    <div className="flex flex-col gap-5">
      <p className="text-xs text-text-3">
        这里只控制治理任务的保留天数与启停；表级 TTL、压缩、归档和执行时段由部署配置维护。禁用此任务不关闭数据库自身
        TTL。
      </p>
      {groups.length === 0 ? (
        <p className="text-sm text-text-3">后端未返回任何保留策略。</p>
      ) : (
        groups.map((group) => (
          <div key={group.store} className="@container flex flex-col gap-2">
            <h3 className="text-sm font-medium text-text-1">
              {group.store}
              <span className="ml-2 text-xs font-normal text-text-3">{group.policies.length} 个层</span>
            </h3>
            <div className="overflow-hidden rounded-panel border border-rule">
              <Table
                caption={`${group.store} 保留策略`}
                rows={group.policies}
                rowKey={(policy) => String(policy.id)}
                columns={[
                  {
                    key: 'layer',
                    header: '层',
                    fill: true,
                    // The group names the store, so the layer goes without its prefix, and wraps rather than
                    // being cut: on a phone the cut names all read the same.
                    render: (policy) => (
                      <span className="block font-mono text-xs break-words whitespace-normal" title={policy.layer}>
                        {layerName(policy.layer)
                          .split('_')
                          .map((part, index) => (
                            // A line may break after each underscore, between the words of the name.
                            <Fragment key={`${part}-${String(index)}`}>
                              {index > 0 && (
                                <>
                                  _<wbr />
                                </>
                              )}
                              {part}
                            </Fragment>
                          ))}
                      </span>
                    ),
                  },
                  {
                    key: 'ttl',
                    header: '保留天数',
                    align: 'end',
                    render: (policy) => (
                      <span className="tabular">
                        {policy.ttlDays === undefined ? '—' : `${String(policy.ttlDays)} 天`}
                      </span>
                    ),
                  },
                  {
                    key: 'enabled',
                    header: '清理',
                    render: (policy) => (
                      <Tag tone={policy.enabled ? 'ok' : 'neutral'}>{policy.enabled ? '启用' : '停用'}</Tag>
                    ),
                  },
                  {
                    key: 'deploy',
                    header: '压缩 / 归档 / 执行时段',
                    hideBelow: '4xl',
                    render: (policy) => (
                      <span className="text-xs text-text-2">
                        {policy.compressCodec ?? '—'} / {flagText(policy.archiveEnabled)} / {policy.activeWindow ?? '—'}
                      </span>
                    ),
                  },
                  {
                    key: 'updated',
                    header: '最后修改',
                    hideBelow: '5xl',
                    render: (policy) => (
                      <span className="text-xs text-text-2 tabular">
                        {timeText(policy.updatedAt)}
                        {policy.updatedBy === undefined ? '' : ` · 用户 ${String(policy.updatedBy)}`}
                      </span>
                    ),
                  },
                  ...(onEdit === undefined
                    ? []
                    : [
                        {
                          key: 'edit',
                          header: <span className="sr-only">操作</span>,
                          align: 'end' as const,
                          render: (policy: RetentionPolicy) => (
                            <Button
                              size="sm"
                              variant="action"
                              disabled={busy}
                              aria-label={`编辑 ${policy.layer}`}
                              onClick={() => {
                                onEdit(policy)
                              }}
                            >
                              编辑
                            </Button>
                          ),
                        },
                      ]),
                ]}
              />
            </div>
          </div>
        ))
      )}
    </div>
  )
}

const JOB_TONE: Readonly<Record<JobStatus, 'ok' | 'critical' | 'warning' | 'info'>> = {
  success: 'ok',
  failed: 'critical',
  running: 'warning',
  unknown: 'info',
}

export function JobStatusTag({ job }: { job: LifecycleJob }): React.JSX.Element {
  return <Tag tone={JOB_TONE[job.status]}>{JOB_STATUS_TEXT[job.status]}</Tag>
}

const jobTypeText = (job: LifecycleJob): string =>
  job.jobType === undefined ? '—' : (JOB_TYPE_TEXT[job.jobType] ?? job.jobType)

/** The latest clean-up run, as the backend reports it; what it does not measure is not shown as zero. */
export function JobFacts({ job }: { job: LifecycleJob }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-3">
      <KeyValueList
        layout="columns"
        items={[
          { key: '状态', value: <JobStatusTag job={job} /> },
          { key: '作业类型', value: jobTypeText(job) },
          ...(job.attemptCount === undefined ? [] : [{ key: '执行轮次', value: String(job.attemptCount) }]),
          {
            key: '触发方式',
            value:
              job.triggerMode === 'scheduled'
                ? '定时'
                : job.triggerMode === 'manual'
                  ? '手动'
                  : (job.triggerMode ?? '—'),
          },
          { key: '开始', value: <span className="tabular">{timeText(job.startAt)}</span> },
          { key: '结束', value: <span className="tabular">{timeText(job.endAt)}</span> },
          {
            key: '确认删除文件量',
            value: (
              <span className="tabular">{job.reclaimedBytes === undefined ? '—' : bytesText(job.reclaimedBytes)}</span>
            ),
          },
          ...(job.bytesBefore === undefined && job.bytesAfter === undefined
            ? []
            : [
                {
                  key: '库表用量 清理前 / 后',
                  value: (
                    <span className="tabular">
                      {bytesText(job.bytesBefore)} / {bytesText(job.bytesAfter)}
                    </span>
                  ),
                },
              ]),
          { key: 'Job ID', value: <span className="font-mono text-xs break-all">{job.jobId ?? '—'}</span> },
        ]}
      />
      {job.errorSummary !== undefined && (
        <p className="rounded-control bg-tint-critical px-3 py-2 text-sm break-words text-critical-fg">
          {job.errorSummary}
        </p>
      )}
      <p className="text-xs text-text-3">中断的任务会自动重跑，可能重复清理；以下删除量仅统计最近一次执行。</p>
      <p className="text-xs text-text-3">
        「确认删除文件量」只统计 Lakehouse 实际删除的文件；MySQL 与 ClickHouse 的删除不计入，ClickHouse
        的空间由后台回收。
      </p>
    </div>
  )
}
