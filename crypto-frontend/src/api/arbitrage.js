import request from '@/utils/request'

export const getArbitrageOpportunities = (params = {}) => {
  return request({
    url: '/arbitrage/opportunities',
    method: 'get',
    params
  })
}
