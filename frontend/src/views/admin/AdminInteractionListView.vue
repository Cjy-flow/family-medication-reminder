<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { showConfirmDialog, showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import {
  createAdminInteraction,
  listAdminInteractions,
  setAdminInteractionStatus,
  updateAdminInteraction
} from '../../api/admin'
import { adminCategoryStatusLabels, adminInteractionRiskLabels, adminMedicines } from '../../mock/dataset'

const items = ref([])
const loading = ref(true)
const submitting = ref(false)
const formVisible = ref(false)
const form = reactive({
  id: '',
  drugA: '',
  drugB: '',
  risk: 'MEDIUM',
  sourceTitle: '',
  sourceVersion: '',
  status: 'ACTIVE'
})

/** 来源标题与版本是审计追溯的依据，二者缺一不可。 */
const canSave = computed(() =>
  Boolean(form.drugA.trim() && form.drugB.trim() && form.sourceTitle.trim() && form.sourceVersion.trim())
)
const drugANameOf = (id) => adminMedicines.find((medicine) => medicine.id === id)?.name || id || '-'

const load = async () => {
  loading.value = true
  try {
    items.value = (await listAdminInteractions()) || []
  } catch (error) {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)

const openCreate = () => {
  Object.assign(form, {
    id: '', drugA: '', drugB: '', risk: 'MEDIUM', sourceTitle: '', sourceVersion: '', status: 'ACTIVE'
  })
  formVisible.value = true
}

const openEdit = (item) => {
  Object.assign(form, {
    id: item.id,
    drugA: item.drugA || '',
    drugB: item.drugB || '',
    risk: item.risk || 'MEDIUM',
    sourceTitle: item.sourceTitle || '',
    sourceVersion: item.sourceVersion || '',
    status: item.status || 'ACTIVE'
  })
  formVisible.value = true
}

const save = async () => {
  if (!canSave.value || submitting.value) return
  submitting.value = true
  try {
    const payload = {
      drugA: form.drugA.trim(),
      drugB: form.drugB.trim(),
      risk: form.risk,
      sourceTitle: form.sourceTitle.trim(),
      sourceVersion: form.sourceVersion.trim(),
      status: form.status
    }
    if (form.id) await updateAdminInteraction(form.id, payload)
    else await createAdminInteraction(payload)
    showSuccessToast(form.id ? '条目已更新' : '条目已创建')
    formVisible.value = false
    load()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    submitting.value = false
  }
}

const toggleStatus = async (item) => {
  const next = item.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'
  const label = next === 'ACTIVE' ? '启用' : '停用'
  try {
    await showConfirmDialog({
      title: `确认${label}`,
      message: `${label}后该相互作用条目是否参与展示将由后端决定，历史记录不会被删除。`
    })
  } catch (error) {
    return
  }
  try {
    await setAdminInteractionStatus(item.id, next)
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
      <span class="muted small">共 {{ items.length }} 条相互作用记录，每条都必须可追溯到来源标题与版本</span>
      <div class="admin-toolbar-spacer"></div>
      <router-link to="/admin/categories" class="small text-brand">药品分类维护 →</router-link>
      <van-button size="small" round type="primary" icon="plus" @click="openCreate">新增条目</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>相互作用条目只用于风险提示的展示，不构成诊断或用药建议；来源信息缺失的条目不允许提交。</span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <div v-else-if="items.length" class="admin-table-wrap">
        <table class="admin-table">
          <thead>
            <tr>
              <th>药品 A / 药品 B</th>
              <th class="col-nowrap">风险</th>
              <th>来源与版本</th>
              <th class="col-nowrap">状态</th>
              <th class="col-nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id">
              <td data-label="药品 A / 药品 B">
                <div class="cell-strong">{{ drugANameOf(item.drugA) }}</div>
                <div class="cell-sub">目录 id {{ item.drugA }} · 与 {{ item.drugB }}</div>
              </td>
              <td data-label="风险" class="col-nowrap"><StatusTag :status="item.risk" :labels="adminInteractionRiskLabels" /></td>
              <td data-label="来源与版本">
                <div>{{ item.sourceTitle }}</div>
                <div class="cell-sub">版本 {{ item.sourceVersion }} · {{ item.id }}</div>
              </td>
              <td data-label="状态" class="col-nowrap">
                <StatusTag :status="item.status" :labels="adminCategoryStatusLabels" />
              </td>
              <td data-label="操作" class="col-actions">
                <van-button size="mini" plain type="primary" @click="openEdit(item)">编辑</van-button>
                <van-button size="mini" plain @click="toggleStatus(item)">
                  {{ item.status === 'ACTIVE' ? '停用' : '启用' }}
                </van-button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-else class="admin-empty">
        <div class="admin-empty-title">暂无相互作用条目</div>
        <p class="admin-empty-desc">新增条目时需填写来源标题与版本</p>
      </div>
    </div>

    <van-popup v-model:show="formVisible" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>{{ form.id ? '编辑相互作用条目' : '新增相互作用条目' }}</span></div>
        <van-field
          v-model="form.drugA"
          label="药品 A"
          placeholder="请输入目录内药品 id（必填）"
          maxlength="100"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入药品 A' }]"
        />
        <van-field
          v-model="form.drugB"
          label="药品 B"
          placeholder="请输入药品 B（必填）"
          maxlength="100"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入药品 B' }]"
        />
        <van-field name="risk" label="风险等级">
          <template #input>
            <van-radio-group v-model="form.risk" direction="horizontal">
              <van-radio name="LOW">低</van-radio>
              <van-radio name="MEDIUM">中</van-radio>
              <van-radio name="HIGH">高</van-radio>
            </van-radio-group>
          </template>
        </van-field>
        <van-field
          v-model="form.sourceTitle"
          label="来源标题"
          placeholder="请输入来源标题（必填）"
          maxlength="200"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入来源标题' }]"
        />
        <van-field
          v-model="form.sourceVersion"
          label="来源版本"
          placeholder="请输入来源版本（必填）"
          maxlength="50"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入来源版本' }]"
        />
        <van-field name="status" label="状态">
          <template #input>
            <van-radio-group v-model="form.status" direction="horizontal">
              <van-radio name="ACTIVE">启用</van-radio>
              <van-radio name="INACTIVE">停用</van-radio>
            </van-radio-group>
          </template>
        </van-field>
        <div class="row mt-16">
          <van-button block round plain @click="formVisible = false">取消</van-button>
          <van-button block round type="primary" :loading="submitting" :disabled="!canSave || submitting" @click="save">保存</van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>
