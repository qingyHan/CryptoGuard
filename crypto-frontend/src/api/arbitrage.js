import request from '@/utils/request'

export const getArbitrageOpportunities = (params = {}) => {
  return request({
    url: '/v2/arbitrage/opportunities',
    method: 'get',
    params
  })
}
