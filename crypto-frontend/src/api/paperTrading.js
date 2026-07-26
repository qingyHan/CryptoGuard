import request from '@/utils/request'

export const startPaperTradingAccount = (params) => {
  return request({
    url: '/paper-trading/accounts',
    method: 'post',
    data: params
  })
}

export const getPaperTradingAccount = (accountId) => {
  return request({
    url: `/paper-trading/accounts/${accountId}`,
    method: 'get'
  })
}

export const feedPaperTradingBar = (accountId, bar) => {
  return request({
    url: `/paper-trading/accounts/${accountId}/bars`,
    method: 'post',
    data: bar
  })
}

export const feedPaperTradingRealtimeBar = (accountId, params) => {
  return request({
    url: `/paper-trading/accounts/${accountId}/feed/realtime`,
    method: 'post',
    data: params
  })
}

export const getPaperTradingPerformance = (accountId) => {
  return request({
    url: `/paper-trading/accounts/${accountId}/performance`,
    method: 'get'
  })
}

export const getPaperTradingTrades = (accountId) => {
  return request({
    url: `/paper-trading/accounts/${accountId}/trades`,
    method: 'get'
  })
}
