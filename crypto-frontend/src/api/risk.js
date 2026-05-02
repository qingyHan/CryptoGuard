import request from '@/utils/request'

/**
 * 获取实时风控执行配置
 */
export const listRiskConfigs = () => {
  return request({
    url: '/v2/risk/configs',
    method: 'get'
  })
}

/**
 * 保存实时风控执行配置
 */
export const saveRiskConfig = (payload = {}) => {
  return request({
    url: '/v2/risk/configs',
    method: 'post',
    data: payload
  })
}

/**
 * 删除实时风控执行配置
 */
export const deleteRiskConfig = (id) => {
  return request({
    url: `/v2/risk/configs/${id}`,
    method: 'delete'
  })
}
