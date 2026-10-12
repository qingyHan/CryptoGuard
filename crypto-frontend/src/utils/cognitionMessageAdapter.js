/** @typedef {{stepIndex?: number, latencyMs?: number, thought?: string, actionName?: string, actionInput?: unknown, observation?: unknown}} RawStep */
/** @typedef {{sessionId?: string, mode?: string, answer?: string, content?: string, viewSpec?: Record<string, unknown>|string|null, steps?: RawStep[], isTemplateFallback?: boolean, fallbackReason?: string|null, grounded?: boolean, evidenceCount?: number, dataMissingReason?: string|null, correlationId?: string|null, tokensIn?: number, tokensOut?: number, totalTokens?: number, totalLatencyMs?: number, truncated?: boolean}} RawAgentResponse */

/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = (value) => value !== null && typeof value === 'object' && !Array.isArray(value)

/** @param {Record<string, unknown>} value @param {string[]} keys @param {'string'|'number'|'boolean'} type */
const validateFields = (value, keys, type) => {
  for (const key of keys) {
    if (value[key] == null) continue
    if (typeof value[key] !== type || (type === 'number' && !Number.isFinite(value[key]))) {
      throw new Error(`invalid_cognition_message:${key}`)
    }
  }
}

/** @param {unknown} value @returns {RawAgentResponse & {messageId?: string, role?: unknown, createdAt?: string}} */
const parseMessage = (value) => {
  if (!isRecord(value)) throw new Error('invalid_cognition_message:object_required')
  validateFields(
    value,
    [
      'sessionId',
      'mode',
      'answer',
      'content',
      'fallbackReason',
      'dataMissingReason',
      'correlationId',
      'messageId',
      'createdAt'
    ],
    'string'
  )
  validateFields(value, ['isTemplateFallback', 'grounded', 'truncated'], 'boolean')
  validateFields(
    value,
    ['evidenceCount', 'tokensIn', 'tokensOut', 'totalTokens', 'totalLatencyMs'],
    'number'
  )
  if (value.viewSpec != null && typeof value.viewSpec !== 'string' && !isRecord(value.viewSpec)) {
    throw new Error('invalid_cognition_message:viewSpec')
  }
  if (
    value.evidenceCount != null &&
    (!Number.isSafeInteger(value.evidenceCount) || Number(value.evidenceCount) < 0)
  ) {
    throw new Error('invalid_cognition_message:evidenceCount')
  }
  if (value.steps != null) {
    if (!Array.isArray(value.steps)) throw new Error('invalid_cognition_message:steps')
    for (const step of value.steps) {
      if (!isRecord(step)) throw new Error('invalid_cognition_message:step')
      validateFields(step, ['thought', 'actionName'], 'string')
      validateFields(step, ['stepIndex', 'latencyMs'], 'number')
    }
  }
  // Known fields are validated above; unknown metadata is preserved for forward compatibility.
  return /** @type {RawAgentResponse & {messageId?: string, role?: unknown, createdAt?: string}} */ (
    value
  )
}

/** @param {unknown} value @returns {string} */
const stringifyValue = (value) => {
  if (value == null) return ''
  return typeof value === 'string' ? value : JSON.stringify(value)
}

/** @param {RawStep} step @param {number} index @returns {import('@/contracts/cognition').AgentStep} */
const normalizeStep = (step, index) => ({
  stepNumber: step.stepIndex ?? index + 1,
  durationMs: step.latencyMs ?? 0,
  thought: step.thought ?? '',
  action: step.actionName ?? '',
  actionInput: stringifyValue(step.actionInput),
  observation: stringifyValue(step.observation)
})

/** @param {unknown} role @returns {'user'|'agent'|'system'} */
const roleToSender = (role) =>
  role === 'assistant' ? 'agent' : role === 'user' ? 'user' : 'system'

let responseSequence = 0
const nextMessageId = () => {
  responseSequence = (responseSequence + 1) % 1_000_000
  const randomPart = globalThis.crypto?.randomUUID?.() || Math.random().toString(36).slice(2)
  return `agent-${Date.now()}-${responseSequence}-${randomPart}`
}

/** @param {unknown} value @returns {import('@/contracts/cognition').ChatMessage} */
export const normalizeAgentResponse = (value) => {
  const response = parseMessage(value)
  return {
    messageId: nextMessageId(),
    sessionId: response.sessionId ?? undefined,
    sender: 'agent',
    mode: response.mode ?? 'agent',
    content: response.answer ?? '',
    viewSpec: response.viewSpec ?? null,
    steps: (response.steps ?? []).map(normalizeStep),
    createdAt: new Date().toISOString(),
    isTemplateFallback: response.isTemplateFallback ?? false,
    fallbackReason: response.fallbackReason ?? null,
    grounded: response.grounded ?? undefined,
    evidenceCount: response.evidenceCount ?? undefined,
    dataMissingReason: response.dataMissingReason ?? null,
    correlationId: response.correlationId ?? null,
    tokensIn: response.tokensIn ?? 0,
    tokensOut: response.tokensOut ?? 0,
    totalTokens: response.totalTokens ?? 0,
    totalLatencyMs: response.totalLatencyMs ?? 0,
    truncated: response.truncated ?? false
  }
}

/** @param {unknown} value @returns {import('@/contracts/cognition').ChatMessage} */
export const normalizeStoredMessage = (value) => {
  const message = parseMessage(value)
  return {
    messageId: message.messageId ?? '',
    sessionId: message.sessionId ?? undefined,
    sender: roleToSender(message.role),
    mode: message.mode ?? undefined,
    content: message.content ?? '',
    viewSpec: message.viewSpec ?? null,
    steps: (message.steps ?? []).map(normalizeStep),
    createdAt: message.createdAt ?? undefined,
    isTemplateFallback: message.isTemplateFallback ?? undefined,
    fallbackReason: message.fallbackReason ?? null,
    grounded: message.grounded ?? undefined,
    evidenceCount: message.evidenceCount ?? undefined,
    dataMissingReason: message.dataMissingReason ?? null,
    correlationId: message.correlationId ?? null,
    truncated: message.truncated ?? false
  }
}
