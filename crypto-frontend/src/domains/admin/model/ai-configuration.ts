/** Whether one model slot has everything it needs to be called. Secrets are never sent, only presence. */
export interface ProviderReadiness {
  slot: 'primary' | 'secondary'
  hasEndpoint: boolean
  hasModel: boolean
  hasKey: boolean
  configured: boolean
}

/**
 * The cognition sidecar's model settings as the backend reports them: read from process settings,
 * never tested for connectivity or evidence quality by this read.
 */
export interface AiConfiguration {
  forcedOff: boolean
  canAttemptLlm: boolean
  timeoutSeconds: number
  maxRetries: number
  providers: readonly [ProviderReadiness, ProviderReadiness]
}

export type AiState = 'forced-off' | 'ready' | 'incomplete'

/** Forced off wins over everything; otherwise whether a complete provider exists. */
export function aiStateOf(configuration: AiConfiguration): AiState {
  if (configuration.forcedOff) return 'forced-off'
  return configuration.canAttemptLlm ? 'ready' : 'incomplete'
}

export const AI_STATE_TEXT: Readonly<Record<AiState, string>> = {
  'forced-off': '环境强制禁用模型调用',
  ready: '配置齐备，尚未验证连接',
  incomplete: '模型配置不完整',
}

export const PROVIDER_LABEL: Readonly<Record<ProviderReadiness['slot'], string>> = {
  primary: '主模型',
  secondary: '备用模型',
}
