/**
 * What a running turn has done so far, from its stream events: the round of reasoning it is in, each
 * tool it called and how that ended, and the evidence a tool turned into. The server sends evidence only
 * for a tool whose result qualified; a tool that returned without it is shown as such, not as evidence.
 */
import type { Payload, StreamEvent, StreamEventType } from './stream-protocol'

type ToolStatus = 'running' | 'returned' | 'failed'

/** Evidence a tool's result became (the stream's `evidence` event). */
interface EvidenceNote {
  /** OBSERVED, DERIVED, SYNTHETIC or UNKNOWN. */
  provenance: string
  /** Where it was read, such as `clickhouse/ads_feature_snapshot_1m`. */
  source: string | undefined
  retrievedAt: number | undefined
}

export interface ToolRun {
  /** Its place among the turn's tool calls, from 0. */
  id: number
  /** The round of reasoning that called it, from 0. */
  round: number
  tool: string
  status: ToolStatus
  evidence: EvidenceNote | undefined
}

export interface TurnProgress {
  /** The server accepted the turn. */
  accepted: boolean
  /** The round of reasoning under way, from 0; undefined before the first. */
  round: number | undefined
  tools: readonly ToolRun[]
  /** The answer received so far. */
  answer: string
  /** The answer is complete and being saved. */
  concluding: boolean
}

export const progressStart: TurnProgress = {
  accepted: false,
  round: undefined,
  tools: [],
  answer: '',
  concluding: false,
}

const PROVENANCES = new Set(['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN'])

const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined

const roundOf = (value: unknown): number | undefined =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : undefined

function provenanceOf(value: unknown): string {
  const upper = textOf(value)?.toUpperCase()
  return upper !== undefined && PROVENANCES.has(upper) ? upper : 'UNKNOWN'
}

function instantOf(value: unknown): number | undefined {
  const text = textOf(value)
  if (text === undefined) return undefined
  const parsed = Date.parse(text)
  return Number.isNaN(parsed) ? undefined : parsed
}

/** The index of the latest run of `tool` in `round` that `matches`, or -1. */
function latestRun(tools: readonly ToolRun[], round: number, tool: string, matches: (run: ToolRun) => boolean): number {
  return tools.findLastIndex((run) => run.round === round && run.tool === tool && matches(run))
}

function replaced(tools: readonly ToolRun[], index: number, run: ToolRun): readonly ToolRun[] {
  return tools.map((each, position) => (position === index ? run : each))
}

function afterToolStatus(progress: TurnProgress, payload: Payload): TurnProgress {
  const tool = textOf(payload['tool'])
  const round = roundOf(payload['stepIndex']) ?? progress.round ?? 0
  const status = payload['status']
  if (tool === undefined) return progress
  if (status === 'started') {
    return {
      ...progress,
      tools: [...progress.tools, { id: progress.tools.length, round, tool, status: 'running', evidence: undefined }],
    }
  }
  if (status !== 'completed' && status !== 'failed') return progress
  const ended: ToolStatus = status === 'completed' ? 'returned' : 'failed'
  const index = latestRun(progress.tools, round, tool, (run) => run.status === 'running')
  const run = progress.tools[index]
  if (run === undefined) {
    return {
      ...progress,
      tools: [...progress.tools, { id: progress.tools.length, round, tool, status: ended, evidence: undefined }],
    }
  }
  return { ...progress, tools: replaced(progress.tools, index, { ...run, status: ended }) }
}

function afterEvidence(progress: TurnProgress, payload: Payload): TurnProgress {
  const tool = textOf(payload['tool'])
  const round = roundOf(payload['stepIndex']) ?? progress.round ?? 0
  if (tool === undefined) return progress
  const evidence: EvidenceNote = {
    provenance: provenanceOf(payload['provenance']),
    source: textOf(payload['source']),
    retrievedAt: instantOf(payload['retrievedAt']),
  }
  const index = latestRun(progress.tools, round, tool, (run) => run.evidence === undefined)
  const run = progress.tools[index]
  if (run === undefined) {
    return {
      ...progress,
      tools: [...progress.tools, { id: progress.tools.length, round, tool, status: 'returned', evidence }],
    }
  }
  return { ...progress, tools: replaced(progress.tools, index, { ...run, evidence }) }
}

const unchanged = (progress: TurnProgress): TurnProgress => progress
const accepted = (progress: TurnProgress): TurnProgress => ({ ...progress, accepted: true })
const concluding = (progress: TurnProgress): TurnProgress => ({ ...progress, concluding: true })

/** How each event moves the progress on; events that say nothing about it leave it as it was. */
const STEPS: Readonly<Record<StreamEventType, (progress: TurnProgress, payload: Payload) => TurnProgress>> = {
  accepted,
  session: accepted,
  step: (progress, payload) => ({
    ...progress,
    accepted: true,
    round: roundOf(payload['stepIndex']) ?? progress.round,
  }),
  tool_status: afterToolStatus,
  evidence: afterEvidence,
  delta: (progress, payload) => {
    const text = payload['text']
    return typeof text === 'string' ? { ...progress, answer: progress.answer + text } : progress
  },
  final: concluding,
  completed: concluding,
  stage: unchanged,
  failed: unchanged,
  cancelled: unchanged,
  error: unchanged,
  done: unchanged,
}

/** The progress after `event`. */
export const progressAfter = (progress: TurnProgress, event: StreamEvent): TurnProgress =>
  STEPS[event.type](progress, event.payload)
