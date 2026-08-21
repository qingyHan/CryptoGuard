/**
 * Cognitive Co-pilot feature 统一入口
 *
 * 对应 1.3 战略规划 § 9 模块边界：所有"认知层"前端组件都在此 feature 内，
 * 与 alerts / market / strategies 等业务 feature 解耦，可独立替换 / 灰度。
 *
 * 暴露：
 *   - WhyDrawer            因果叙事抽屉（点击告警的"为什么"按钮触发）
 *   - EvidenceCard         证据节点卡片（被 WhyDrawer 复用）
 *   - ChatPanel            独立工作台内的多轮对话内容（call /api/cognition/chat）
 *   - DynamicViewRenderer  view_spec DSL → 动态图表渲染
 */
export { default as WhyDrawer } from './components/WhyDrawer.vue'
export { default as EvidenceCard } from './components/EvidenceCard.vue'
export { default as ChatPanel } from './components/ChatPanel.vue'
export { default as DynamicViewRenderer } from './components/DynamicViewRenderer.vue'
