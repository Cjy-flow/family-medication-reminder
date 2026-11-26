<script setup>
import { ref } from 'vue'
import { demoRuntime, demoMessage } from '../mock/runtime'

const closed = ref(false)
</script>

<template>
  <div v-if="demoRuntime.active && !closed" class="demo-strip">
    <span>演示数据模式 · {{ demoMessage() }}</span>
    <van-icon class="close" name="cross" @click="closed = true" />
  </div>
</template>
