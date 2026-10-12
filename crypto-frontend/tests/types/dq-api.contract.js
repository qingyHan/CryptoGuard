import {
  getDqQuarantine,
  getDqAutonomyStatus,
  acknowledgeDqIncident,
  applyManualDqOverride,
  releaseManualDqOverride
} from '../../src/api/analysis'

for (const call of [
  getDqQuarantine,
  getDqAutonomyStatus,
  acknowledgeDqIncident,
  applyManualDqOverride,
  releaseManualDqOverride
]) {
  /** @type {Promise<import('../../src/contracts/analysis').DqResponse>} */
  const result = call()
  result.then((snapshot) => {
    /** @type {boolean | undefined} */
    const active = snapshot.active
    /** @type {boolean | undefined} */
    const manualActive = snapshot.manualOverride?.active
    /** @type {Record<string, unknown>[] | undefined} */
    const items = snapshot.items
    /** @type {number} */
    // @ts-expect-error row metrics remain unknown until validated
    const score = snapshot.items?.[0]?.dq_score
    void active
    void manualActive
    void items
    void score
  })
}
