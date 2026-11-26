<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import { listMedicines } from '../../api/medicines'

const router = useRouter()
const keyword = ref('')
const categoryType = ref('')
const items = ref([])
const loading = ref(true)

const categories = [
  { key: '', label: '全部' },
  { key: 'OTC', label: '非处方药' },
  { key: 'PRESCRIPTION', label: '处方药' },
  { key: 'SPECIAL', label: '特殊管理' }
]

const CATEGORY_LABELS = { OTC: '非处方药', PRESCRIPTION: '处方药', SPECIAL: '特殊管理药品', CONTROLLED: '管制药品' }

const load = async () => {
  loading.value = true
  try {
    const list = await listMedicines({ keyword: keyword.value, categoryType: categoryType.value })
    items.value = list || []
  } catch (error) {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)

const changeCategory = (key) => {
  categoryType.value = key
  load()
}
</script>

<template>
  <div class="page page--plain">
    <AppNav title="药品知识" />
    <div class="content">
      <div class="stack mt-12">
        <van-search v-model="keyword" shape="round" placeholder="搜索药品名称或通用名" @search="load" @clear="load" />
        <div class="row-wrap">
          <span
            v-for="category in categories"
            :key="category.key"
            class="chip"
            :class="categoryType === category.key ? 'chip--brand' : 'chip--plain'"
            @click="changeCategory(category.key)"
          >
            {{ category.label }}
          </span>
        </div>

        <div class="notice notice--plain">
          <van-icon name="info-o" />
          <span>药品分类与说明书版本由管理员维护，前端不能自行标记或修改特殊药品；分类值以服务端返回为准。</span>
        </div>

        <van-skeleton v-if="loading" title :row="4" style="padding: 16px;" />

        <div v-else-if="items.length" class="card card--flat" style="padding: 0;">
          <div v-for="medicine in items" :key="medicine.id" class="list-cell" @click="router.push(`/medicines/${medicine.id}`)">
            <div class="icon"><van-icon name="medel-o" /></div>
            <div class="body">
              <h4>{{ medicine.displayName }}</h4>
              <p>通用名：{{ medicine.genericName }}</p>
              <p class="small">
                {{ CATEGORY_LABELS[medicine.categoryType] || medicine.categoryName }} · 说明书版本 {{ medicine.leaflet?.versionLabel || '-' }}
              </p>
            </div>
            <van-tag v-if="medicine.isSpecial" round plain type="danger">特殊药品</van-tag>
            <van-icon v-else name="arrow" color="#c8d2e0" />
          </div>
        </div>

        <EmptyState v-else title="没有匹配的药品" description="可以更换关键词或分类重试" icon="medel-o" />
      </div>
    </div>
  </div>
</template>
