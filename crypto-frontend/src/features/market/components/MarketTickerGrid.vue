<template>
  <LoadErrorPlaceholder
    :loading="loading"
    :error="error"
    :empty="!loading && !error && items.length === 0"
    :rows="6"
    empty-text="当前没有可展示的市场数据"
    empty-action-text="重新加载"
    @retry="emit('retry')"
    @empty-action="emit('retry')"
  >
    <div class="market-overview">
      <el-row :gutter="16">
        <el-col v-for="item in visible" :key="item.symbol" :xs="24" :sm="12" :md="8" :lg="6">
          <div
            class="market-card"
            :class="[
              changeDir(item) === 'up' ? 'up-border' : 'down-border',
              { 'price-flash': item.priceFlash }
            ]"
          >
            <div class="card-top">
              <div class="symbol-name">
                <span class="symbol-icon" :class="changeDir(item)">
                  {{ item.symbol.slice(0, 1) }}
                </span>
                {{ item.symbol }}
              </div>
              <el-tag
                :type="changeDir(item) === 'up' ? 'success' : 'danger'"
                size="small"
                effect="dark"
              >
                {{ changeText(item) }}
              </el-tag>
            </div>

            <div class="price-section">
              <div class="current-price" :class="item.priceDirection">
                $ {{ formatPrice(item.lastPrice) }}
                <span v-if="item.priceDirection === 'up'" class="price-arrow up">
                  <el-icon><Top /></el-icon>
                </span>
                <span v-else-if="item.priceDirection === 'down'" class="price-arrow down">
                  <el-icon><Bottom /></el-icon>
                </span>
              </div>
              <div class="price-change" :class="changeDir(item)">
                {{ changeDir(item) === 'up' ? '↑' : '↓' }}
                {{ changeText(item) }}
              </div>
            </div>

            <div class="stats-grid">
              <div class="stat-item">
                <span class="stat-label">24H最高</span>
                <span class="stat-value high">{{
                  item.high24h ? formatPrice(item.high24h) : '--'
                }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">24H最低</span>
                <span class="stat-value low">{{
                  item.low24h ? formatPrice(item.low24h) : '--'
                }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">24H交易量</span>
                <span class="stat-value">{{ formatVolume(item.volume24h) }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">成交额</span>
                <span class="stat-value">{{
                  formatVolume((item.volume24h || 0) * (item.lastPrice || 0))
                }}</span>
              </div>
            </div>

            <!-- 迷你行情波形只表达真实 24h open/high/low/last，不添加虚构数据或装饰动效。 -->
            <div class="mini-chart" :class="changeDir(item)">
              <svg
                viewBox="0 0 200 40"
                preserveAspectRatio="none"
                class="spark-svg"
                aria-hidden="true"
              >
                <path
                  class="spark-line"
                  :d="sparkLinePath(item)"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="2"
                  stroke-linejoin="round"
                  stroke-linecap="round"
                />
              </svg>
              <span
                v-if="hasSpark(item)"
                class="spark-dot"
                :style="{ top: endpointTop(item) }"
              ></span>
            </div>

            <button
              type="button"
              class="card-action"
              :aria-label="`查看 ${item.symbol} K线图`"
              @click.stop="emit('view-detail', item.symbol)"
            >
              查看K线图
            </button>
          </div>
        </el-col>
      </el-row>

      <div v-if="hasMore" class="load-more-wrapper">
        <el-button type="primary" plain @click="emit('load-more')">
          加载更多 ({{ items.length - visible.length }} 剩余)
        </el-button>
      </div>
    </div>
  </LoadErrorPlaceholder>
</template>

<script setup>
import { computed } from 'vue'
import { Top, Bottom } from '@element-plus/icons-vue'
import { formatPrice, formatVolume } from '@/utils/formatters'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'

const props = defineProps({
  items: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: [Boolean, String], default: false },
  visibleCount: { type: Number, default: 20 }
})

const emit = defineEmits(['retry', 'view-detail', 'load-more'])

const visible = computed(() => props.items.slice(0, props.visibleCount))
const hasMore = computed(() => props.items.length > props.visibleCount)

const changeDir = (item) => ((item.change24h || 0) >= 0 ? 'up' : 'down')
const changeText = (item) => {
  const v = item.change24h || 0
  return (v >= 0 ? '+' : '') + v.toFixed(2) + '%'
}

/**
 * 用 24h 的 open/high/low/last 四个真实点合成一条简明趋势线。
 * 没有任何随机/装饰元素；同 item 始终渲染同样的曲线（无 jitter）。
 *
 * 坐标系：viewBox=200×32, padding 上下各 4px
 *   - x 等距 5 点：0, 50, 100, 150, 200
 *   - y 在 [4,28] 线性映射 [max, min]，确保最高点在顶、最低点在底
 *   - 起点 open，第 2 点 high*0.6+open*0.4（视觉上升再走 high），第 3 点 high，
 *     第 4 点 low（必经验底），第 5 点 last（收盘）
 *   - 数据缺失时返回单条水平基线（避免假动画）
 */
function _samplePoints(item) {
  const open = Number(item.open24h ?? item.lastPrice)
  const high = Number(item.high24h ?? item.lastPrice)
  const low = Number(item.low24h ?? item.lastPrice)
  const last = Number(item.lastPrice ?? open)
  if (![open, high, low, last].every(Number.isFinite)) return null
  if (high === low) return null
  return [open, (open + high) / 2, high, low, last]
}

// viewBox 0..200 × 0..40，曲线在 y[6,34] 区间，末端留白便于脉冲点显示
const X_COORDS = [4, 52, 100, 148, 196]
const Y_TOP = 6
const Y_BOTTOM = 34

function _coords(points) {
  const max = Math.max(...points)
  const min = Math.min(...points)
  const range = max - min || 1
  return points.map((p, i) => ({
    x: X_COORDS[i],
    y: Y_TOP + (1 - (p - min) / range) * (Y_BOTTOM - Y_TOP)
  }))
}

// Catmull-Rom → 三次贝塞尔，得到平滑样条（替代生硬折线）
function _smoothLine(pts) {
  let d = `M${pts[0].x},${pts[0].y.toFixed(2)}`
  for (let i = 0; i < pts.length - 1; i++) {
    const p0 = pts[i - 1] || pts[i]
    const p1 = pts[i]
    const p2 = pts[i + 1]
    const p3 = pts[i + 2] || p2
    const c1x = p1.x + (p2.x - p0.x) / 6
    const c1y = p1.y + (p2.y - p0.y) / 6
    const c2x = p2.x - (p3.x - p1.x) / 6
    const c2y = p2.y - (p3.y - p1.y) / 6
    d += ` C${c1x.toFixed(2)},${c1y.toFixed(2)} ${c2x.toFixed(2)},${c2y.toFixed(2)} ${p2.x},${p2.y.toFixed(2)}`
  }
  return d
}

function _toPath(points) {
  if (!points) {
    return 'M4,20 L196,20'
  }
  const pts = _coords(points)
  return _smoothLine(pts)
}

function hasSpark(item) {
  return _samplePoints(item) != null
}

function sparkLinePath(item) {
  return _toPath(_samplePoints(item))
}

// 末端"最新价"脉冲点的垂直位置（百分比），与曲线收盘点对齐
function endpointTop(item) {
  const points = _samplePoints(item)
  if (!points) return '50%'
  const last = _coords(points)[points.length - 1]
  return `${((last.y / 40) * 100).toFixed(1)}%`
}
</script>

<style scoped>
.market-overview {
  padding: 10px 0;
}

/* ---- 市场卡片 ---- */
.market-card {
  background: var(--color-bg-card);
  padding: 20px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-xl);
  transition:
    background var(--duration-base) var(--ease-out),
    border-color var(--duration-base) var(--ease-out);
  border-left: 4px solid var(--color-brand-500);
  margin-bottom: 20px;
  box-shadow: var(--shadow-xs);
  position: relative;
  overflow: hidden;
}

.market-card.up-border {
  border-left-color: var(--color-up);
}

.market-card.down-border {
  border-left-color: var(--color-down);
}

.market-card.price-flash.up-border {
  animation: priceFlashUp var(--duration-feedback) var(--ease-out);
}

.market-card.price-flash.down-border {
  animation: priceFlashDown var(--duration-feedback) var(--ease-out);
}

@keyframes priceFlashUp {
  0%,
  100% {
    background-color: var(--color-bg-card);
  }
  50% {
    background-color: var(--color-up-bg);
  }
}

@keyframes priceFlashDown {
  0%,
  100% {
    background-color: var(--color-bg-card);
  }
  50% {
    background-color: var(--color-down-bg);
  }
}

.market-card:hover {
  background: color-mix(in srgb, var(--color-bg-hover) 55%, var(--color-bg-card));
  border-color: var(--color-border-strong);
}

/* ---- 头部 ---- */
.card-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 15px;
}

.symbol-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: bold;
  color: var(--color-text-primary);
}

/* 币种头像统一实色（弃渐变，与 global.css 既定原则一致）：默认 brand，涨跌用金融语义色 */
.symbol-icon {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: var(--color-brand-500);
  color: var(--color-text-inverse);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: bold;
}

.symbol-icon.up {
  background: var(--color-up);
}

.symbol-icon.down {
  background: var(--color-down);
}

/* ---- 价格区域 ---- */
.price-section {
  margin-bottom: 15px;
}

.current-price {
  font-size: 26px;
  font-weight: bold;
  color: var(--color-text-primary);
  display: flex;
  align-items: center;
  gap: 5px;
  transition: color var(--duration-slow);
}

.current-price.up {
  color: var(--color-up);
}

.current-price.down {
  color: var(--color-down);
}

.price-arrow {
  font-size: 14px;
}

.price-change {
  font-size: 14px;
  font-weight: 500;
  margin-top: 5px;
  display: flex;
  align-items: center;
  gap: 2px;
}

.price-change.up {
  color: var(--color-up);
}

.price-change.down {
  color: var(--color-down);
}

/* ---- 统计网格 ---- */
.stats-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-bottom: 15px;
  padding: 12px;
  background: var(--color-bg-hover);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
}

.stat-item {
  display: flex;
  flex-direction: column;
}

.stat-label {
  font-size: 11px;
  color: var(--color-text-tertiary);
  margin-bottom: 2px;
}

.stat-value {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

/* [P1-5 修复] 24H 高/低价只是量级参考，不携带涨跌语义——
   历史上 high 染跌色、low 染涨色会造成"高位=看空"的误读，统一回归中性文字色。 */
.stat-value.high,
.stat-value.low {
  color: var(--color-text-primary);
}

/* ---- 迷你行情波形（真实 4 点 → 平滑样条）---- */
.mini-chart {
  height: 44px;
  margin-bottom: 10px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  overflow: hidden;
  position: relative;
  background: var(--color-bg-hover);
}
.mini-chart.up {
  color: var(--color-up);
}
.mini-chart.down {
  color: var(--color-down);
}

.spark-svg {
  width: 100%;
  height: 100%;
  display: block;
}

/* 曲线入场只用于显示路径，不制造额外行情变化。 */
.spark-line {
  stroke-dasharray: 320;
  stroke-dashoffset: 320;
  animation: sparkDraw var(--duration-line-draw) var(--ease-out) forwards;
}

/* 末端点标记最新价位置。 */
.spark-dot {
  position: absolute;
  right: 4px;
  width: 7px;
  height: 7px;
  margin-top: -3.5px;
  border-radius: 50%;
  pointer-events: none;
  background: currentColor;
}

@keyframes sparkDraw {
  to {
    stroke-dashoffset: 0;
  }
}
@media (prefers-reduced-motion: reduce) {
  .market-card.price-flash {
    animation: none;
  }

  .spark-line {
    animation: none;
    stroke-dashoffset: 0;
  }
}

/* ---- 底部操作按钮 ---- */
.card-action {
  width: 100%;
  text-align: center;
  padding: 10px;
  background: color-mix(in srgb, var(--color-brand-500) 10%, var(--color-bg-card));
  border: 1px solid color-mix(in srgb, var(--color-brand-500) 30%, var(--color-border-base));
  border-radius: var(--radius-lg);
  font-size: 14px;
  font-weight: 600;
  font-family: inherit;
  color: var(--color-brand-500);
  cursor: pointer;
  transition: background var(--duration-base) var(--ease-out);
}

.card-action:hover {
  background: color-mix(in srgb, var(--color-brand-500) 16%, var(--color-bg-card));
}

/* ---- 加载更多 ---- */
.load-more-wrapper {
  text-align: center;
  padding: 16px 0;
}
</style>
