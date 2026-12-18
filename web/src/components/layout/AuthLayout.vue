<script setup lang="ts">
</script>

<template>
  <div
    class="min-h-screen flex-center bg-base text-primary p-[var(--jc-space-6)] relative overflow-hidden"
    :style="{ backgroundImage: 'var(--jc-auth-bg)' }"
  >
    <div
      class="absolute inset-0 pointer-events-none"
      :style="{ background: 'var(--jc-auth-overlay)' }"
    />
    <div
      class="relative w-full max-w-[440px] bg-glass rounded-[var(--jc-radius-2xl)] shadow-card-xl p-[var(--jc-space-8)] border border-default backdrop-blur-[18px]"
    >
      <slot />
    </div>
  </div>
</template>
