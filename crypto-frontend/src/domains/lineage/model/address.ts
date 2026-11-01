/**
 * What the page's address holds: the selected node and the filters. Filters only dim what does not
 * match, so the drawing keeps its place; the selection survives a refresh only while the node exists.
 */
import { isAtRisk } from './status'
import type { LineageNode } from './graph'

/** As written in the address: text only. */
export interface LineageSearch {
  node?: string | undefined
  risk?: string | undefined
  category?: string | undefined
  q?: string | undefined
}

export interface LineageAddress {
  /** The selected node's key. */
  node: string | undefined
  riskOnly: boolean
  category: string | undefined
  query: string
}

const MAX_QUERY = 80

export function lineageAddressOf(search: LineageSearch): LineageAddress {
  const node = search.node?.trim()
  const category = search.category?.trim().toLowerCase()
  return {
    node: node === undefined || node === '' ? undefined : node,
    riskOnly: search.risk === '1',
    category: category === undefined || category === '' ? undefined : category,
    query: (search.q ?? '').trim().slice(0, MAX_QUERY),
  }
}

export function lineageSearchOf(address: LineageAddress): LineageSearch {
  return {
    node: address.node,
    risk: address.riskOnly ? '1' : undefined,
    category: address.category,
    q: address.query === '' ? undefined : address.query,
  }
}

/** Whether a node passes the filters; one that does not is drawn dimmed, not removed. */
export function matches(node: LineageNode, address: LineageAddress): boolean {
  if (address.riskOnly && !isAtRisk(node.status)) return false
  if (address.category !== undefined && node.category !== address.category) return false
  const query = address.query.toLowerCase()
  return query === '' || node.name.toLowerCase().includes(query) || node.key.toLowerCase().includes(query)
}

/** Whether any filter is set. */
export const filtering = (address: LineageAddress): boolean =>
  address.riskOnly || address.category !== undefined || address.query !== ''
