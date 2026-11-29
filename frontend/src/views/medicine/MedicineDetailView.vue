<script setup>
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import { getMedicine, getMedicineInteractions } from '../../api/medicines'
import { formatDateTime } from '../../utils/format'

const route = useRoute()
const router = useRouter()

const medicine = ref(null)
const interactions = ref([])
const loading = ref(true)

const CATEGORY_LABELS = { OTC: '非处方药', PRESCRIPTION: '处方药', SPECIAL: '特殊管理药品', CONTROLLED: '管制药品' }
const RISK_COLORS = { HIGH: 'danger', MEDIUM: 'warning', LOW: 'primary' }

onMounted(async () => {
  const id = route.params.id
  try {
    // 说明书与相互作用分开取：知识库接口失败不应连带把整个药品详情页打空
    const [detail, hits] = await Promise.all([
      getMedicine(id),
      getMedicineInteractions(id).catch(() => [])
    ])
    medicine.value = detail || null
    interactions.value = Array.isArray(hits) ? hits : []
  } catch (error) {
    medicine.value = null
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div class="page page--plain">
    <AppNav title="药品详情" />
    <div class="content">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <template v-else-if="medicine">
        <div class="hero hero--tight">
          <p>{{ CATEGORY_LABELS[medicine.categoryType] || medicine.categoryName }}</p>
          <h1>{{ medicine.displayName }}</h1>
          <small>通用名：{{ medicine.genericName }} · 分类版本 v{{ medicine.categoryVersion }}</small>
          <small v-if="medicine.barcode">包装条码：{{ medicine.barcode }}（可在计划录入时扫码匹配）</small>
        </div>

        <div v-if="medicine.isSpecial" class="stack mt-12">
          <div class="notice notice--danger">
            <van-icon name="warning-o" />
            <span>
              该药品被标记为特殊管理药品：系统仅提供说明书查阅，不提供创建提醒的入口。
            </span>
          </div>
          <p v-if="medicine.specialBasis" class="muted small" style="margin: 0;">分类依据：{{ medicine.specialBasis }}</p>
        </div>

        <div class="card" :class="{ 'card--lift': !medicine.isSpecial }" style="margin-top: 12px;">
          <div class="card-title"><span>说明书（已审核版本）</span></div>
          <div class="kv"><span class="kv-label">说明书标题</span><span class="kv-value">{{ medicine.leaflet?.title || '-' }}</span></div>
          <div class="kv"><span class="kv-label">版本</span><span class="kv-value">{{ medicine.leaflet?.versionLabel || '-' }}</span></div>
          <div class="kv"><span class="kv-label">审核人</span><span class="kv-value">{{ medicine.leaflet?.reviewerName || '-' }}</span></div>
          <div class="kv"><span class="kv-label">发布时间</span><span class="kv-value">{{ formatDateTime(medicine.leaflet?.publishedAt) }}</span></div>
          <p class="muted small mt-12" style="margin-bottom: 0; line-height: 1.7;">{{ medicine.leaflet?.content }}</p>
        </div>

        <!-- 可核对来源的本地知识库摘录：每条都带来源标题与版本，不替换说明书 -->
        <div class="section-title">药物相互作用（本地知识库摘录）</div>
        <div class="card card--flat">
          <template v-if="interactions.length">
            <div v-for="item in interactions" :key="item.id" class="interaction-item">
              <div class="interaction-head">
                <strong>与 {{ item.interactingGeneric }} 合用</strong>
                <van-tag :type="RISK_COLORS[item.riskLevel] || 'default'">{{ item.riskLabel }}风险</van-tag>
              </div>
              <p class="muted small">{{ item.summary }}</p>
              <p class="muted small">建议：{{ item.advice }}</p>
              <p class="muted small interaction-source">来源：{{ item.sourceTitle }} · {{ item.sourceVersion }}</p>
            </div>
            <p class="muted small" style="margin: 10px 0 0;">以上仅为资料摘录，不构成用药建议；是否合用请遵医嘱或咨询药师。未列出的组合不代表可以同服。</p>
          </template>
          <p v-else class="muted small" style="margin: 0;">本地知识库暂未收录该药的相互作用资料。资料不足不等于安全，合用前请查阅说明书或咨询药师。</p>
        </div>

        <div class="section-title">可执行操作</div>
        <div class="card card--flat">
          <template v-if="medicine.isSpecial">
            <p class="muted small" style="margin: 0 0 12px;">特殊管理药品不能在系统内创建提醒，请遵医嘱线下使用。</p>
            <van-button block plain disabled>不可直接创建提醒</van-button>
          </template>
          <template v-else-if="medicine.categoryType === 'OTC'">
            <p class="muted small" style="margin: 0 0 12px;">你可以为该药品添加本人的 OTC 用药提醒，提醒内容由你自行填写。</p>
            <van-button block round type="primary" @click="router.push({ path: '/reminders/new', query: { medicineId: medicine.id } })">
              添加 OTC 提醒
            </van-button>
          </template>
          <template v-else>
            <p class="muted small" style="margin: 0 0 12px;">处方药仅提供说明书查阅，系统不提供创建提醒的入口。</p>
            <van-button block plain disabled>处方药仅支持资料查阅</van-button>
          </template>
        </div>
      </template>

      <EmptyState v-else title="药品不存在或未发布" description="请返回药品列表重新选择" icon="medel-o" />
    </div>
  </div>
</template>

<style scoped>
.interaction-item { padding: 12px 0; border-bottom: 1px solid #eef1f6; }
.interaction-item:last-of-type { border-bottom: none; }
.interaction-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 6px; }
.interaction-item p { margin: 4px 0; line-height: 1.6; }
.interaction-source { font-size: 11px; opacity: .8; }
</style>
