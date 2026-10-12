<template>
  <LoadErrorPlaceholder
    :data-state="dataState"
    warning-text="行情列表同步失败，现有行情尚未完成重新核验。"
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
            :class="[`${changeDir(item)}-border`, { 'price-flash': item.priceFlash }]"
          >
            <div class="card-top">
              <div class="symbol-name">
                <span class="symbol-icon" :class="changeDir(item)">
                  {{ item.symbol.slice(0, 1) }}
                </span>
                {{ item.symbol }}
              </div>
              <el-tag
                :type="
                  changeDir(item) === 'up'
                    ? 'success'
                    : changeDir(item) === 'down'
                      ? 'danger'
                      : 'info'
                "
                size="small"
                effect="dark"
              >
                {{ changeText(item) }}
              </el-tag>
            </div>

            <div class="price-section">
              <div class="current-price" :class="item.priceDirection">
                {{ formatPrice(item.lastPrice, 2, 8) }}
                <small class="price-unit">{{ quoteAsset(item) }}</small>
                <span v-if="item.priceDirection === 'up'" class="price-arrow up">
                  <el-icon><Top /></el-icon>
                </span>
                <span v-else-if="item.priceDirection === 'down'" class="price-arrow down">
                  <el-icon><Bottom /></el-icon>
                </span>
              </div>
              <div class="price-change" :class="changeDir(item)">
                {{ changeDir(item) === 'up' ? '↑' : changeDir(item) === 'down' ? '↓' : '' }}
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
                <span class="stat-label">24H交易量 ({{ item.symbol.split('-')[0] }})</span>
                <span class="stat-value">{{ formatVolume(item.volume24h) }}</span>
              </div>
              <div class="stat-item">
                <span class="stat-label">24H成交额 ({{ quoteAsset(item) }})</span>
                <span class="stat-value">{{ formatVolume(item.quoteVolume24h) }}</span>
              </div>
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
  dataState: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: [Boolean, String], default: false },
  visibleCount: { type: Number, default: 20 }
})

const emit = defineEmits(['retry', 'view-detail', 'load-more'])

const safeItems = computed(() => (Array.isArray(props.items) ? props.items : []))
const visible = computed(() => safeItems.value.slice(0, props.visibleCount))
const hasMore = computed(() => safeItems.value.length > props.visibleCount)

const quoteAsset = (item) => item.symbol.split('-').at(-1)
const changeDir = (item) =>
  !Number.isFinite(item.change24h) || item.change24h === 0
    ? 'flat'
    : item.change24h > 0
      ? 'up'
      : 'down'
const changeText = (item) => {
  const value = item.change24h
  return Number.isFinite(value) ? (value > 0 ? '+' : '') + value.toFixed(2) + '%' : '--'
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

/* 24H 高/低价只是量级参考，不携带涨跌语义——
   历史上 high 染跌色、low 染涨色会造成"高位=看空"的误读，统一回归中性文字色。 */
.stat-value.high,
.stat-value.low {
  color: var(--color-text-primary);
}

.price-unit {
  font-size: var(--text-sm);
  color: var(--color-text-secondary);
  font-weight: normal;
}
.market-card.flat-border {
  border-left-color: var(--color-text-tertiary);
}
.price-change.flat {
  color: var(--color-text-secondary);
}

@media (prefers-reduced-motion: reduce) {
  .market-card.price-flash {
    animation: none;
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
