<template>
  <!--
    PageShell —— 全站统一页面外壳
    ================================
    所有路由顶层 view 都用本组件包裹。提供：
      • 一致的最大宽度 / 内距 / 与侧栏的呼吸间距
      • 顶部 PageHeader 槽（标题与操作）
      • description / meta 槽（可选）
      • 主体内容（默认 slot）

    设计原则：紧凑的数据工作台，标题与操作同行，优先展示业务内容。
      • 无衬线 H1 保留页面语义，不使用营销页式大标题
      • 英文模块标识由全局导航展示，页面只保留必要徽章
      • 不允许 emoji 在标题里（emoji 让严肃工具像玩具）
      • 高频操作放右侧，副操作 dropdown
  -->
  <section class="page-shell">
    <!-- 每页保留一个语义 H1，英文模块标识由导航负责。 -->
    <header class="page-header" :class="{ 'page-header--bare': bare }">
      <div class="page-header__main">
        <div class="page-header__heading">
          <h1 class="page-header__title">
            <slot name="title">{{ resolvedTitle }}</slot>
            <span v-if="badge" class="page-header__badge">{{ badge }}</span>
          </h1>
          <p v-if="resolvedDescription || $slots.description" class="page-header__description">
            <slot name="description">{{ resolvedDescription }}</slot>
          </p>
        </div>
        <div v-if="$slots.actions" class="page-header__actions">
          <slot name="actions" />
        </div>
      </div>
      <!-- meta 槽：高级 / 实时状态条 / 自定义统计 banner 等 -->
      <div v-if="$slots.meta" class="page-header__meta">
        <slot name="meta" />
      </div>
    </header>

    <!-- 主体内容 -->
    <div class="page-shell__body" :class="bodyClass">
      <slot />
    </div>
  </section>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const props = defineProps({
  /** 紧跟标题的小徽章（如 LIVE / BETA / AUTO） */
  badge: { type: String, default: '' },
  /** 中文标题；不传则取 route.meta.title */
  title: { type: String, default: '' },
  /** 一句话描述；不传则取 route.meta.description */
  description: { type: String, default: '' },
  /** 极简模式：去掉外框白底，body 直接铺开 */
  bare: { type: Boolean, default: false },
  /** body 区域的额外 class（如需 .body--grid / .body--columns） */
  bodyClass: { type: [String, Object, Array], default: '' }
})

// 路由 meta 兜底：view 里无需重复声明，统一从 router 读
const route = useRoute()
const resolvedTitle = computed(() => props.title || route?.meta?.title || '')
const resolvedDescription = computed(() => props.description || route?.meta?.description || '')
</script>

<style scoped lang="scss">
.page-shell {
  /* 与左侧导航的呼吸间距统一为 var(--space-6)；
     不在这里设 max-width —— 让宽屏页面自由铺开（dashboard / market / lineage）。 */
  padding: var(--space-4) var(--space-5) var(--space-6);
  min-height: 100%;
  background: var(--color-bg-page);
  /* 路由切换入场淡入：纯 CSS animation，挂载即播放，与路由/Vue transition 解耦，
     不会阻塞视图挂载（替代此前会假死的 <transition mode="out-in">）。 */
  /* 不保留末帧 transform：否则 fixed Drawer/Dialog 会把 PageShell 当作包含块，
     高页面中的遮罩与输入区将错误地跟随文档高度。 */
  animation: page-shell-in var(--duration-page) var(--ease-out);
}

@keyframes page-shell-in {
  from {
    opacity: 0;
    transform: translateY(6px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@media (prefers-reduced-motion: reduce) {
  .page-shell {
    animation: none;
  }
}

.page-header {
  position: relative;
  padding-bottom: var(--space-3);
  margin-bottom: var(--space-4);
  border-bottom: 1px solid var(--color-border-light);

  &--bare {
    border-bottom: none;
    padding-bottom: 0;
    margin-bottom: var(--space-4);
  }
}

.page-header__main {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}

.page-header__heading {
  flex: 1 1 auto;
  min-width: 0;
}

.page-header__badge {
  font-size: 10px;
  font-weight: var(--font-weight-bold);
  letter-spacing: 0.08em;
  padding: 2px 8px;
  border-radius: var(--radius-sm);
  background: var(--color-brand-50);
  color: var(--color-brand-700);
  border: 1px solid var(--color-brand-200);
}

.page-header__title {
  margin: 0;
  font-family: var(--font-sans);
  font-size: 20px;
  line-height: 1.4;
  font-weight: var(--font-weight-semibold);
  letter-spacing: -0.015em;
  color: var(--color-text-primary);
}

.page-header__description {
  margin: var(--space-1) 0 0;
  font-size: var(--text-sm);
  color: var(--color-text-secondary);
  max-width: 72ch;
  line-height: 1.5;
}

.page-header__actions {
  display: flex;
  flex-wrap: wrap;
  min-width: 0;
  max-width: 100%;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}

.page-header__meta {
  margin-top: var(--space-3);
}

.page-shell__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-5);
}

@media (max-width: 768px) {
  .page-shell {
    padding: var(--space-4) var(--space-4) var(--space-6);
  }
  .page-header__title {
    font-size: 18px;
  }
  .page-header__main {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
