import transport from '@/utils/request'
import { parseArbitrageResponse } from '@/contracts/arbitrage'

const request =
  /** @type {<T>(config: import('axios').AxiosRequestConfig) => Promise<import('@/contracts/http').ApiResponse<T>>} */ (
    /** @type {unknown} */ (transport)
  )

/** @param {import('@/contracts/arbitrage').ArbitrageQuery} params @returns {Promise<import('@/contracts/arbitrage').ArbitrageResponse>} */
export const getArbitrageOpportunities = (params = {}) => {
  return request({
    url: '/arbitrage/opportunities',
    method: 'get',
    params
  }).then(parseArbitrageResponse)
}
