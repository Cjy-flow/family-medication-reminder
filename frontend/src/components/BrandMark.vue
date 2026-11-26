<script setup>
/*
 * 品牌图标只维护这一份：登录页、关于页、侧栏、管理后台共用。
 *
 * 之前登录页是「药丸 + 时钟」的线性图形，关于页和侧栏却是 💊 emoji，
 * 同一个产品在不同页面长着两张脸；emoji 还会随系统字体变形状、变颜色。
 *
 * tile 控制要不要蓝色渐变底板：登录/关于用底板，深色侧栏直接放白色图形。
 */
defineProps({
  size: { type: Number, default: 68 },
  radius: { type: Number, default: 19 },
  tile: { type: Boolean, default: true }
})
</script>

<template>
  <span
    class="brand-mark"
    :class="{ 'brand-mark--tile': tile }"
    :style="{ width: `${size}px`, height: `${size}px`, borderRadius: `${radius}px` }"
    aria-hidden="true"
  >
    <svg viewBox="0 0 64 64" fill="none" focusable="false">
      <rect
        x="15"
        y="10"
        width="25"
        height="44"
        rx="12.5"
        transform="rotate(35 27.5 32)"
        stroke="currentColor"
        stroke-width="3"
      />
      <path d="m17 25 20 14" stroke="currentColor" stroke-width="3" />
      <circle cx="45" cy="43" r="12" fill="#0876d1" stroke="currentColor" stroke-width="2.5" />
      <path
        d="M45 36v8h5"
        stroke="currentColor"
        stroke-width="2.5"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </svg>
  </span>
</template>

<style scoped>
.brand-mark {
  display: inline-grid;
  place-items: center;
  flex: none;
  color: #fff;
}
.brand-mark--tile {
  background: linear-gradient(145deg, #2699f5, #076ac5);
  box-shadow: 0 8px 18px rgba(8, 118, 209, 0.18);
}
.brand-mark svg {
  width: 78%;
  height: 78%;
}
</style>
