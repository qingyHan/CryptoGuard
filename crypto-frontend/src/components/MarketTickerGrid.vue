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

            <div class="mini-chart">
              <div class="spark-line" :class="changeDir(item) === 'up' ? 'up-line' : 'down-line'" />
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

/* ---- 迷你图表动画 ---- */
.mini-chart {
  height: 32px;
  margin-bottom: 10px;
  background: #f8fafc;
  border-radius: 6px;
  overflow: hidden;
  position: relative;
}

.spark-line {
  width: 200%;
  height: 100%;
  position: absolute;
  top: 0;
  left: 0;
  animation: sparkScroll 4s linear infinite;
}

.spark-line::before,
.spark-line::after {
  content: '';
  position: absolute;
  top: 0;
  width: 50%;
  height: 100%;
}

.spark-line::before {
  left: 0;
}

.spark-line::after {
  left: 50%;
}

/* 涨 - 绿色波形 */
.spark-line.up-line::before,
.spark-line.up-line::after {
  background: linear-gradient(180deg, rgba(16, 185, 129, 0.25), rgba(16, 185, 129, 0.02));
  clip-path: polygon(
    0% 70%, 4% 55%, 8% 60%, 12% 45%, 16% 50%,
    20% 40%, 24% 55%, 28% 35%, 32% 45%, 36% 30%,
    40% 40%, 44% 25%, 48% 35%, 52% 30%, 56% 45%,
    60% 35%, 64% 50%, 68% 40%, 72% 55%, 76% 38%,
    80% 48%, 84% 32%, 88% 42%, 92% 28%, 96% 38%, 100% 30%,
    100% 100%, 0% 100%
  );
}

/* 跌 - 红色波形 */
.spark-line.down-line::before,
.spark-line.down-line::after {
  background: linear-gradient(180deg, rgba(239, 68, 68, 0.25), rgba(239, 68, 68, 0.02));
  clip-path: polygon(
    0% 30%, 4% 40%, 8% 35%, 12% 50%, 16% 45%,
    20% 55%, 24% 42%, 28% 60%, 32% 50%, 36% 65%,
    40% 55%, 44% 70%, 48% 60%, 52% 65%, 56% 50%,
    60% 60%, 64% 48%, 68% 58%, 72% 45%, 76% 55%,
    80% 50%, 84% 62%, 88% 55%, 92% 68%, 96% 58%, 100% 65%,
    100% 100%, 0% 100%
  );
}

/* 涨 - 顶部描边线 */
.spark-line.up-line {
  border-top: none;
}

.spark-line.up-line::before {
  border-top: 2px solid transparent;
  background-clip: padding-box;
}

/* 跌 - 顶部描边线 */
.spark-line.down-line::before {
  border-top: 2px solid transparent;
  background-clip: padding-box;
}

@keyframes sparkScroll {
  0% { transform: translateX(0); }
  100% { transform: translateX(-50%); }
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
