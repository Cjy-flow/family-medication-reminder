<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { listAdminMedicines, setAdminMedicineStatus } from '../../api/admin'
import { adminCategories, adminMedicineStatusLabels } from '../../mock/dataset'

const router = useRouter()
const items = ref([])
const loading = ref(true)
const status = ref('')
const keyword = ref('')

const statusTabs = [
  { key: '', label: '全部' },
  { key: 'PUBLISHED', label: '已上架' },
  { key: 'DRAFT', label: '草稿' },
  { key: 'RETIRED', label: '已下架' }
]

const categoryNameOf = (item) =>
  item.categoryName || adminCategories.find((category) => category.id === item.categoryId)?.name || item.categoryId || '-'
const editRoute = (item) => ({ name: 'admin-medicine-edit', params: { id: item.id } })

const load = async () => {
  loading.value = true
  try {
    items.value = (await listAdminMedicines({ status: status.value, keyword: keyword.value.trim() })) || []
  } catch (error) {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)

const changeStatus = (key) => {
  status.value = key
  load()
}

const setMedicineStatus = async (item, next) => {
  const label = next === 'PUBLISHED' ? '上架' : '下架'
  const message = next === 'PUBLISHED'
    ? `上架后，用户可在药品目录中查看「${item.name}」。`
    : item.status === 'DRAFT'
      ? `将草稿「${item.name}」移至“已下架”？药品资料会保留，用户端仍不可见。`
      : `下架后，用户将无法在药品目录中找到「${item.name}」。历史提醒不受影响。`
  try {
    await showConfirmDialog({
      title: `确认${label}`,
      message
    })
  } catch (error) {
    return
  }
  try {
    await setAdminMedicineStatus(item.id, next)
    showSuccessToast(`已${label}`)
    load()
  } catch (error) {
    // 请求层已统一提示
  }
}
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <div class="admin-filters">
        <span
          v-for="tab in statusTabs"
          :key="tab.key || 'all'"
          class="chip"
          :class="status === tab.key ? 'chip--brand' : 'chip--plain'"
          @click="changeStatus(tab.key)"
        >
          {{ tab.label }}
        </span>
      </div>
      <div class="admin-toolbar-spacer"></div>
      <van-field v-model="keyword" placeholder="搜索药品名 / 条码 / 批号" clearable style="width: 260px;" @keyup.enter="load" />
      <van-button size="small" round @click="load">查询</van-button>
      <van-button size="small" round type="primary" icon="plus" @click="router.push('/admin/medicines/new')">新增药品</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>这里只维护已审核的药品资料与版本信息，不提供诊断、处方或剂量建议。条码在后端是唯一键，重复会被拒绝。</span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <div v-else-if="items.length" class="admin-table-wrap">
        <table class="admin-table admin-table--wide">
          <thead>
            <tr>
              <th>药品名称</th>
              <th class="col-nowrap">分类</th>
              <th class="col-nowrap">条码</th>
              <th>规格 / 批号</th>
              <th class="col-nowrap">有效期</th>
              <th class="col-nowrap">状态</th>
              <th class="col-nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id">
              <td data-label="药品名称">
                <div class="cell-strong">{{ item.name }}</div>
                <div v-if="item.displayName && item.displayName !== item.name" class="cell-sub">{{ item.displayName }}</div>
              </td>
              <td data-label="分类" class="col-nowrap">{{ categoryNameOf(item) }}</td>
              <td data-label="条码" class="col-nowrap">{{ item.barcode || '-' }}</td>
              <td data-label="规格 / 批号">
                <div>{{ item.spec || '-' }}</div>
                <div class="cell-sub">批号 {{ item.batchNo || '-' }} · {{ item.applicablePopulation || '适用人群未填写' }}</div>
              </td>
              <td data-label="有效期" class="col-nowrap">{{ item.expiryDate || '-' }}</td>
              <td data-label="状态" class="col-nowrap"><StatusTag :status="item.status" :labels="adminMedicineStatusLabels" /></td>
              <td data-label="操作" class="col-actions">
                <van-button size="mini" plain type="primary" @click="router.push(editRoute(item))">编辑</van-button>
                <van-button v-if="item.status !== 'PUBLISHED'" size="mini" plain @click="setMedicineStatus(item, 'PUBLISHED')">
                  上架
                </van-button>
                <van-button v-if="item.status !== 'RETIRED'" size="mini" plain type="danger" @click="setMedicineStatus(item, 'RETIRED')">
                  下架
                </van-button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-else class="admin-empty">
        <div class="admin-empty-title">没有匹配的药品资料</div>
        <p class="admin-empty-desc">可调整状态或关键字，或新增一条药品资料</p>
      </div>
    </div>
  </div>
</template>
