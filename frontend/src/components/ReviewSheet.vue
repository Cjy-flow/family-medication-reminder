<script setup>
import { ref } from 'vue'
import { showToast } from 'vant'

const props = defineProps({
  title: { type: String, default: '填写处置说明' },
  placeholder: { type: String, default: '请填写说明，该内容会写入审计记录' },
  required: { type: Boolean, default: true },
  submitting: { type: Boolean, default: false }
})

const emit = defineEmits(['confirm'])

const show = ref(false)
const note = ref('')
const payload = ref(null)

const open = (data = null) => {
  payload.value = data
  note.value = ''
  show.value = true
}

const close = () => {
  show.value = false
}

const confirm = () => {
  if (props.required && !note.value.trim()) {
    showToast('请填写说明后提交')
    return
  }
  emit('confirm', { note: note.value.trim(), payload: payload.value })
}

defineExpose({ open, close })
</script>

<template>
  <van-popup v-model:show="show" position="bottom" round>
    <div style="padding: 16px;">
      <div class="card-title"><span>{{ title }}</span></div>
      <van-field
        v-model="note"
        type="textarea"
        rows="3"
        maxlength="300"
        show-word-limit
        :placeholder="placeholder"
      />
      <div class="row mt-16">
        <van-button block round plain @click="close">取消</van-button>
        <van-button block round type="primary" :loading="submitting" @click="confirm">确认提交</van-button>
      </div>
    </div>
  </van-popup>
</template>
