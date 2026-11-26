<script setup>
import { computed, ref, watch } from 'vue'
import { showToast } from 'vant'
import { listMedicines } from '../api/medicines'

/**
 * 药品选择器：只列已发布的 OTC 药品。
 *
 * 新建提醒与"改药品"共用同一个目录与同一套过滤条件，
 * 各写一份的话，筛选规则（已发布、非特殊管理药品）迟早会漂开——
 * 而"改药品"这条路一旦放宽，就等于绕开了特殊药品管控。
 */
const props = defineProps({
  show: { type: Boolean, default: false },
  title: { type: String, default: '选择药品' },
  /** 当前已选药品 id，在列表里标出来，方便确认改成了哪一条 */
  selectedId: { type: String, default: '' }
})
const emit = defineEmits(['update:show', 'select'])

const keyword = ref('')
const medicines = ref([])
const loading = ref(false)

const filtered = computed(() => {
  const text = keyword.value.trim()
  return medicines.value.filter(
    (item) => !text || item.displayName.includes(text) || item.genericName.includes(text)
  )
})

// 首次打开时加载目录；之后复用，避免每次打开都重新请求
watch(
  () => props.show,
  async (visible) => {
    if (!visible || medicines.value.length || loading.value) return
    loading.value = true
    try {
      medicines.value = (await listMedicines({})) || []
    } catch (error) {
      // 请求层已统一提示
    } finally {
      loading.value = false
    }
  }
)

const close = () => emit('update:show', false)

const pick = (medicine) => {
  /*
   * 特殊管理药品不在客户端开放创建入口，后端会直接拒绝。
   * 与其让用户选中后收到一个 403，不如在列表里当场说明原因——
   * 这里只是提前解释，真正的闸门仍在服务端。
   */
  if (medicine.isSpecial) {
    showToast('特殊管理药品不能在客户端直接选用')
    return
  }
  emit('select', medicine)
  close()
}
</script>

<template>
  <van-popup :show="show" position="bottom" round style="height: 70%;" @update:show="emit('update:show', $event)">
    <div style="padding: 16px 16px 0;">
      <div class="card-title"><span>{{ title }}</span><span class="link" @click="close">关闭</span></div>
      <van-search v-model="keyword" placeholder="搜索药品名称或通用名" shape="round" />
    </div>
    <div style="max-height: calc(70vh - 120px); overflow-y: auto;">
      <div v-for="medicine in filtered" :key="medicine.id" class="list-cell" @click="pick(medicine)">
        <div class="icon"><van-icon name="medel-o" /></div>
        <div class="body">
          <h4>{{ medicine.displayName }}</h4>
          <p>{{ medicine.categoryName }} · 说明书 {{ medicine.leaflet?.versionLabel || '-' }}</p>
        </div>
        <van-tag v-if="medicine.isSpecial" round plain type="danger">特殊药品</van-tag>
        <van-icon v-else-if="medicine.id === selectedId" name="success" color="#1684e8" />
        <van-icon v-else name="arrow" color="#c8d2e0" />
      </div>
      <div v-if="!filtered.length" class="center muted small" style="padding: 24px;">
        {{ loading ? '加载中…' : '没有匹配的药品' }}
      </div>
    </div>
  </van-popup>
</template>
