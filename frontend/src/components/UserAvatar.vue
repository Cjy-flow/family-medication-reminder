<script setup>
import { computed } from 'vue'
import { avatarBackground, avatarText, isAvatarImage } from '../utils/avatar'
import { usePrivateAvatar } from '../composables/usePrivateAvatar'

/*
 * 账号头像。抽成组件是因为「我的」页、个人资料页、头像选择面板都要画同一个东西，
 * 三处各写一份的话，改一次配色就得记得改三个地方。
 *
 * 两种来源共用同一个方框：「预置 emoji / 昵称首字」和「上传的图片」。
 * 尺寸、圆角、裁切都由这一层决定，调用方只传 size，
 * 这样换成图片之后各处头像的视觉尺寸不会跟着变。
 */
const props = defineProps({
  name: { type: String, default: '' },
  avatar: { type: String, default: '' },
  size: { type: Number, default: 64 }
})

const isImage = computed(() => isAvatarImage(props.avatar))
const background = computed(() => avatarBackground(props.avatar))
const text = computed(() => avatarText(props.avatar, props.name))
const imageSource = usePrivateAvatar(() => props.avatar)
</script>

<template>
  <div
    class="user-avatar"
    :style="{
      width: `${size}px`,
      height: `${size}px`,
      borderRadius: `${Math.round(size * 0.25)}px`,
      background,
      fontSize: `${Math.round(size * 0.42)}px`
    }"
    aria-hidden="true"
  >
    <img v-if="isImage && imageSource" :src="imageSource" alt="" class="user-avatar__img" />
    <template v-else>{{ text }}</template>
  </div>
</template>
