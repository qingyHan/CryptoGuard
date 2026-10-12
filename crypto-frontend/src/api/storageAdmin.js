import request from '@/utils/request'
import {
  parseLifecycleJob,
  parseLifecyclePolicies,
  parseLifecyclePolicy,
  parseStorageOverview,
  parseStorageUsageTrend
} from '@/contracts/storageAdmin'

/** @param {Record<string, unknown>} config */
const requestData = (config) => request(config)

/** @returns {Promise<import('@/contracts/storageAdmin').StorageOverview>} */
export const getStorageOverview = () =>
  requestData({
    url: '/admin/storage/overview',
    method: 'get'
  }).then(parseStorageOverview)

/** @returns {Promise<import('@/contracts/storageAdmin').StorageUsagePoint[]>} */
export const getStorageUsageTrend = (days = 7) =>
  requestData({
    url: '/admin/storage/usage/trend',
    method: 'get',
    params: { days }
  }).then(parseStorageUsageTrend)

/** @returns {Promise<import('@/contracts/storageAdmin').LifecyclePolicy[]>} */
export const getLifecyclePolicies = () =>
  requestData({
    url: '/admin/lifecycle/policies',
    method: 'get'
  }).then(parseLifecyclePolicies)

/** @param {string|number} policyId @param {Partial<import('@/contracts/storageAdmin').LifecyclePolicy>} payload @returns {Promise<import('@/contracts/storageAdmin').LifecyclePolicy>} */
export const updateLifecyclePolicy = (policyId, payload) =>
  requestData({
    url: `/admin/lifecycle/policies/${policyId}`,
    method: 'put',
    data: payload
  }).then(parseLifecyclePolicy)

/** @param {import('@/contracts/storageAdmin').LifecycleJobRequest} payload */
export const runLifecycleJob = (payload = {}) =>
  requestData({
    url: '/admin/lifecycle/jobs/run',
    method: 'post',
    data: payload
  }).then(parseLifecycleJob)

/** @param {string|number} jobId @returns {Promise<import('@/contracts/storageAdmin').LifecycleJob>} */
export const getLifecycleJob = (jobId) =>
  requestData({
    url: `/admin/lifecycle/jobs/${jobId}`,
    method: 'get'
  }).then(parseLifecycleJob)
