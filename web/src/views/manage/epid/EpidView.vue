<script setup lang="ts">
/**
 * 集名归一（epid）单页 —— 2026-11-18 从「系统设置」里抽出来独立成页。
 *
 * 内容：`EpidDeriveCard`（结果指标 + 补缺/清空重建 + 源头校正状态）。
 * 路由：`/manage/epid`（侧栏「采集与任务」组 → 集名归一）
 */
import EpidDeriveCard from './EpidDeriveCard.vue'
</script>

<template>
  <div class="flex flex-1 min-h-0 flex-col gap-[var(--jc-space-4)]">
    <EpidDeriveCard />
  </div>
</template>
