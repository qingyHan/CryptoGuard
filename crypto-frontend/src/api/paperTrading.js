import request from '@/utils/request'
import { parsePaperTradingAccountResponse } from '@/contracts/paperTrading'

/** @param {unknown} response @returns {unknown} */
const unwrapData = (response) => {
  const payload = /** @type {unknown} */ (response)
  if (payload && typeof payload === 'object' && 'code' in payload && payload.code !== 200) {
    throw Object.assign(new Error('模拟盘请求未成功'), { status: payload.code })
  }
  if (payload && typeof payload === 'object' && 'data' in payload) {
    return /** @type {{data: unknown}} */ (payload).data
  }
  return payload
}

/**
 * @param {import('@/contracts/paperTrading').PaperTradingAccountParams} params
 * @returns {Promise<import('@/contracts/paperTrading').PaperTradingAccountResponse>}
 */
export const startPaperTradingAccount = (params) => {
  return /** @type {Promise<import('@/contracts/paperTrading').PaperTradingAccountResponse>} */ (
    request({
      url: '/paper-trading/accounts',
      method: 'post',
      data: params
    }).then(parsePaperTradingAccountResponse)
  )
}

/**
 * @param {string|number} accountId
 * @returns {Promise<import('@/contracts/paperTrading').PaperTradingSnapshot>}
 */
export const getPaperTradingAccount = (accountId) => {
  return /** @type {Promise<import('@/contracts/paperTrading').PaperTradingSnapshot>} */ (
    request({
      url: `/paper-trading/accounts/${accountId}`,
      method: 'get'
    }).then(parsePaperTradingAccountResponse)
  )
}

/**
 * @param {string|number} accountId
 * @param {import('@/contracts/paperTrading').PaperTradingBar} bar
 * @returns {Promise<import('@/contracts/paperTrading').PaperTradingAccountResponse>}
 */
export const feedPaperTradingBar = (accountId, bar) => {
  return /** @type {Promise<import('@/contracts/paperTrading').PaperTradingAccountResponse>} */ (
    request({
      url: `/paper-trading/accounts/${accountId}/bars`,
      method: 'post',
      data: bar
    }).then(parsePaperTradingAccountResponse)
  )
}

/**
 * @param {string|number} accountId
 * @param {{interval: string, signalSource?: string}} params
 * @returns {Promise<import('@/contracts/paperTrading').PaperTradingAccountResponse>}
 */
export const feedPaperTradingRealtimeBar = (accountId, params) => {
  return /** @type {Promise<import('@/contracts/paperTrading').PaperTradingAccountResponse>} */ (
    request({
      url: `/paper-trading/accounts/${accountId}/feed/realtime`,
      method: 'post',
      data: params
    }).then(parsePaperTradingAccountResponse)
  )
}

/**
 * @param {string|number} accountId
 * @returns {Promise<import('@/contracts/paperTrading').PaperTradingPerformanceResponse>}
 */
export const getPaperTradingPerformance = (accountId) => {
  return /** @type {Promise<import('@/contracts/paperTrading').PaperTradingPerformanceResponse>} */ (
    request({
      url: `/paper-trading/accounts/${accountId}/performance`,
      method: 'get'
    }).then(unwrapData)
  )
}

/**
 * @param {string|number} accountId
 * @returns {Promise<import('@/contracts/paperTrading').PaperTradingTradesResponse>}
 */
export const getPaperTradingTrades = (accountId) => {
  return /** @type {Promise<import('@/contracts/paperTrading').PaperTradingTradesResponse>} */ (
    request({
      url: `/paper-trading/accounts/${accountId}/trades`,
      method: 'get'
    }).then(unwrapData)
  )
}
