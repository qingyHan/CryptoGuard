<template>
  <LoadErrorPlaceholder
    :loading="loading"
    :error="error"
    :empty="!loading && !error && items.length === 0"
    :rows="6"
    empty-text="暂无市场数据"
    @retry="emit('retry')"
  >
    <div class="market-overview">
      <el-row :gutter="20">
        <el-col
          v-for="item in visible"
          :key="item.symbol"
          :xs="24"
          :sm="12"
          :md="8"
          :lg="6"
        >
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
                <span class="stat-value high">{{ item.high24h ? formatPrice(item.high24h) : '--' }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">24H最低</span>
                <span class="stat-value low">{{ item.low24h ? formatPrice(item.low24h) : '--' }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">24H交易量</span>
                <span class="stat-value">{{ formatVolume(item.volume24h) }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">成交额</span>
                <span class="stat-value">{{ formatVolume((item.volume24h || 0) * (item.lastPrice || 0)) }}</span>
              </div>
            </div>

            <!--
              真实 sparkline：基于 24h 高/低/开/收 4 点合成简明趋势线。
              没有完整 priceHistory 时不再用硬编码 polygon 假动画（会出现拼接断崖），
              改为根据 lastPrice/open24h 投影出一段平滑曲线；显示意图：方向 + 区间。
            -->
            <div class="mini-chart">
              <svg viewBox="0 0 200 32" preserveAspectRatio="none" class="spark-svg" aria-hidden="true">
                <defs>
                  <linearGradient :id="`gradUp-${item.symbol}`" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stop-color="rgba(16,185,129,0.35)" />
                    <stop offset="100%" stop-color="rgba(16,185,129,0)" />
                  </linearGradient>
                  <linearGradient :id="`gradDown-${item.symbol}`" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stop-color="rgba(239,68,68,0.35)" />
                    <stop offset="100%" stop-color="rgba(239,68,68,0)" />
                  </linearGradient>
                </defs>
                <path
                  :d="sparkAreaPath(item)"
                  :fill="`url(#${changeDir(item) === 'up' ? 'gradUp' : 'gradDown'}-${item.symbol})`"
                  stroke="none"
                />
                <path
                  :d="sparkLinePath(item)"
                  fill="none"
                  :stroke="changeDir(item) === 'up' ? '#10b981' : '#ef4444'"
                  stroke-width="1.4"
                  stroke-linejoin="round"
                  stroke-linecap="round"
                />
              </svg>
            </div>

            <div class="card-action" @click.stop="emit('view-detail', item.symbol)">
              查看K线图
            </div>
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
  items:        { type: Array,   default: () => [] },
  loading:      { type: Boolean, default: false },
  error:        { type: [Boolean, String], default: false },
  visibleCount: { type: Number,  default: 20 }
})

const emit = defineEmits(['retry', 'view-detail', 'load-more'])

const visible = computed(() => props.items.slice(0, props.visibleCount))
const hasMore = computed(() => props.items.length > props.visibleCount)

const changeDir = (item) => (item.change24h || 0) >= 0 ? 'up' : 'down'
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

function _toPath(points, includeArea) {
  if (!points) {
    return includeArea
      ? 'M0,16 L200,16 L200,32 L0,32 Z'
      : 'M0,16 L200,16'
  }
  const max = Math.max(...points)
  const min = Math.min(...points)
  const range = max - min || 1
  const xs = [0, 50, 100, 150, 200]
  const ys = points.map((p) => 4 + (1 - (p - min) / range) * 24)
  const line = xs.map((x, i) => `${i === 0 ? 'M' : 'L'}${x},${ys[i].toFixed(2)}`).join(' ')
  if (!includeArea) return line
  return `${line} L200,32 L0,32 Z`
}

function sparkLinePath(item) {
  return _toPath(_samplePoints(item), false)
}
function sparkAreaPath(item) {
  return _toPath(_samplePoints(item), true)
}
</script>

<style scoped>
.market-overview {
  padding: 10px 0;
}

/* ---- 市场卡片 ---- */
.market-card {
  background: white;
  padding: 20px;
  border-radius: 12px;
  transition: all 0.3s ease;
  border-left: 4px solid #1890ff;
  margin-bottom: 20px;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.05);
  position: relative;
  overflow: hidden;
}

.market-card.up-border {
  border-left-color: #10b981;
}

.market-card.down-border {
  border-left-color: #ef4444;
}

.market-card.price-flash {
  animation: priceFlash 0.5s ease;
}

@keyframes priceFlash {
  0%, 100% { background-color: white; }
  50% { background-color: rgba(24, 144, 255, 0.1); }
}

.market-card:hover {
  transform: translateY(-5px);
  box-shadow: 0 8px 25px rgba(0, 0, 0, 0.12);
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
  color: #1a1a2e;
}

.symbol-icon {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: linear-gradient(135deg, #1890ff, #722ed1);
  color: white;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: bold;
}

.symbol-icon.up {
  background: linear-gradient(135deg, #10b981, #34d399);
}

.symbol-icon.down {
  background: linear-gradient(135deg, #ef4444, #f87171);
}

/* ---- 价格区域 ---- */
.price-section {
  margin-bottom: 15px;
}

.current-price {
  font-size: 26px;
  font-weight: bold;
  color: #1a1a2e;
  display: flex;
  align-items: center;
  gap: 5px;
  transition: color 0.3s;
}

.current-price.up {
  color: #10b981;
}

.current-price.down {
  color: #ef4444;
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
  color: #10b981;
}

.price-change.down {
  color: #ef4444;
}

/* ---- 统计网格 ---- */
.stats-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-bottom: 15px;
  padding: 12px;
  background: #f8fafc;
  border-radius: 8px;
}

.stat-item {
  display: flex;
  flex-direction: column;
}

.stat-label {
  font-size: 11px;
  color: #94a3b8;
  margin-bottom: 2px;
}

.stat-value {
  font-size: 13px;
  font-weight: 600;
  color: #334155;
}

.stat-value.high {
  color: #ef4444;
}

.stat-value.low {
  color: #10b981;
}

/* ---- 迷你趋势线（基于真实 open/high/low/last 四点）---- */
.mini-chart {
  height: 32px;
  margin-bottom: 10px;
  background: #f8fafc;
  border-radius: 6px;
  overflow: hidden;
  position: relative;
}

.spark-svg {
  width: 100%;
  height: 100%;
  display: block;
}

/* ---- 底部操作按钮 ---- */
.card-action {
  text-align: center;
  padding: 10px;
  background: linear-gradient(135deg, #e0f7fa 0%, #e8f5e9 100%);
  border-radius: 8px;
  font-size: 14px;
  font-weight: 600;
  color: #1890ff;
  cursor: pointer;
  transition: all 0.3s ease;
}

.card-action:hover {
  background: linear-gradient(135deg, #b2ebf2 0%, #c8e6c9 100%);
  transform: scale(1.02);
}

/* ---- 加载更多 ---- */
.load-more-wrapper {
  text-align: center;
  padding: 16px 0;
}
</style>
