import { getLineageNodes, getLineageLinks } from '../../src/api/dataLineage'
import {
  parseLineageNodes,
  parseLineageLinks,
  getLineageNodeId
} from '../../src/contracts/dataLineage'

/** @type {Promise<import('../../src/contracts/dataLineage').LineageNode[]>} */
const nodes = getLineageNodes()
/** @type {Promise<import('../../src/contracts/dataLineage').LineageLink[]>} */
const links = getLineageLinks()

// API consumers receive arrays, not transport envelopes.
nodes.then((rows) => {
  rows.map((row) => row.name)
  // @ts-expect-error transport envelopes are not part of the consumer contract
  return rows.data
})
links.then((rows) => rows.map((row) => row.source))

/** @type {unknown} */
const wirePayload = null
parseLineageNodes(wirePayload)
parseLineageLinks(wirePayload)

/** @type {string} */
const zeroId = getLineageNodeId({ id: 0, name: 'source' })
void zeroId
/** @type {number} */
// @ts-expect-error canonical IDs are strings, not numeric transport IDs
const numericId = getLineageNodeId({ id: 0 })
void numericId
