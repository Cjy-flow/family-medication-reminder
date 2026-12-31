<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import { isDemoAccountSession } from '../../api/request'
import { listAdminMedicines, listLeaflets, createLeaflet, updateLeaflet, setLeafletStatus } from '../../api/admin'

const route = useRoute()
const directMedicineId = route.query.medicineId || ''

const medicines = ref([])
const selected = ref('')
const entries = ref([])
const loading = ref(false)
const saving = ref(false)
const failed = ref(false)
const editor = ref(null)
const showMedicinePicker = ref(false)
const medicineKeyword = ref('')
const labels = { DRAFT: '草稿', PUBLISHED: '已发布', RETIRED: '已下架' }
const required = [{ required: true, message: '请填写此项' }]

/** 说明书结构化条目：键对应后端 LeafletView 字段，缺失时前端展示“待补充”。 */
const sectionDefs = [
  { key: 'ingredients', label: '成分' },
  { key: 'indications', label: '适应症 / 功能主治' },
  { key: 'dosage', label: '用法用量' },
  { key: 'contraindications', label: '禁忌' },
  { key: 'adverseReactions', label: '不良反应' },
  { key: 'precautions', label: '注意事项' },
  { key: 'specialPopulations', label: '特殊人群' },
  { key: 'interactions', label: '药物相互作用' }
]

const medicine = computed(() => medicines.value.find((item) => item.id === selected.value))

/** 药品选择器优先展示「药品名称 + 规格 + 生产厂家」，缺项再补剂型或批准文号。 */
const medicineLabel = (item) => {
  const parts = [item.displayName || item.name, item.spec, item.manufacturer]
    .filter((part) => part && part.trim())
  if (!parts.includes(item.dosageForm) && item.dosageForm) parts.push(item.dosageForm)
  return parts.join(' · ') || item.name || item.id
}

const filteredMedicines = computed(() => {
  const kw = medicineKeyword.value.trim().toLowerCase()
  if (!kw) return medicines.value
  return medicines.value.filter((item) =>
    [item.name, item.displayName, item.tradeName, item.dosageForm, item.manufacturer, item.spec, item.barcode, item.approvalNumber]
      .some((value) => (value || '').toLowerCase().includes(kw))
  )
})

const published = computed(() => entries.value.filter((entry) => entry.status === 'PUBLISHED'))
/** 现行有效：最新发布的已发布版本；无已发布版本时为 null。 */
const currentEffective = computed(() => {
  if (!published.value.length) return null
  const withTime = published.value.filter((entry) => entry.publishedAt)
  const sorted = [...withTime].sort((a, b) => (b.publishedAt || '').localeCompare(a.publishedAt || ''))
  return sorted[0] || published.value[published.value.length - 1]
})
const historyEntries = computed(() =>
  entries.value.filter((entry) => entry !== currentEffective.value)
    .sort((a, b) => (b.publishedAt || '').localeCompare(a.publishedAt || ''))
)

async function loadEntries() {
  if (isDemoAccountSession()) {
    failed.value = true
    entries.value = []
    return
  }
  loading.value = true
  failed.value = false
  entries.value = []
  try {
    if (selected.value) entries.value = await listLeaflets(selected.value)
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}

async function load() {
  if (isDemoAccountSession()) {
    failed.value = true
    entries.value = []
    return
  }
  try {
    if (!medicines.value.length) medicines.value = await listAdminMedicines()
    if (directMedicineId && medicines.value.some((item) => item.id === directMedicineId)) {
      selected.value = directMedicineId
    } else if (!selected.value) {
      selected.value = medicines.value[0]?.id || ''
    }
  } catch {
    medicines.value = []
  }
  await loadEntries()
}

let directApplied = false
onMounted(() => {
  directApplied = Boolean(directMedicineId)
  load()
})

const selectMedicine = (item) => {
  selected.value = item.id
  showMedicinePicker.value = false
  medicineKeyword.value = ''
  loadEntries()
}

function newEditor() {
  const base = { id: null, title: '', versionLabel: '', content: '', status: 'DRAFT' }
  sectionDefs.forEach((section) => { base[section.key] = '' })
  return base
}

async function mutate(action) {
  if (saving.value) return
  saving.value = true
  try {
    await action()
    editor.value = null
    showSuccessToast('已保存')
    await loadEntries()
  } catch {
    // 请求层显示服务端错误，保留原输入。
  } finally {
    saving.value = false
  }
}

function save() {
  const data = { title: editor.value.title, versionLabel: editor.value.versionLabel, content: editor.value.content }
  sectionDefs.forEach((section) => { data[section.key] = editor.value[section.key] })
  return mutate(() => (editor.value.id ? updateLeaflet(editor.value.id, data) : createLeaflet(selected.value, data)))
}

async function change(row, status) {
  try {
    await showConfirmDialog({
      title: labels[status],
      message: `确认将「${row.title}」${row.versionLabel} 的状态改为“${labels[status]}”？`
    })
  } catch {
    return
  }
  return mutate(() => setLeafletStatus(row.id, status))
}
</script>

<template>
  <section>
    <div class="admin-toolbar">
      <van-field
        :model-value="medicine ? medicineLabel(medicine) : '请选择药品'"
        label="药品"
        is-link
        readonly
        class="medicine-picker-field"
        :disabled="loading || saving"
        @click="showMedicinePicker = true"
      />
      <van-button
        type="primary"
        size="small"
        round
        icon="plus"
        :disabled="!medicine || loading || saving || failed"
        @click="editor = newEditor()"
      >
        新增说明书
      </van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>说明书内容须来自真实、可核对的资料来源，不自动编造适应症、禁忌或剂量；缺失信息留空，详情会标记「待补充」。未审核、草稿或已下架的说明书不会作为公开知识提供给 AI。</span>
    </div>

    <van-loading v-if="loading" />
    <van-empty v-else-if="failed" description="说明书读取失败，请连接后台并使用管理员账号登录">
      <van-button size="small" @click="load">重试</van-button>
    </van-empty>
    <van-empty v-else-if="!entries.length" :description="medicine ? '该药品暂无说明书' : '请先选择药品'" />

    <template v-else>
      <article v-if="currentEffective" class="leaflet-current">
        <van-tag type="success">现行有效</van-tag>
        <strong>{{ currentEffective.title }} · {{ currentEffective.versionLabel }}</strong>
        <p>审核人 {{ currentEffective.reviewerName || currentEffective.reviewedBy || '—' }}　发布时间 {{ (currentEffective.publishedAt || '').replace('T', ' ') || '—' }}</p>
        <details>
          <summary>查看内容</summary>
          <div class="leaflet-sections">
            <template v-for="section in sectionDefs" :key="section.key">
              <h4>{{ section.label }}</h4>
              <p class="content">{{ currentEffective[section.key] || '待补充' }}</p>
            </template>
            <template v-if="currentEffective.content">
              <h4>全文</h4>
              <p class="content">{{ currentEffective.content }}</p>
            </template>
          </div>
        </details>
        <div>
          <van-button size="small" :disabled="saving" @click="editor = { ...currentEffective }">编辑</van-button>
          <van-button size="small" type="danger" plain :disabled="saving" @click="change(currentEffective, 'RETIRED')">下架</van-button>
        </div>
      </article>

      <h3 v-if="historyEntries.length" class="leaflet-history-title">历史版本</h3>
      <article v-for="row in historyEntries" :key="row.id" class="leaflet-history">
        <van-tag :type="row.status === 'PUBLISHED' ? 'success' : 'default'">{{ labels[row.status] }}</van-tag>
        <strong>{{ row.title }} · {{ row.versionLabel }}</strong>
        <p>审核人 {{ row.reviewerName || row.reviewedBy || '—' }}　发布时间 {{ (row.publishedAt || '').replace('T', ' ') || '—' }}</p>
        <details>
          <summary>查看内容</summary>
          <div class="leaflet-sections">
            <template v-for="section in sectionDefs" :key="section.key">
              <h4>{{ section.label }}</h4>
              <p class="content">{{ row[section.key] || '待补充' }}</p>
            </template>
            <template v-if="row.content">
              <h4>全文</h4>
              <p class="content">{{ row.content }}</p>
            </template>
          </div>
        </details>
        <div>
          <van-button size="small" :disabled="saving" @click="editor = { ...row }">编辑</van-button>
          <van-button v-if="row.status !== 'PUBLISHED'" size="small" type="primary" :disabled="saving" @click="change(row, 'PUBLISHED')">发布</van-button>
          <van-button v-else size="small" type="danger" plain :disabled="saving" @click="change(row, 'RETIRED')">下架</van-button>
          <van-button v-if="row.status !== 'DRAFT'" size="small" :disabled="saving" @click="change(row, 'DRAFT')">转草稿</van-button>
        </div>
      </article>
    </template>

    <van-popup v-model:show="showMedicinePicker" position="bottom" round>
      <div class="medicine-picker">
        <h3>选择药品</h3>
        <van-field v-model="medicineKeyword" placeholder="搜索名称 / 规格 / 厂家 / 条码 / 批准文号" clearable />
        <div class="medicine-picker-list">
          <button
            v-for="item in filteredMedicines"
            :key="item.id"
            type="button"
            class="medicine-picker-item"
            :class="{ 'is-selected': item.id === selected }"
            @click="selectMedicine(item)"
          >
            <span class="medicine-picker-name">{{ item.displayName || item.name }}</span>
            <span class="medicine-picker-meta">{{ medicineLabel(item) }}</span>
          </button>
          <div v-if="!filteredMedicines.length" class="medicine-picker-empty">没有匹配的药品</div>
        </div>
      </div>
    </van-popup>

    <van-popup :show="!!editor" round :close-on-click-overlay="false" :style="{ width: 'min(94vw, 680px)', maxHeight: '90vh' }">
      <van-form v-if="editor" @submit="save">
        <h3>{{ editor.id ? '编辑说明书' : '新增说明书' }} · {{ medicineLabel(medicine) }}</h3>
        <p v-if="editor.status === 'PUBLISHED'">保存后立即更新已发布内容并记录本次审核。</p>
        <van-field v-model.trim="editor.title" label="标题 / 来源" maxlength="200" :rules="required" />
        <van-field v-model.trim="editor.versionLabel" label="版本号" maxlength="64" :rules="required" />
        <van-field v-model="editor.content" type="textarea" rows="4" label="全文（选填）" placeholder="可粘贴完整说明书全文；或仅填写下方结构化条目" />
        <div class="leaflet-section-divider">结构化条目（选填，逐项填写）</div>
        <van-field
          v-for="section in sectionDefs"
          :key="section.key"
          v-model="editor[section.key]"
          type="textarea"
          rows="2"
          :label="section.label"
          :placeholder="`填写${section.label}（缺失可留空）`"
        />
        <div class="notice notice--plain" style="margin: 12px 0 0;">
          <van-icon name="info-o" />
          <span>正文全文或任一结构化条目至少填写一项即可保存。</span>
        </div>
        <div class="leaflet-editor-actions">
          <van-button native-type="button" :disabled="saving" @click="editor = null">取消</van-button>
          <van-button type="primary" native-type="submit" :loading="saving">{{ editor.id ? '保存修改' : '保存草稿' }}</van-button>
        </div>
      </van-form>
    </van-popup>
  </section>
</template>

<style scoped>
.medicine-picker-field { flex: 1; min-width: 200px; }
.medicine-picker { padding: 18px 16px 22px; }
.medicine-picker h3 { margin: 0 0 12px; font-size: 16px; }
.medicine-picker-list { max-height: 46vh; overflow-y: auto; margin-top: 8px; }
.medicine-picker-item {
  display: flex; flex-direction: column; gap: 2px; width: 100%; padding: 10px 12px;
  border: 1px solid #e6ebf2; border-radius: 10px; background: white; text-align: left; cursor: pointer;
}
.medicine-picker-item + .medicine-picker-item { margin-top: 8px; }
.medicine-picker-item.is-selected { border-color: var(--brand); background: var(--brand-soft); }
.medicine-picker-name { font-size: 14px; font-weight: 600; color: #22314b; }
.medicine-picker-meta { font-size: 12px; color: #7a8aa6; }
.medicine-picker-empty { padding: 24px 0; text-align: center; color: #9aa8c0; }

article, .van-form { padding: 18px; background: white; border-radius: 12px; overflow-wrap: anywhere; }
article { margin-top: 12px; }
.leaflet-current { border: 1px solid var(--brand); }
.leaflet-history-title { margin: 18px 4px 4px; font-size: 13px; font-weight: 600; color: #586781; }
strong { margin-left: 8px; }
p { color: #586781; font-size: 14px; }
.content { white-space: pre-wrap; }
summary { cursor: pointer; }
.leaflet-sections h4 { margin: 12px 0 4px; font-size: 13px; color: #22314b; }
.leaflet-sections p { margin: 0; }
.leaflet-section-divider { padding: 14px 16px 4px; font-size: 13px; font-weight: 600; color: #586781; }
.leaflet-editor-actions { display: flex; gap: 10px; justify-content: flex-end; padding: 16px; }
.van-button { margin: 10px 8px 0 0; }
.leaflet-history .van-button, .leaflet-current .van-button { margin-top: 12px; }
</style>
