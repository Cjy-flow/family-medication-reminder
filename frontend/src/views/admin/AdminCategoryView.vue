<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { showConfirmDialog, showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { listAdminCategories, saveAdminCategory } from '../../api/admin'
import { adminCategoryStatusLabels } from '../../mock/dataset'

const items = ref([])
const loading = ref(true)
const submitting = ref(false)
const formVisible = ref(false)
const form = reactive({ id: '', name: '', activeVersion: 1, status: 'ACTIVE' })

const canSave = computed(() => Boolean(form.name.trim()) && Number(form.activeVersion) > 0)

const load = async () => {
  loading.value = true
  try {
    items.value = (await listAdminCategories()) || []
  } catch (error) {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)

const openCreate = () => {
  Object.assign(form, { id: '', name: '', activeVersion: 1, status: 'ACTIVE' })
  formVisible.value = true
}

const openEdit = (item) => {
  Object.assign(form, {
    id: item.id,
    name: item.name,
    activeVersion: Number(item.activeVersion) || 1,
    status: item.status || 'ACTIVE'
  })
  formVisible.value = true
}

const save = async () => {
  if (!canSave.value || submitting.value) return
  submitting.value = true
  try {
    const payload = {
      name: form.name.trim(),
      activeVersion: Number(form.activeVersion),
      status: form.status
    }
    if (form.id) payload.id = form.id
    await saveAdminCategory(payload)
    showSuccessToast(form.id ? '分类已更新' : '分类已创建')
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
      message: `${label}分类「${item.name}」只影响分类本身的可用状态，不会改动已维护的药品资料。`
    })
  } catch (error) {
    return
  }
  try {
    await saveAdminCategory({ id: item.id, name: item.name, activeVersion: item.activeVersion, status: next })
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
      <span class="muted small">共 {{ items.length }} 个药品分类，activeVersion 用于标识当前启用的资料版本</span>
      <div class="admin-toolbar-spacer"></div>
      <router-link to="/admin/interactions" class="small text-brand">相互作用维护 →</router-link>
      <van-button size="small" round type="primary" icon="plus" @click="openCreate">新增分类</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>分类版本只记录资料版本信息，不代表监管目录变更；前端不会据此自行标记特殊药品。</span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <div v-else-if="items.length" class="admin-table-wrap">
        <table class="admin-table">
          <thead>
            <tr>
              <th>分类名称</th>
              <th class="col-nowrap">启用版本</th>
              <th class="col-nowrap">状态</th>
              <th class="col-nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id">
              <td data-label="分类名称">
                <div class="cell-strong">{{ item.name }}</div>
                <div class="cell-sub">{{ item.id }}</div>
              </td>
              <td data-label="启用版本" class="col-nowrap">v{{ item.activeVersion }}</td>
              <td data-label="状态" class="col-nowrap"><StatusTag :status="item.status" :labels="adminCategoryStatusLabels" /></td>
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
        <div class="admin-empty-title">暂无药品分类</div>
        <p class="admin-empty-desc">可新增一个分类并填写启用版本</p>
      </div>
    </div>

    <van-popup v-model:show="formVisible" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>{{ form.id ? '编辑分类' : '新增分类' }}</span></div>
        <van-field
          v-model="form.name"
          label="分类名称"
          placeholder="请输入分类名称（必填）"
          maxlength="100"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入分类名称' }]"
        />
        <van-field name="activeVersion" label="启用版本">
          <template #input>
            <van-stepper v-model="form.activeVersion" :min="1" :max="999" integer />
          </template>
        </van-field>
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
