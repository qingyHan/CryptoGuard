import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'

import {
  ACTION_CONSEQUENCE,
  analysisMutations,
  REGISTRY_ACTION_TEXT,
  type RegistryAction,
  type RegistryEntry,
  type TransitionResult,
} from '@/domains/analysis'
import { ApiError, refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, Dialog } from '@/shared/ui'

/** The audit keeps a reason of at most this many characters (model_registry_audit.reason, VARCHAR(512)). */
const REASON_LIMIT = 512

export interface Transition {
  action: RegistryAction
  entry: RegistryEntry
}

export interface TransitionDialogProps {
  platform: Platform
  /** The transition asked for; the dialog is open while there is one. */
  transition: Transition | undefined
  onClose: () => void
  onDone: (result: TransitionResult, action: RegistryAction) => void
}

/** Why the server refused, in words: a role it does not grant, or the registry's own rule. */
function failureOf(error: unknown): string {
  if (error instanceof ApiError && error.kind === 'forbidden') return '当前账号没有模型治理的写权限（仅 ADMIN / OPS）。'
  return `未执行：${refusalText(error)}`
}

/**
 * Confirms a registry transition: what it acts on, what it does, and why — the reason is required and
 * goes into the audit, under the operator the server records.
 */
export function TransitionDialog({ platform, transition, onClose, onDone }: TransitionDialogProps): React.JSX.Element {
  const [reason, setReason] = useState('')
  const [shown, setShown] = useState(transition)
  const mutation = useMutation(analysisMutations.transition(platform))
  if (shown !== transition) {
    // A new transition starts with an empty reason and no earlier failure.
    setShown(transition)
    setReason('')
    mutation.reset()
  }
  const trimmed = reason.trim()
  const submit = async (event: { preventDefault: () => void }): Promise<void> => {
    event.preventDefault()
    if (transition === undefined || trimmed === '') return
    const { action, entry } = transition
    const result = await mutation
      .mutateAsync({
        action,
        body: { role: entry.role, modelName: entry.model, modelVersion: entry.version, reason: trimmed },
      })
      .catch(() => undefined)
    if (result !== undefined) onDone(result, action)
  }
  const verb = transition === undefined ? '' : REGISTRY_ACTION_TEXT[transition.action]
  return (
    <Dialog
      open={transition !== undefined}
      onOpenChange={(open) => {
        // Not while the transition is under way: its answer would close the next one opened.
        if (!open && !mutation.isPending) onClose()
      }}
      title={`${verb}模型制品`}
      width="md"
    >
      {transition !== undefined && (
        <form noValidate onSubmit={(event) => void submit(event)} className="flex flex-col gap-4 px-5 pt-4 pb-5">
          <dl className="grid grid-cols-[max-content_1fr] gap-x-4 gap-y-1.5 text-sm">
            <dt className="text-text-3">角色</dt>
            <dd className="m-0 text-text-1">{transition.entry.role ?? '未提供'}</dd>
            <dt className="text-text-3">模型</dt>
            <dd className="m-0 text-text-1">{transition.entry.model}</dd>
            <dt className="text-text-3">版本</dt>
            <dd className="m-0 break-all text-text-1">{transition.entry.version}</dd>
            <dt className="text-text-3">当前状态</dt>
            <dd className="m-0 text-text-1">{transition.entry.status ?? '未提供'}</dd>
          </dl>
          <p className="text-sm text-text-2">{ACTION_CONSEQUENCE[transition.action]}</p>
          <label className="flex flex-col gap-1.5 text-sm font-medium text-text-1">
            原因（必填，写入审计记录）
            <textarea
              value={reason}
              maxLength={REASON_LIMIT}
              rows={3}
              required
              aria-invalid={mutation.isIdle && reason !== '' && trimmed === ''}
              onChange={(event) => {
                setReason(event.target.value)
              }}
              className="w-full field resize-none px-3 py-2 font-normal"
            />
          </label>
          {mutation.isError && <p className="text-sm text-critical-fg">{failureOf(mutation.error)}</p>}
          <div className="flex justify-end gap-2">
            <Button type="button" variant="ghost" disabled={mutation.isPending} onClick={onClose}>
              取消
            </Button>
            <Button type="submit" variant="primary" disabled={trimmed === '' || mutation.isPending}>
              {mutation.isPending ? `正在${verb}…` : `确认${verb}`}
            </Button>
          </div>
        </form>
      )}
    </Dialog>
  )
}
