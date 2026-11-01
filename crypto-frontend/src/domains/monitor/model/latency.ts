/**
 * How long a trade takes to come through (`GET /monitor/latency`), the 95th percentile. From an
 * exchange to the fused price is measured by the collector; the backend reports 0 when it has no
 * measurement, so 0 is unknown here, not instant. From an exchange to an alert is measured by the API
 * instance that answered, over its latest alerts only, and is unknown until it has seen one.
 */
import { countIn, isRecord, numberIn } from '@/shared/lib/fields'

export interface PipelineLatency {
  toFusedP95Ms: number | undefined
  toAlertP95Ms: number | undefined
  /** How many alerts the instance's figure is over. */
  alertSamples: number | undefined
}

export function latencyFrom(data: unknown): PipelineLatency {
  if (!isRecord(data)) throw new TypeError('The pipeline latency is not an object.')
  const fused = numberIn(data, 'sourceToFusedP95Ms')
  const alert = numberIn(data, 'sourceToAlertP95Ms')
  return {
    toFusedP95Ms: fused !== undefined && fused > 0 ? fused : undefined,
    toAlertP95Ms: alert !== undefined && alert >= 0 ? alert : undefined,
    alertSamples: countIn(data, 'sourceToAlertSampleCount'),
  }
}

/** `850 ms`, `1.2 s`, `2.0 min`; unknown → 「未采集」. */
export function latencyText(ms: number | undefined): string {
  if (ms === undefined) return '未采集'
  if (ms < 1_000) return `${String(Math.round(ms))} ms`
  if (ms < 60_000) return `${(ms / 1_000).toFixed(1)} s`
  return `${(ms / 60_000).toFixed(1)} min`
}
