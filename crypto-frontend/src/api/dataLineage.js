import request from '@/utils/request'
import { parseLineageLinks, parseLineageNodes } from '@/contracts/dataLineage'

/** 获取数据血缘节点。 */
/** @returns {Promise<import('@/contracts/dataLineage').LineageNode[]>} */
export const getLineageNodes = () =>
  request({
    url: '/lineage/nodes',
    method: 'get'
  }).then(parseLineageNodes)

/** 获取数据血缘边。 */
/** @returns {Promise<import('@/contracts/dataLineage').LineageLink[]>} */
export const getLineageLinks = () =>
  request({
    url: '/lineage/links',
    method: 'get'
  }).then(parseLineageLinks)
