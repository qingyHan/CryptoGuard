/** Synthetic v2 wire snapshot, shaped by DqRemediationControl.toMap, not a backend capture. */
export function measureSnapshot(
  measures: readonly (Readonly<Record<string, unknown>> & { issuedAt: number; expireAt: number })[],
  metadata: Readonly<Record<string, unknown>> = {},
): Readonly<Record<string, unknown>> {
  const issued = measures.map((measure) => measure.issuedAt)
  const updatedAt = issued.length === 0 ? Date.parse('2026-10-27T08:15:00Z') : Math.max(...issued)
  return {
    protocolVersion: 2,
    measures,
    reason: 'stable',
    incidentStatus: 'PASS',
    origin: 'AUTOMATIC',
    evidence: { pressure: 'INACTIVE', targets: 'NOT_REQUIRED', exchange: '' },
    updatedAt,
    evaluatedAt: issued.length === 0 ? updatedAt : Math.max(...issued),
    expireAt: measures.length === 0 ? 0 : Math.max(...measures.map((measure) => measure.expireAt)),
    ...metadata,
  }
}
