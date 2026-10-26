import { BugBeetleIcon } from '@phosphor-icons/react/dist/csr/BugBeetle'
import { useState } from 'react'

import { recentFrontendErrors, type FrontendError } from '@/shared/lib/telemetry'
import { Button } from '@/shared/ui'

import { SettingsSection } from './SettingsSection'

const SHOWN = 10

const timeOf = (at: number): string => new Date(at).toLocaleTimeString('zh-CN', { hour12: false })

/**
 * What went wrong in this tab: the errors the page caught since it opened (the last fifty, kept only in
 * memory and sent nowhere unless a reporting address is configured), to read out or copy for support.
 */
export function DiagnosticsSection(): React.JSX.Element {
  const [errors, setErrors] = useState<readonly FrontendError[]>(recentFrontendErrors)
  const [copied, setCopied] = useState<'copied' | 'failed' | undefined>(undefined)
  const text = JSON.stringify(errors, null, 2)
  const copy = async (): Promise<void> => {
    try {
      await navigator.clipboard.writeText(text)
      setCopied('copied')
    } catch {
      setCopied('failed')
    }
  }
  return (
    <SettingsSection
      id="diagnostics"
      title="诊断"
      icon={<BugBeetleIcon size={20} weight="duotone" aria-hidden="true" />}
      tools={
        <Button
          size="sm"
          variant="ghost"
          onClick={() => {
            setErrors(recentFrontendErrors())
            setCopied(undefined)
          }}
        >
          重新读取
        </Button>
      }
    >
      <div className="flex flex-col gap-3 rounded-panel bg-ink-1 p-6 shadow-panel">
        <p className="text-sm text-text-2">
          {errors.length === 0
            ? '本标签页打开以来没有记录到前端错误。'
            : `本标签页打开以来记录到 ${String(errors.length)} 个前端错误（最多保留 50 个，只在本页内存中）。`}
        </p>
        {errors.length > 0 && (
          <>
            <ol aria-label="最近的前端错误" className="flex flex-col divide-y divide-rule text-sm">
              {errors
                .slice(-SHOWN)
                .toReversed()
                .map((error) => (
                  <li key={error.id} className="flex flex-col gap-0.5 py-2">
                    <span className="text-xs text-text-3 tabular">
                      {timeOf(error.at)} · {error.scope}
                    </span>
                    <span className="break-all text-text-1">{error.message}</span>
                  </li>
                ))}
            </ol>
            <div className="flex flex-wrap items-center gap-3">
              <Button size="sm" onClick={() => void copy()}>
                复制诊断信息
              </Button>
              {copied !== undefined && (
                <output className="text-xs text-text-3">
                  {copied === 'copied' ? '已复制，可粘贴给支持人员' : '无法自动复制，请从下面的文本框中手动复制'}
                </output>
              )}
            </div>
            {/* Without clipboard access the same text is offered to select and copy by hand. */}
            {copied === 'failed' && (
              <label className="flex flex-col gap-1 text-sm text-text-2">
                诊断信息
                <textarea
                  readOnly
                  rows={8}
                  value={text}
                  onFocus={(event) => {
                    event.currentTarget.select()
                  }}
                  className="resize-y rounded-control border border-rule-strong bg-ink-1 px-3 py-2 font-mono text-xs text-text-1 focus:border-brand focus:outline-none"
                />
              </label>
            )}
          </>
        )}
      </div>
    </SettingsSection>
  )
}
