import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { CpuIcon } from '@phosphor-icons/react/dist/csr/Cpu'
import { ProhibitIcon } from '@phosphor-icons/react/dist/csr/Prohibit'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { XCircleIcon } from '@phosphor-icons/react/dist/csr/XCircle'
import { useQuery, useQueryClient } from '@tanstack/react-query'

import {
  AI_STATE_TEXT,
  AdminReadFailure,
  PROVIDER_LABEL,
  adminQueries,
  adminReadFailureMessage,
  aiStateOf,
  type AiConfiguration,
  type ProviderReadiness,
} from '@/domains/admin'
import type { Platform } from '@/shared/lib/platform'
import { Button, Tag } from '@/shared/ui'

import { ReadAt, SettingsSection } from './SettingsSection'

const STATE_LOOK = {
  'forced-off': { icon: ProhibitIcon, tile: 'bg-critical text-on-critical' },
  ready: { icon: CheckCircleIcon, tile: 'bg-consensus text-on-consensus' },
  incomplete: { icon: WarningIcon, tile: 'bg-warning text-on-warning' },
} as const

const CHECKS: readonly { key: 'hasEndpoint' | 'hasModel' | 'hasKey'; label: string }[] = [
  { key: 'hasEndpoint', label: '接口地址' },
  { key: 'hasModel', label: '模型标识' },
  { key: 'hasKey', label: '访问密钥' },
]

function ProviderCard({ provider }: { provider: ProviderReadiness }): React.JSX.Element {
  return (
    <div className="flex flex-col gap-3 rounded-panel bg-ink-2 p-4">
      <div className="flex items-center justify-between gap-2">
        <p className="font-semibold text-text-1">{PROVIDER_LABEL[provider.slot]}</p>
        {provider.configured ? <Tag tone="ok">配置齐备</Tag> : <Tag tone="warning">配置不完整</Tag>}
      </div>
      <ul className="flex flex-col gap-2">
        {CHECKS.map(({ key, label }) => (
          <li key={key} className="flex items-center justify-between text-sm">
            <span className="text-text-2">{label}</span>
            {provider[key] ? (
              <span className="inline-flex items-center gap-1.5 font-medium text-consensus-fg">
                <CheckCircleIcon size={16} weight="fill" aria-hidden="true" />
                已配置
              </span>
            ) : (
              <span className="inline-flex items-center gap-1.5 font-medium text-critical-fg">
                <XCircleIcon size={16} weight="fill" aria-hidden="true" />
                未配置
              </span>
            )}
          </li>
        ))}
      </ul>
    </div>
  )
}

function Configuration({ configuration }: { configuration: AiConfiguration }): React.JSX.Element {
  const state = aiStateOf(configuration)
  const { icon: StateIcon, tile } = STATE_LOOK[state]
  // `unchecked` facts are claims nobody has verified yet; they are shown in the warning colour.
  const facts = [
    { term: '配置来源', detail: '进程启动配置 · 只读', unchecked: false },
    { term: '连接验证', detail: '未验证', unchecked: true },
    { term: '证据能力验证', detail: '未验证', unchecked: true },
    { term: '超时', detail: `${String(configuration.timeoutSeconds)} 秒`, unchecked: false },
    { term: '最多重试', detail: `${String(configuration.maxRetries)} 次`, unchecked: false },
  ] as const
  return (
    <div className="flex flex-col gap-5">
      <div className="flex items-center gap-4">
        <span className={`grid size-12 shrink-0 place-items-center rounded-panel ${tile}`}>
          <StateIcon size={26} weight="bold" aria-hidden="true" />
        </span>
        <output className="block text-lg font-bold text-text-1">{AI_STATE_TEXT[state]}</output>
      </div>
      <dl className="grid grid-cols-2 gap-px overflow-hidden rounded-panel bg-rule sm:grid-cols-5">
        {facts.map(({ term, detail, unchecked }) => (
          <div key={term} className="flex flex-col gap-1 bg-ink-1 px-4 py-3 last:col-span-2 sm:last:col-span-1">
            <dt className="text-xs text-text-3">{term}</dt>
            <dd className={`text-sm font-semibold ${unchecked ? 'text-warning-fg' : 'text-text-1'}`}>{detail}</dd>
          </div>
        ))}
      </dl>
      <div className="grid gap-3 sm:grid-cols-2">
        {configuration.providers.map((provider) => (
          <ProviderCard key={provider.slot} provider={provider} />
        ))}
      </div>
    </div>
  )
}

/**
 * The cognition sidecar's model settings, for administrators. A refresh drops the last reading first,
 * so a failed refresh never leaves an old configuration on screen.
 */
export function AiModelsSection({ platform }: { platform: Platform }): React.JSX.Element {
  const query = useQuery(adminQueries.aiConfiguration(platform))
  const queryClient = useQueryClient()
  const refresh = (): void => {
    void queryClient.resetQueries({ queryKey: adminQueries.aiConfiguration(platform).queryKey })
  }
  const failure = query.error instanceof AdminReadFailure ? adminReadFailureMessage('ai', query.error) : undefined

  return (
    <SettingsSection
      id="ai"
      title="AI 与模型"
      icon={<CpuIcon size={20} weight="duotone" aria-hidden="true" />}
      tools={
        <>
          {query.isSuccess && <ReadAt at={query.dataUpdatedAt} />}
          <Button size="sm" disabled={query.isFetching} onClick={refresh}>
            <ArrowClockwiseIcon size={14} aria-hidden="true" />
            刷新状态
          </Button>
        </>
      }
    >
      <div aria-busy={query.isFetching} className="rounded-panel bg-ink-1 p-5 shadow-panel">
        {query.isSuccess && <Configuration configuration={query.data} />}
        {query.isPending && <output className="block py-6 text-sm text-text-3">正在读取配置状态…</output>}
        {failure !== undefined && (
          <p role="alert" className="py-6 text-sm font-medium text-critical-fg">
            {failure}
          </p>
        )}
        <p className="mt-5 border-t border-rule pt-3 text-xs text-text-3">
          刷新只读取配置，不调用模型；配置齐备不代表服务可用或结论已通过证据验证。
        </p>
      </div>
    </SettingsSection>
  )
}
