/**
 * 统一布局组件出口（编辑风格 / Bloomberg-Terminal 灵感）
 * --------------------------------------------------------
 * 所有 view 的顶部、统计条都应使用本目录的组件，禁止再自造
 * "page-header" "stats-bar" 等独立 CSS。
 *
 * 使用模式：
 *   <PageShell eyebrow="MARKET" title="行情中心" description="多源融合 + Trust">
 *     <template #actions>
 *       <el-button>刷新</el-button>
 *     </template>
 *     <template #meta>
 *       <StatBar>
 *         <StatTile label="活跃币对" :value="42" />
 *         <StatTile label="24h 涨" :value="upCount" :delta="upPct" />
 *         <StatTile label="24h 跌" :value="downCount" :delta="-downPct" />
 *       </StatBar>
 *     </template>
 *     <!-- 主体内容 -->
 *   </PageShell>
 */
export { default as PageShell } from './PageShell.vue'
export { default as StatBar } from './StatBar.vue'
export { default as StatTile } from './StatTile.vue'
