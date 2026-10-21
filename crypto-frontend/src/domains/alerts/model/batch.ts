/** What a batch action did: how many of the alerts asked for it actually changed. */
export interface BatchOutcome {
  requested: number
  succeeded: number
}

/** The outcome in words: `确认 3/3 条预警`, or a warning that some were not handled. */
export function batchText(action: string, outcome: BatchOutcome): { tone: 'ok' | 'warning'; text: string } {
  const counted = `${action} ${String(outcome.succeeded)}/${String(outcome.requested)} 条预警`
  return outcome.succeeded === outcome.requested
    ? { tone: 'ok', text: counted }
    : { tone: 'warning', text: `${counted}，部分记录未处理，请刷新确认` }
}
