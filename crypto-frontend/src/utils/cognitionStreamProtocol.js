export const STREAM_EVENT_TYPES = Object.freeze([
  'accepted',
  'session',
  'stage',
  'step',
  'tool_status',
  'evidence',
  'delta',
  'final',
  'completed',
  'failed',
  'cancelled',
  'error',
  'done'
])

/** @param {string} reason */
export const streamProtocolError = (reason) => {
  return Object.assign(new Error(`chat_stream_protocol_error:${reason}`), {
    streamFallbackAllowed: false
  })
}

/** @param {string} rawFrame */
export const parseCognitionSseFrame = (rawFrame) => {
  const frame = rawFrame.replace(/\r/g, '')
  const lines = frame.split('\n')
  const meaningfulLines = lines.filter((line) => line.trim() && !line.startsWith(':'))
  if (meaningfulLines.length === 0) return null
  const event = frame.match(/^event:\s*(.+)$/m)?.[1]?.trim()
  const dataLines = lines
    .filter((line) => line.startsWith('data:'))
    .map((line) => line.slice(5).trimStart())
  if (!event || dataLines.length === 0) throw streamProtocolError('invalid_frame')
  if (!STREAM_EVENT_TYPES.includes(event)) throw streamProtocolError('unsupported_event')
  const envelope = JSON.parse(dataLines.join('\n'))
  if (
    envelope?.version !== 1 ||
    envelope?.event !== event ||
    !Number.isInteger(envelope?.sequence) ||
    envelope.sequence < 1
  ) {
    throw streamProtocolError('invalid_envelope')
  }
  // 会话事件会决定恢复入口；缺失或错误类型不能被当作服务端确认。
  if (
    event === 'session' &&
    (typeof envelope.payload?.sessionId !== 'string' ||
      !envelope.payload.sessionId.trim() ||
      envelope.payload.sessionId !== envelope.payload.sessionId.trim())
  ) {
    throw streamProtocolError('invalid_session')
  }
  return { event, envelope }
}
