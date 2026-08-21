import request from '@/utils/request'

/** 获取数据血缘节点。 */
export const getLineageNodes = () =>
  request({
    url: '/lineage/nodes',
    method: 'get'
  })

/** 获取数据血缘边。 */
export const getLineageLinks = () =>
  request({
    url: '/lineage/links',
    method: 'get'
  })
