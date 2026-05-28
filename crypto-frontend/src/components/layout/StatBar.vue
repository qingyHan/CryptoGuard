<template>
  <!--
    StatBar —— 统一统计指标横条容器。
    各 view 顶部的"实时通道 / 总数 / 待处理 / ..." 都用本组件 + StatTile 组合。
    分隔线用 inset border 保证多行换行也对齐。
  -->
  <div class="stat-bar" :class="{ 'stat-bar--bordered': bordered }">
    <slot />
  </div>
</template>

<script setup>
defineProps({
  bordered: { type: Boolean, default: true },
})
</script>

<style scoped lang="scss">
.stat-bar {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: var(--space-6);
  padding: var(--space-3) var(--space-5);
  background: var(--color-bg-card);

  &.stat-bar--bordered {
    border: 1px solid var(--color-border-light);
    border-radius: var(--radius-lg);
    box-shadow: var(--shadow-xs);
  }

  /* tile 之间用细分隔线（除第一列）*/
  & > :deep(.stat-tile + .stat-tile),
  & > :deep(* + .stat-tile) {
    position: relative;
  }
  & > :deep(.stat-tile + .stat-tile)::before,
  & > :deep(* + .stat-tile)::before {
    content: '';
    position: absolute;
    left: calc(-1 * var(--space-6) / 2);
    top: 50%;
    transform: translateY(-50%);
    width: 1px;
    height: 60%;
    background: var(--color-border-light);
  }
}

@media (max-width: 768px) {
  .stat-bar {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
