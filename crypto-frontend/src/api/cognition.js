import request from '@/utils/request'

/**
 * 获取预警智能追因与叙事分析数据 (Why-Engine)
 * 
 * @param {string|number} alertId 预警的 ID (支持 Long ID 或 UUID)
 * @returns {Promise<ApiResponse<WhyResponse>>}
 */
export const getWhyAnalysis = (alertId) => {
  return request({
    url: `/api/v2/cognition/why/${alertId}`,
    method: 'get'
  })
}
