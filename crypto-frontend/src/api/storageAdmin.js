import request from '@/utils/request'

export const getStorageOverview = () =>
  request({
    url: '/admin/storage/overview',
    method: 'get'
  })

export const getStorageUsageTrend = (days = 7) =>
  request({
    url: '/admin/storage/usage/trend',
    method: 'get',
    params: { days }
  })

export const getLifecyclePolicies = () =>
  request({
    url: '/admin/lifecycle/policies',
    method: 'get'
  })

export const updateLifecyclePolicy = (policyId, payload) =>
  request({
    url: `/admin/lifecycle/policies/${policyId}`,
    method: 'put',
    data: payload
  })

export const runLifecycleJob = (payload = {}) =>
  request({
    url: '/admin/lifecycle/jobs/run',
    method: 'post',
    data: payload
  })

export const getLifecycleJob = (jobId) =>
  request({
    url: `/admin/lifecycle/jobs/${jobId}`,
    method: 'get'
  })
