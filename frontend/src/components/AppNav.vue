<script setup>
import { useRouter } from 'vue-router'

defineProps({
  title: { type: String, default: '' },
  back: { type: Boolean, default: true }
})

const router = useRouter()
const onClickLeft = () => {
  if (window.history.length > 1) router.back()
  else router.replace('/')
}
</script>

<template>
  <van-nav-bar class="app-nav" :title="title" :left-arrow="back" @click-left="onClickLeft">
    <template #right>
      <slot name="right" />
    </template>
  </van-nav-bar>
</template>

<style scoped>
/*
 * 标题栏固定在页首。
 *
 * 用 sticky 而不是 fixed：sticky 仍占据文档流的位置，内容不会在加载瞬间钻到它下面，
 * 也不必给每个页面补 padding-top（fixed 需要，而漏补一页就是一片内容被盖住）。
 *
 * z-index 取 15：要压住页面内容，但必须低于底部操作条（20）与各类弹层（1000+），
 * 否则弹出选择器时标题栏会浮在遮罩上面。
 */
.app-nav {
  position: sticky;
  top: 0;
  z-index: 15;
}
</style>
