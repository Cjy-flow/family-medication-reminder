<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import {
  createAdminMedicine,
  listAdminCategories,
  listAdminMedicines,
  updateAdminMedicine
} from '../../api/admin'
import { adminMedicineStatusLabels } from '../../mock/dataset'

const route = useRoute()
const router = useRouter()
const id = route.params.id
const isEdit = Boolean(id)

const form = reactive({
  name: '',
  displayName: '',
  categoryId: '',
  barcode: '',
  spec: '',
  batchNo: '',
  applicablePopulation: '',
  expiryDate: '',
  status: 'DRAFT'
})

const loading = ref(isEdit)
const notFound = ref(false)
const submitting = ref(false)
const categories = ref([])
const showCategoryPicker = ref(false)
const showDatePicker = ref(false)
const dateValue = ref([new Date().getFullYear(), new Date().getMonth() + 1, new Date().getDate()])

const categoryColumns = computed(() =>
  (categories.value || []).map((item) => ({ text: item.name, value: item.id }))
)
const categoryText = computed(() =>
  categories.value.find((item) => item.id === form.categoryId)?.name || form.categoryId || ''
)
/** 药品名、展示名、分类与条码缺一不可，避免提交到后端被校验拒绝。 */
const canSubmit = computed(() =>
  Boolean(form.name.trim() && form.displayName.trim() && form.categoryId && form.barcode.trim()) && !notFound.value
)

const setDateValue = (value) => {
  const parts = String(value || '').split('-').map(Number)
  if (parts.length === 3 && parts.every((part) => Number.isFinite(part))) dateValue.value = parts
}

onMounted(async () => {
  try {
    categories.value = (await listAdminCategories()) || []
  } catch (error) {
    categories.value = []
  }
  if (!isEdit) {
    loading.value = false
    return
  }
  try {
    const all = (await listAdminMedicines({})) || []
    const found = all.find((item) => item.id === id)
    if (found) {
      Object.assign(form, {
        name: found.name || '',
        displayName: found.displayName || '',
        categoryId: found.categoryId || '',
        barcode: found.barcode || '',
        spec: found.spec || '',
        batchNo: found.batchNo || '',
        applicablePopulation: found.applicablePopulation || '',
        expiryDate: found.expiryDate || '',
        status: found.status || 'DRAFT'
      })
      setDateValue(found.expiryDate)
    } else {
      notFound.value = true
    }
  } catch (error) {
    notFound.value = true
  } finally {
    loading.value = false
  }
})

const onCategoryConfirm = ({ selectedOptions, selectedValues }) => {
  const selected = selectedOptions?.[0]
  form.categoryId = selected?.value ?? selectedValues?.[0] ?? ''
  showCategoryPicker.value = false
}

const onDateConfirm = ({ selectedValues }) => {
  const [year, month, day] = selectedValues || []
  form.expiryDate = `${year}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`
  showDatePicker.value = false
}

const submit = async () => {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  try {
    const payload = {
      name: form.name.trim(),
      displayName: form.displayName.trim(),
      categoryId: form.categoryId,
      barcode: form.barcode.trim(),
      spec: form.spec.trim(),
      batchNo: form.batchNo.trim(),
      applicablePopulation: form.applicablePopulation.trim(),
      expiryDate: form.expiryDate,
      status: form.status
    }
    if (isEdit) await updateAdminMedicine(id, payload)
    else await createAdminMedicine(payload)
    showSuccessToast(isEdit ? '药品资料已更新' : '药品资料已创建')
    router.replace('/admin/medicines')
  } catch (error) {
    // 请求层已统一提示，保留表单便于修改
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <router-link to="/admin/medicines" class="admin-back-link"><van-icon name="arrow-left" /> 返回药品列表</router-link>
    </div>

    <div v-if="loading" class="admin-card"><van-skeleton title :row="8" style="padding: 16px;" /></div>

    <template v-else-if="notFound">
      <div class="notice notice--warn mb-12">
        <van-icon name="warning-o" />
        <span>没有找到这条药品资料，可能已被删除或尚未同步。请返回列表刷新后重试。</span>
      </div>
      <van-button size="small" round @click="router.replace('/admin/medicines')">返回药品列表</van-button>
    </template>

    <van-form v-else class="admin-card" @submit="submit">
      <div class="card-title" style="padding: 16px 16px 0;">{{ isEdit ? '编辑药品资料' : '新增药品资料' }}</div>
      <van-field
        v-model="form.name"
        label="药品名称"
        placeholder="请输入药品名称（必填）"
        maxlength="160"
        :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入药品名称' }]"
      />
      <van-field
        v-model="form.displayName"
        label="展示名称"
        placeholder="用户端展示名称（必填）"
        maxlength="160"
        :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入展示名称' }]"
      />
      <van-field
        :model-value="categoryText"
        label="药品分类"
        placeholder="选择分类（必填）"
        is-link
        readonly
        :rules="[{ validator: () => Boolean(form.categoryId), message: '请选择药品分类' }]"
        @click="showCategoryPicker = true"
      />
      <van-field
        v-model="form.barcode"
        label="条码"
        placeholder="请输入条码（必填，唯一）"
        maxlength="64"
        :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入条码' }]"
      />
      <van-field v-model="form.spec" label="规格" placeholder="例如 0.5g × 20 片" maxlength="100" />
      <van-field v-model="form.batchNo" label="批号" placeholder="请输入批号" maxlength="64" />
      <van-field v-model="form.applicablePopulation" label="适用人群" placeholder="例如 成人" maxlength="100" />
      <van-field
        :model-value="form.expiryDate || '请选择有效期'"
        label="有效期"
        is-link
        readonly
        @click="showDatePicker = true"
      />
      <van-field name="status" label="状态">
        <template #input>
          <van-radio-group v-model="form.status" direction="horizontal">
            <van-radio name="DRAFT">草稿</van-radio>
            <van-radio name="PUBLISHED">已上架</van-radio>
          </van-radio-group>
        </template>
      </van-field>
      <div class="notice notice--plain" style="margin: 12px 16px 0;">
        <van-icon name="info-o" />
        <span>状态：{{ adminMedicineStatusLabels[form.status] || form.status }}。下架可在列表中随时操作。</span>
      </div>
      <div style="padding: 16px;">
        <van-button
          block
          round
          type="primary"
          native-type="submit"
          :loading="submitting"
          :disabled="!canSubmit || submitting"
        >
          {{ isEdit ? '保存修改' : '创建药品资料' }}
        </van-button>
      </div>
    </van-form>

    <van-popup v-model:show="showCategoryPicker" position="bottom" round>
      <van-picker
        :columns="categoryColumns"
        :columns-field-names="{ text: 'text', value: 'value' }"
        @confirm="onCategoryConfirm"
        @cancel="showCategoryPicker = false"
      />
    </van-popup>

    <van-popup v-model:show="showDatePicker" position="bottom" round>
      <van-date-picker v-model="dateValue" title="选择有效期" @confirm="onDateConfirm" @cancel="showDatePicker = false" />
    </van-popup>
  </div>
</template>
