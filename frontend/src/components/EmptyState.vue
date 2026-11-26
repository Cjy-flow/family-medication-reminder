<script setup>
defineProps({
  title: { type: String, default: '暂无数据' },
  description: { type: String, default: '' },
  icon: { type: String, default: 'notes-o' }
})
</script>

<template>
  <div class="empty-wrap">
    <van-icon :name="icon" size="44" color="#c8d2e0" />
    <p class="empty-title mt-12">{{ title }}</p>
    <p v-if="description" class="muted small">{{ description }}</p>
    <slot />
  </div>
</template>
