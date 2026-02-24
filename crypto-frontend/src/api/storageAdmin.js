import request from '@/utils/request'

export const getStorageOverview = () => request({
  url: '/v2/admin/storage/overview',
  method: 'get'
})

export const getStorageUsageTrend = (days = 7) => request({
  url: '/v2/admin/storage/usage/trend',
  method: 'get',
  params: { days }
})

export const getLifecyclePolicies = () => request({
  url: '/v2/admin/lifecycle/policies',
  method: 'get'
})

export const updateLifecyclePolicy = (policyId, payload) => request({
  url: `/v2/admin/lifecycle/policies/${policyId}`,
  method: 'put',
  data: payload
})

export const runLifecycleJob = (payload = {}) => request({
  url: '/v2/admin/lifecycle/jobs/run',
  method: 'post',
  data: payload
})

export const getLifecycleJob = (jobId) => request({
  url: `/v2/admin/lifecycle/jobs/${jobId}`,
  method: 'get'
})

