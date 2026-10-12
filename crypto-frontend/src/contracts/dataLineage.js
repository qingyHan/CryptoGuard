/** @typedef {{id?: string|number, name?: string, status?: string, [key: string]: unknown}} LineageNode */
/** @typedef {{source?: string|number, target?: string|number, value?: number, [key: string]: unknown}} LineageLink */
/** @typedef {{nodes: LineageNode[], links: LineageLink[]}} LineageGraph */
/** @param {unknown} value */
const isIdentifier = (value) =>
  (typeof value === 'string' && value.trim().length > 0) ||
  (typeof value === 'number' && Number.isFinite(value))

/** @param {LineageNode} node @returns {string} */
export const getLineageNodeId = (node) => String(isIdentifier(node.id) ? node.id : node.name)

/**
 * A valid empty graph is an empty array, never an invalid/missing payload.
 * Controlled business errors can pass through the shared transport unchanged.
 * @param {unknown} response
 * @returns {Record<string, unknown>[]}
 */
function parseRecords(response) {
  let data = response
  if (response && typeof response === 'object' && !Array.isArray(response)) {
    if ('code' in response && response.code !== 200) {
      throw Object.assign(new Error('血缘请求未成功'), { status: response.code })
    }
    data = 'data' in response ? response.data : response
  }
  if (
    !Array.isArray(data) ||
    data.some((row) => !row || typeof row !== 'object' || Array.isArray(row))
  ) {
    throw new Error('血缘列表响应格式无效')
  }
  return data
}

/** @param {unknown} response @returns {LineageNode[]} */
export function parseLineageNodes(response) {
  const nodes = parseRecords(response)
  if (nodes.some((node) => !isIdentifier(node.id) && !isIdentifier(node.name))) {
    throw new Error('血缘节点缺少有效标识')
  }
  return nodes
}

/** @param {unknown} response @returns {LineageLink[]} */
export function parseLineageLinks(response) {
  const links = parseRecords(response)
  if (links.some((link) => !isIdentifier(link.source) || !isIdentifier(link.target))) {
    throw new Error('血缘链路缺少有效端点')
  }
  return links
}
