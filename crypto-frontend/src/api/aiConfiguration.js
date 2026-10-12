import request from '@/utils/request'

// 只消费白名单字段，错误响应和不一致的状态不得降级成“未配置”。
export function parseAiConfiguration(raw) {
  const invalid = () => {
    throw new Error('AI 配置状态格式无效')
  }
  if (!raw || raw.configurationSource !== 'PROCESS_SETTINGS') invalid()
  if (raw.connectivity !== 'NOT_TESTED' || raw.evidenceValidation !== 'NOT_TESTED') invalid()
  for (const key of ['forcedOff', 'canAttemptLlm']) {
    if (typeof raw[key] !== 'boolean') invalid()
  }
  for (const [key, max] of [
    ['timeoutSeconds', 300],
    ['maxRetries', 10]
  ]) {
    if (
      !Number.isInteger(raw[key]) ||
      raw[key] < (key === 'timeoutSeconds' ? 1 : 0) ||
      raw[key] > max
    )
      invalid()
  }
  if (!Array.isArray(raw.providers) || raw.providers.length !== 2) invalid()
  const providers = ['primary', 'secondary'].map((slot, index) => {
    const source = raw.providers[index]
    if (!source || source.slot !== slot) invalid()
    const provider = { slot }
    for (const key of ['hasEndpoint', 'hasModel', 'hasKey', 'configured']) {
      if (typeof source[key] !== 'boolean') invalid()
      provider[key] = source[key]
    }
    if (provider.configured !== (provider.hasEndpoint && provider.hasModel && provider.hasKey))
      invalid()
    return provider
  })
  if (raw.canAttemptLlm !== (!raw.forcedOff && providers.some((item) => item.configured))) invalid()
  return {
    configurationSource: raw.configurationSource,
    connectivity: raw.connectivity,
    evidenceValidation: raw.evidenceValidation,
    forcedOff: raw.forcedOff,
    canAttemptLlm: raw.canAttemptLlm,
    timeoutSeconds: raw.timeoutSeconds,
    maxRetries: raw.maxRetries,
    providers
  }
}

export const getAiConfiguration = () =>
  request({ url: '/admin/settings/ai', method: 'get', errorFeedback: 'inline' }).then(
    parseAiConfiguration
  )
