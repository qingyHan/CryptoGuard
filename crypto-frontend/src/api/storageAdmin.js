import request from '@/utils/request'

const requestData = (config) => request(config).then((response) => response?.data ?? response)

export const getStorageOverview = () =>
  requestData({
    url: '/admin/storage/overview',
    method: 'get'
  })

export const getStorageUsageTrend = (days = 7) =>
  requestData({
    url: '/admin/storage/usage/trend',
    method: 'get',
    params: { days }
  })

export const getLifecyclePolicies = () =>
  requestData({
    url: '/admin/lifecycle/policies',
    method: 'get'
  })

export const updateLifecyclePolicy = (policyId, payload) =>
  requestData({
    url: `/admin/lifecycle/policies/${policyId}`,
    method: 'put',
    data: payload
  })

export const runLifecycleJob = (payload = {}) =>
  requestData({
    url: '/admin/lifecycle/jobs/run',
    method: 'post',
    data: payload
  })

export const getLifecycleJob = (jobId) =>
  requestData({
    url: `/admin/lifecycle/jobs/${jobId}`,
    method: 'get'
  })
