<template>
  <!--
    PageShell —— 全站统一页面外壳
    ================================
    所有路由顶层 view 都用本组件包裹。提供：
      • 一致的最大宽度 / 内距 / 与侧栏的呼吸间距
      • 顶部 PageHeader 槽（强制三段式：eyebrow / title / actions）
      • description / meta 槽（可选）
      • 主体内容（默认 slot）

    设计原则（Bloomberg Terminal × Linear 编辑感）：
      • 衬线字体 H1（IBM Plex Serif）= 报刊编辑头条感
      • Eyebrow 是英文小型大写（如 "DATA INTELLIGENCE"），与中文 H1 形成层级
      • 不允许 emoji 在标题里（emoji 让严肃工具像玩具）
      • 高频操作放右侧，副操作 dropdown
  -->
  <section class="page-shell">
    <!-- 顶部：始终存在；只有 eyebrow + title 是必填 -->
    <header class="page-header" :class="{ 'page-header--bare': bare }">
      <div class="page-header__main">
        <div class="page-header__heading">
          <p v-if="resolvedEyebrow" class="page-header__eyebrow">
            {{ resolvedEyebrow }}
            <span v-if="badge" class="page-header__badge">{{ badge }}</span>
          </p>
          <h1 class="page-header__title">
            <slot name="title">{{ resolvedTitle }}</slot>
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
  /** 英文 module 名；不传则取 route.meta.eyebrow */
  eyebrow: { type: String, default: '' },
  /** 紧跟 eyebrow 的小徽章（如 LIVE / BETA / AUTO） */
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
const resolvedEyebrow = computed(() => props.eyebrow || route?.meta?.eyebrow || '')
const resolvedTitle = computed(() => props.title || route?.meta?.title || '')
const resolvedDescription = computed(() => props.description || route?.meta?.description || '')
</script>

<style scoped lang="scss">
.page-shell {
  /* 与左侧导航的呼吸间距统一为 var(--space-6)；
     不在这里设 max-width —— 让宽屏页面自由铺开（dashboard / market / lineage）。 */
  padding: var(--space-6) var(--space-6) var(--space-8);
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
  padding-bottom: var(--space-5);
  margin-bottom: var(--space-6);
  border-bottom: 1px solid var(--color-border-light);

  &--bare {
    border-bottom: none;
    padding-bottom: 0;
    margin-bottom: var(--space-5);
  }
}

.page-header__main {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-6);
  flex-wrap: wrap;
}

.page-header__heading {
  flex: 1 1 auto;
  min-width: 0;
}

.page-header__eyebrow {
  margin: 0 0 var(--space-2);
  font-family: var(--font-sans);
  font-size: 11px;
  font-weight: var(--font-weight-semibold);
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--color-text-tertiary);
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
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
  /* 衬线 + 大字号，与 sans 正文形成层级 */
  font-family: var(--font-display);
  font-size: 30px;
  line-height: 1.15;
  font-weight: var(--font-weight-semibold);
  letter-spacing: -0.015em;
  color: var(--color-text-primary);
}

.page-header__description {
  margin: var(--space-3) 0 0;
  font-size: var(--text-base);
  color: var(--color-text-secondary);
  max-width: 72ch;
  line-height: var(--leading-loose);
}

.page-header__actions {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}

.page-header__meta {
  margin-top: var(--space-5);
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
    font-size: 24px;
  }
  .page-header__main {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
