import { useEffect, useRef, useState } from 'react'

import {
  isFinished,
  JOB_POLL_LIMIT_MS,
  JOB_POLL_MS,
  policiesByStore,
  policyDraftOf,
  policyError,
  policyRisk,
  TTL_MAX_DAYS,
  type LifecycleJob,
  type PolicyDraft,
  type RetentionPolicy,
} from '@/domains/storage'
import { Button, Dialog, Switch, TextField } from '@/shared/ui'

import { JobStatusTag } from './PolicyTables'
import type { StorageActions } from './use-storage-actions'

/** False once the component is gone: an answer that comes after must not move the dialog on. */
function useAlive(): { current: boolean } {
  const alive = useRef(true)
  useEffect(() => {
    alive.current = true
    return () => {
      alive.current = false
    }
  }, [])
  return alive
}

function PolicyForm({
  policy,
  actions,
  onClose,
}: {
  policy: RetentionPolicy
  actions: StorageActions
  onClose: () => void
}): React.JSX.Element {
  const alive = useAlive()
  const [draft, setDraft] = useState<PolicyDraft>(() => policyDraftOf(policy))
  const [tried, setTried] = useState(false)
  const [understood, setUnderstood] = useState(false)
  const [failure, setFailure] = useState<string | undefined>(undefined)
  const error = policyError(draft)
  const risk = error === undefined ? policyRisk(policy, draft) : undefined
  const change = (next: PolicyDraft): void => {
    setDraft(next)
    setUnderstood(false)
  }
  const save = async (): Promise<void> => {
    setTried(true)
    setFailure(undefined)
    if (error !== undefined || (risk !== undefined && !understood)) return
    const outcome = await actions.savePolicy(policy.id, draft)
    if (!alive.current) return
    if (outcome.ok) onClose()
    else if (outcome.reason !== undefined) setFailure(outcome.reason)
  }
  const before = `${policy.ttlDays === undefined ? '—' : `${String(policy.ttlDays)} 天`} · ${policy.enabled ? '启用' : '停用'}`
  const after = `${error === undefined ? `${draft.ttlDays} 天` : '—'} · ${draft.enabled ? '启用' : '停用'}`
  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault()
        void save()
      }}
      className="flex flex-col gap-4 px-5 pt-4 pb-5"
    >
      <p className="font-mono text-sm break-all text-text-1">{policy.layer}</p>
      <TextField
        label={`保留天数（1–${String(TTL_MAX_DAYS)}）`}
        inputMode="numeric"
        value={draft.ttlDays}
        error={tried ? error : undefined}
        onChange={(event) => {
          change({ ...draft, ttlDays: event.target.value })
        }}
        className="w-48"
      />
      <Switch
        label="参与保留期清理"
        showLabel
        checked={draft.enabled}
        onChange={(enabled) => {
          change({ ...draft, enabled })
        }}
      />
      <p className="text-sm text-text-2">
        当前 <span className="text-text-1 tabular">{before}</span> → 修改后{' '}
        <span className="text-text-1 tabular">{after}</span>
      </p>
      {risk !== undefined && (
        <div className="flex flex-col gap-2 rounded-control bg-tint-warning px-3 py-2.5">
          <p className="text-sm text-warning-fg">{risk}</p>
          <label className="inline-flex items-center gap-2 text-sm text-text-1">
            <input
              type="checkbox"
              checked={understood}
              onChange={(event) => {
                setUnderstood(event.target.checked)
              }}
            />
            我已了解，下次清理将删除这些数据
          </label>
          {tried && !understood && <span className="text-xs text-critical-fg">保存前请确认上述影响</span>}
        </div>
      )}
      <p className="text-xs text-text-3">压缩、归档和执行时段由部署配置管理，此处只修改保留天数与清理启停。</p>
      {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
      <div className="flex justify-end gap-2">
        <Button type="button" variant="ghost" disabled={actions.busy} onClick={onClose}>
          取消
        </Button>
        <Button type="submit" variant="primary" disabled={actions.busy}>
          {actions.busy ? '正在保存…' : '保存'}
        </Button>
      </div>
    </form>
  )
}

export function PolicyDialog({
  policy,
  actions,
  onClose,
}: {
  policy: RetentionPolicy | undefined
  actions: StorageActions
  onClose: () => void
}): React.JSX.Element {
  return (
    <Dialog
      open={policy !== undefined}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="编辑保留策略"
      width="md"
    >
      {policy !== undefined && <PolicyForm key={policy.id} policy={policy} actions={actions} onClose={onClose} />}
    </Dialog>
  )
}

type Step = 'scope' | 'preview' | 'execute' | 'result'

const STEPS: readonly { step: Step; label: string }[] = [
  { step: 'scope', label: '范围' },
  { step: 'preview', label: '演练' },
  { step: 'execute', label: '执行' },
]

const CONFIRM_WORD = '清理'

/** `30–730`, or one number when all are the same. */
function daysRange(days: readonly number[]): string {
  const low = Math.min(...days)
  const high = Math.max(...days)
  return low === high ? String(low) : `${String(low)}–${String(high)}`
}

function StepList({ step }: { step: Step }): React.JSX.Element {
  const at = step === 'result' ? STEPS.length : STEPS.findIndex((each) => each.step === step)
  return (
    <ol aria-label="清理步骤" className="flex gap-2 text-xs">
      {STEPS.map((each, index) => (
        <li
          key={each.step}
          aria-current={index === at ? 'step' : undefined}
          className={`flex items-center gap-1.5 rounded-control px-2 py-1 ${
            index === at ? 'bg-tint-brand font-medium text-brand' : index < at ? 'text-text-2' : 'text-text-3'
          }`}
        >
          <span className="tabular">{index + 1}</span>
          {each.label}
        </li>
      ))}
    </ol>
  )
}

const MINUTES = String(JOB_POLL_LIMIT_MS / 60_000)

/** Where a run stands, in words, for the dialog. */
function JobState({
  job,
  following,
  gaveUp,
  refused,
  dryRun,
}: {
  job: LifecycleJob
  following: boolean
  gaveUp: boolean
  refused: boolean
  dryRun: boolean
}): React.JSX.Element {
  const what = dryRun ? '演练' : '清理'
  let text: string
  if (job.status === 'success') text = dryRun ? '演练完成，未删除任何数据。' : '清理请求已执行，数据库空间由后台回收。'
  else if (job.status === 'failed') text = job.errorSummary ?? '作业未全部完成，请查看错误明细。'
  else if (refused) text = `当前账号无权查询作业状态，已停止跟踪；结果请在有权限后到「最新作业」查看。`
  else if (gaveUp) text = `已等待 ${MINUTES} 分钟仍未结束，请稍后在「最新作业」查看结果。`
  else if (following) text = `${what}进行中，每 ${String(JOB_POLL_MS / 1000)} 秒查询一次作业状态…`
  else text = `尚未获得${what}结束的确认，请在「最新作业」查看。`
  return (
    <output className="flex flex-col gap-2">
      <div className="flex items-center gap-2 text-sm text-text-1">
        <JobStatusTag job={job} />
        <span className="font-mono text-xs text-text-3">{job.jobId}</span>
      </div>
      <p className={`text-sm ${job.status === 'failed' ? 'text-critical-fg' : 'text-text-2'}`}>{text}</p>
    </output>
  )
}

function CleanupFlow({
  enabled,
  actions,
  onClose,
}: {
  enabled: readonly RetentionPolicy[]
  actions: StorageActions
  onClose: () => void
}): React.JSX.Element {
  const alive = useAlive()
  const [step, setStep] = useState<Step>('scope')
  const [typed, setTyped] = useState('')
  const [failure, setFailure] = useState<string | undefined>(undefined)
  const shortest = Math.min(...enabled.flatMap((policy) => (policy.ttlDays === undefined ? [] : [policy.ttlDays])))
  const run = async (dryRun: boolean): Promise<void> => {
    setFailure(undefined)
    const outcome = await actions.run(dryRun)
    if (!alive.current) return
    if (outcome.ok) setStep(dryRun ? 'preview' : 'result')
    else if (outcome.reason !== undefined) setFailure(outcome.reason)
  }
  const job = actions.job
  const previewPassed = step === 'preview' && job !== undefined && job.status === 'success'
  const settled = job === undefined || isFinished(job) || actions.gaveUp || actions.refused

  return (
    <div className="flex flex-col gap-4 px-5 pt-4 pb-5">
      <StepList step={step} />
      {step === 'scope' && (
        <>
          <p className="text-sm text-text-2">
            后端按<strong className="font-medium text-text-1">全部已启用的策略</strong>
            执行清理，不能只选部分层。先演练：只统计、不删除；演练成功后才能执行。
          </p>
          {enabled.length === 0 ? (
            <p className="text-sm text-text-3">当前没有已启用的保留策略，清理不会删除任何数据。</p>
          ) : (
            <ul aria-label="将执行的策略" className="flex flex-col gap-3 text-sm">
              {policiesByStore(enabled).map((group) => {
                const days = group.policies.flatMap((policy) => (policy.ttlDays === undefined ? [] : [policy.ttlDays]))
                return (
                  <li key={group.store} className="flex flex-col gap-1">
                    <span className="text-text-1">
                      <span className="font-medium">{group.store}</span> · {group.policies.length} 个层
                      {days.length > 0 && ` · 保留 ${daysRange(days)} 天`}
                    </span>
                    <span className="font-mono text-xs break-all text-text-3">
                      {group.policies.map((policy) => policy.layer).join('、')}
                    </span>
                  </li>
                )
              })}
            </ul>
          )}
        </>
      )}
      {step === 'preview' && job !== undefined && (
        <>
          <JobState job={job} following={actions.following} gaveUp={actions.gaveUp} refused={actions.refused} dryRun />
          <p className="text-xs text-text-3">后端的演练只确认各层可以执行，暂不返回预计删除的行数。</p>
        </>
      )}
      {step === 'execute' && (
        <>
          <p className="text-sm text-text-1">
            将按 {enabled.length} 个层执行清理
            {Number.isFinite(shortest) ? `，最短保留 ${String(shortest)} 天` : ''}，删除早于各层保留天数的数据。
            <strong className="font-medium text-critical-fg">此操作不可撤销。</strong>
          </p>
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            请输入「{CONFIRM_WORD}」以确认
            <input
              value={typed}
              onChange={(event) => {
                setTyped(event.target.value)
              }}
              autoComplete="off"
              className="h-9 field px-3"
            />
          </label>
        </>
      )}
      {step === 'result' && job !== undefined && (
        <JobState
          job={job}
          following={actions.following}
          gaveUp={actions.gaveUp}
          refused={actions.refused}
          dryRun={false}
        />
      )}
      {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
      <div className="flex justify-end gap-2">
        {step === 'result' ? (
          <Button variant="primary" onClick={onClose}>
            {settled ? '完成' : '在后台继续'}
          </Button>
        ) : (
          <>
            <Button variant="ghost" disabled={actions.busy} onClick={onClose}>
              取消
            </Button>
            {step === 'scope' && (
              <Button
                variant="primary"
                disabled={actions.busy || enabled.length === 0}
                onClick={() => {
                  void run(true)
                }}
              >
                {actions.busy ? '正在演练…' : '开始演练'}
              </Button>
            )}
            {step === 'preview' && (
              <Button
                variant="primary"
                disabled={!previewPassed}
                onClick={() => {
                  setStep('execute')
                }}
              >
                下一步
              </Button>
            )}
            {step === 'execute' && (
              <Button
                variant="primary"
                disabled={actions.busy || typed.trim() !== CONFIRM_WORD}
                onClick={() => {
                  void run(false)
                }}
              >
                {actions.busy ? '正在清理…' : '执行清理'}
              </Button>
            )}
          </>
        )}
      </div>
    </div>
  )
}

export function CleanupDialog({
  open,
  enabled,
  actions,
  onClose,
}: {
  open: boolean
  /** The policies the clean-up runs, as last read. */
  enabled: readonly RetentionPolicy[]
  actions: StorageActions
  onClose: () => void
}): React.JSX.Element {
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="保留期清理"
      width="md"
    >
      {open && <CleanupFlow enabled={enabled} actions={actions} onClose={onClose} />}
    </Dialog>
  )
}
