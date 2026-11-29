<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { listUsers, purgeClosedUsers } from '../../api/admin'
import { ACCOUNT_STATUS_LABELS } from '../../utils/format'

const router = useRouter()
const items = ref([])
const loading = ref(true)
const failed = ref(false)
const keyword = ref('')
const purging = ref(false)
const pendingCount = computed(() => items.value.filter((item) => item.pendingResetRequest).length)
const closedCount = computed(() => items.value.filter((item) => item.status === 'CLOSED').length)
/** 客户端只保留普通用户、家属与管理员；历史遗留角色统一按普通用户展示。 */
const roleLabelOf = (item) => (item.roles || []).includes('ADMIN') ? '管理员' : '普通用户'
const filtered = computed(() => {
  const text = keyword.value.trim().toLowerCase()
  if (!text) return items.value
  return items.value.filter((item) => [item.username, item.displayName, roleLabelOf(item)].some((value) => String(value || '').toLowerCase().includes(text)))
})
const detailRoute = (item) => ({ name: 'admin-user-detail', params: { id: item.id } })
const load = async () => {
  loading.value = true
  failed.value = false
  try {
    items.value = (await listUsers()) || []
  } catch (error) {
    items.value = []
    failed.value = true
  } finally {
    loading.value = false
  }
}
onMounted(load)

/**
 * 旧逻辑注销只把账号标成"已停用"，用户名会一直被占用。
 * 这里一次性把这些残留账号物理删除；正常注销（详情页）本身已经直接删库。
 */
const confirmPurge = async () => {
  if (purging.value || !closedCount.value) return
  try {
    await showConfirmDialog({
      title: '清理已注销账号',
      message: `将永久删除 ${closedCount.value} 个旧版注销残留的账号及其个人数据，无法恢复。\n删除后这些用户名可重新注册。经手过公共数据的账号会被跳过。`,
      confirmButtonText: '永久删除', confirmButtonColor: '#ef4444'
    })
  } catch (error) { return }
  purging.value = true
  try {
    const result = await purgeClosedUsers()
    const deleted = result?.deleted || 0
    const skipped = result?.skipped || []
    if (skipped.length) showToast(`已删除 ${deleted} 个，${skipped.length} 个因经手公共数据被跳过`)
    else showSuccessToast(`已删除 ${deleted} 个账号`)
    await load()
  } catch (error) {
    // 请求层提示。
  } finally { purging.value = false }
}
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <span class="muted small">共 {{ filtered.length }} 个账号<template v-if="pendingCount"> · {{ pendingCount }} 条待处理申请</template></span>
      <div class="admin-toolbar-spacer"></div>
      <van-button v-if="closedCount" size="small" round plain type="danger" :loading="purging" @click="confirmPurge">
        清理已注销账号（{{ closedCount }}）
      </van-button>
      <van-button size="small" round type="primary" icon="plus" @click="router.push('/admin/users/new-test')">新增测试用户</van-button>
      <van-field v-model="keyword" placeholder="搜索用户名 / 昵称 / 角色" clearable style="width: 260px;" />
    </div>
    <p class="muted small mb-12">点击用户查看详细资料及账号操作</p>
    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="4" style="padding: 16px;" />
      <div v-else-if="failed" class="admin-empty">
        <div class="admin-empty-title">用户列表加载失败</div>
        <van-button class="mt-12" size="small" plain round @click="load">重新加载</van-button>
      </div>
      <div v-else-if="filtered.length" class="admin-table-wrap">
        <table class="admin-table admin-user-summary">
          <thead><tr><th scope="col">用户名</th><th scope="col">状态</th><th scope="col">详情</th></tr></thead>
          <tbody>
            <tr v-for="item in filtered" :key="item.id" @click="router.push(detailRoute(item))">
              <td><router-link :to="detailRoute(item)" class="cell-strong" @click.stop>{{ item.username }}</router-link><div v-if="item.testAccount" class="cell-sub">测试用户</div></td>
              <td>
                <StatusTag :status="item.status" :labels="ACCOUNT_STATUS_LABELS" />
                <div v-if="item.pendingResetRequest" class="cell-sub cell-sub--alert">申请重置</div>
              </td>
              <td><router-link :to="detailRoute(item)" :aria-label="`查看${item.username}的详细信息`" class="admin-user-open" @click.stop><van-icon name="arrow" /></router-link></td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="admin-empty">
        <div class="admin-empty-title">没有匹配的账号</div>
        <p class="admin-empty-desc">换个关键词试试，或确认该用户是否已经注册</p>
      </div>
    </div>
  </div>
</template>
