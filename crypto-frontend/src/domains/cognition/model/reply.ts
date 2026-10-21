/**
 * An investigation's answer as the server records it (sidecar `AgentResponse`). Every field the server
 * may leave out stays absent: nothing is inferred from what else arrived (a tool that ran does not make
 * an answer grounded, a missing count is not zero).
 */

/** One step of the investigation: a tool call or the final answer. */
export interface AgentStep {
  /** Where it stands in the recorded order, from 0: unique, unlike `number`. */
  position: number
  /** 1-based, as shown; several tool calls of one round share it. */
  number: number
  /** The tool called (`query_kline`), or `final_answer`. */
  action: string | undefined
  thought: string | undefined
  durationMs: number | undefined
  /** The tool's input and output as text; absent from a streamed answer (the server strips them). */
  input: string | undefined
  observation: string | undefined
}

/** A chart or a grid of figures the answer carries (`viewSpec`). */
export interface AnswerView {
  type: string
  title: string | undefined
  data: unknown
}

export interface AgentReply {
  answer: string
  sessionId: string | undefined
  /** The server's id for this answer's investigation (not the session). */
  correlationId: string | undefined
  messageId: string | undefined
  /** When the server recorded it, epoch ms. */
  createdAt: number | undefined
  /** Whether the answer rests on project evidence, when the server says. */
  grounded: boolean | undefined
  evidenceCount: number | undefined
  /** The server fell back to a template answer (no model was available, or a budget ran out). */
  templateFallback: boolean | undefined
  fallbackReason: string | undefined
  dataMissingReason: string | undefined
  /** Steps or the chart were left out to keep the streamed answer small. */
  truncated: boolean
  steps: AgentStep[]
  view: AnswerView | undefined
}

/** The tools the investigation calls, in words; an unknown one is shown by its name. */
const TOOL_TEXT: Readonly<Record<string, string>> = {
  query_kline: 'K 线',
  query_alerts: '预警',
  query_funding_rate: '资金费率',
  query_orderbook_snapshot: '盘口快照',
  query_arbitrage_events: '套利事件',
  get_feature_snapshot: '特征快照',
  get_model_prediction: '模型预测',
  fetch_onchain_near: '链上转账',
  final_answer: '给出结论',
}

export const toolText = (tool: string): string => TOOL_TEXT[tool] ?? tool
