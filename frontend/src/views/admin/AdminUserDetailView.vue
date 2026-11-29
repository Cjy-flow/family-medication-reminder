<script setup>
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { banAdminUser, unbanAdminUser, closeAdminUser, dismissResetRequest, listUsers, resetUserPassword, setTestUserPassword } from '../../api/admin'
import { useAuthStore } from '../../stores/auth'
import { ACCOUNT_STATUS_LABELS, formatDateTime } from '../../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const user = ref(null)
/** 客户端只保留普通用户、家属与管理员；历史遗留角色统一按普通用户展示。 */
const roleLabel = (account) => (account?.roles || []).includes('ADMIN') ? '管理员' : '普通用户'
const loading = ref(true)
const failed = ref(false)
const resettingId = ref('')
const result = ref(null)
const showResult = ref(false)
const closing = ref(false)
const showStatusAction=ref(false),statusReason=ref(''),statusBusy=ref(false)
const applyStatus=async()=>{if(!user.value || statusBusy.value || !statusReason.value.trim())return;const target=user.value,ban=target.status==='ACTIVE';try{await showConfirmDialog({title:ban?'确认封禁账号':'确认解封账号',message:`账号：${target.username}。${ban?'封禁将立即使所有设备的登录失效，保留原有计划与记录。':'解封后用户可以重新登录，旧会话不会恢复。'}\n原因：${statusReason.value.trim()}`})}catch{return}statusBusy.value=true;try{await (ban?banAdminUser:unbanAdminUser)(target.id,{confirmedUsername:target.username,reason:statusReason.value.trim()});showStatusAction.value=false;statusReason.value='';showSuccessToast(ban?'账号已封禁':'账号已解封，请重新登录');await load()}catch{}finally{statusBusy.value=false}}
const openStatus=()=>{statusReason.value='';showStatusAction.value=true}
const showTestPassword = ref(false)
const testPassword = ref('')
const testPasswordAgain = ref('')
const savingTestPassword = ref(false)
const validTestPassword = (value) => value.length >= 8 && new TextEncoder().encode(value).length <= 72

/** 永久注销登录；共享的业务来源与审核留痕继续保留。 */
const confirmClose = async () => {
  if (!user.value || closing.value) return
  const target = user.value
  try {
    await showConfirmDialog({
      title: '确认永久注销账号',
      message: `将永久注销「${target.username}（${target.displayName}）」，所有设备的登录立即失效，无法解封或恢复。\n无共享引用时删除个人数据；涉及他人计划、资料来源或公共审核的历史记录会保留。`,
      confirmButtonText: '确认永久注销', confirmButtonColor: '#ef4444'
    })
  } catch (error) { return }
  closing.value = true
  try {
    await closeAdminUser(target.id, target.username)
    showSuccessToast('账号已注销')
    // 账号已经不存在了，留在详情页只会显示"未找到该账号"，直接回列表
    router.replace('/admin/users')
  } catch (error) {
    // 请求层提示。
  } finally { closing.value = false }
}

const openTestPassword = () => {
  testPassword.value = ''
  testPasswordAgain.value = ''
  showTestPassword.value = true
}
const saveTestPassword = async () => {
  if (savingTestPassword.value || !user.value) return
  savingTestPassword.value = true
  try {
    await setTestUserPassword(user.value.id, testPassword.value)
    testPassword.value = ''
    testPasswordAgain.value = ''
    showTestPassword.value = false
    showSuccessToast('测试密码已更新，原有登录已失效')
    await load()
  } catch (error) {
    // 请求层提示。
  } finally { savingTestPassword.value = false }
}

// 沿用已有管理员用户接口，刷新详情地址时也能重新取得资料。
const load = async () => {
  const id = String(route.params.id)
  loading.value = true
  failed.value = false
  user.value = null
  try {
    const items = (await listUsers()) || []
    if (id === String(route.params.id)) user.value = items.find((item) => String(item.id) === id) || null
  } catch (error) {
    if (id === String(route.params.id)) failed.value = true
  } finally {
    if (id === String(route.params.id)) loading.value = false
  }
}
watch(() => route.params.id, load, { immediate: true })

const confirmReset = async (user) => {
  try {
    await showConfirmDialog({
      title: '重置密码',
      message: `将把「${user.displayName}（${user.username}）」的密码重置为初始密码 11112222。\n原密码立即失效，该用户下次登录会被要求先修改密码。`,
      confirmButtonText: '确认重置'
    })
  } catch (error) {
    return
  }

  resettingId.value = user.id
  try {
    result.value = await resetUserPassword(user.id)
    showResult.value = true
    // 列表里"待改密"标记变了，重新拉一次，避免页面上还是旧状态
    load()
  } catch (error) {
    // 失败原因（含"不能重置自己"）已由请求层统一提示
  } finally {
    resettingId.value = ''
  }
}

/**
 * 忽略申请：申请是匿名提交的，管理员无法先核实身份。
 * 遇到明显的无效申请（账号输错、重复提交），比"直接重置掉别人密码"更合适的动作是忽略。
 */
const confirmDismiss = async (user) => {
  try {
    await showConfirmDialog({
      title: '忽略申请',
      message: `确认忽略「${user.displayName}（${user.username}）」的重置申请？账号密码不会被改动。`,
      confirmButtonText: '忽略'
    })
  } catch (error) {
    return
  }
  try {
    await dismissResetRequest(user.id)
    showSuccessToast('已忽略这条申请')
    load()
  } catch (error) {
    // 失败原因已由请求层提示
  }
}

const copyPassword = async () => {
  if (!result.value) return
  try {
    await navigator.clipboard.writeText(result.value.initialPassword)
    showToast('已复制初始密码')
  } catch (error) {
    // 剪贴板权限被拒（非 https 或用户拒绝）时，让用户自己选中复制
    showToast('复制失败，请手动选中这串字符')
  }
}

const closeResult = () => {
  showResult.value = false
  showSuccessToast('已重置，请告知用户初始密码 11112222')
}
</script>

<template>
  <div class="admin-user-detail">
    <div class="admin-toolbar">
      <router-link to="/admin/users" class="admin-back-link"><van-icon name="arrow-left" /> 返回用户列表</router-link>
    </div>
    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="6" style="padding: 20px;" />
      <div v-else-if="failed" class="admin-empty">
        <div class="admin-empty-title">用户信息加载失败</div>
        <van-button class="mt-12" size="small" plain round @click="load">重新加载</van-button>
      </div>
      <dl v-else-if="user" class="admin-user-fields">
        <div><dt>用户名</dt><dd class="strong">{{ user.username }}</dd></div>
        <div><dt>用户编号</dt><dd>{{ user.id }}</dd></div>
        <div><dt>昵称</dt><dd>{{ user.displayName || '-' }}</dd></div>
        <div><dt>角色</dt><dd>{{ roleLabel(user) }}</dd></div>
        <div><dt>账号类型</dt><dd>{{ user.testAccount ? '测试用户' : '普通账号' }}</dd></div>
        <div><dt>账号状态</dt><dd><StatusTag :status="user.status" :labels="ACCOUNT_STATUS_LABELS" /></dd></div>
        <div><dt>注册时间</dt><dd>{{ formatDateTime(user.createdAt) }}</dd></div>
        <div><dt>密码状态</dt><dd>{{ user.mustChangePassword ? '下次登录需修改密码' : '无需强制改密' }}</dd></div>
        <div><dt>重置申请</dt><dd>{{ user.pendingResetRequest ? '待管理员处理' : '无待处理申请' }}</dd></div>
      </dl>
      <div v-else class="admin-empty">
        <div class="admin-empty-title">未找到该账号</div>
        <p class="admin-empty-desc">请返回列表重新选择用户</p>
      </div>
    </div>
    <template v-if="user && !loading && !failed">
      <div class="notice notice--plain mt-16 mb-12">
        <van-icon name="info-o" />
        <span>重置后初始密码为 <strong>11112222</strong>，原密码失效，用户下次登录须先改密。管理员不能重置自己的密码。</span>
      </div>
      <div class="admin-user-actions">
        <van-button round type="primary" :loading="resettingId === user.id" :disabled="user.id === auth.user?.id || user.status !== 'ACTIVE'" @click="confirmReset(user)">重置密码</van-button>
        <van-button v-if="user.testAccount" round plain type="primary" :disabled="user.status !== 'ACTIVE'" @click="openTestPassword">设置测试密码</van-button>
        <van-button v-if="user.pendingResetRequest" round plain @click="confirmDismiss(user)">忽略重置申请</van-button>
        <van-button v-if="['ACTIVE','SUSPENDED'].includes(user.status) && !user.roles?.includes('ADMIN')" round plain type="warning" :disabled="closing" @click="openStatus">{{user.status==='SUSPENDED' ? '解封账号' : '封禁账号'}}</van-button>
        <van-button v-if="user.status!=='CLOSED' && !user.roles?.includes('ADMIN')" round plain type="danger" :loading="closing" :disabled="user.id === auth.user?.id" @click="confirmClose">
          注销账号
        </van-button>
      </div>
    </template>
    <van-popup v-model:show="showStatusAction" position="bottom" round closeable :close-on-click-overlay="!statusBusy"><div class="content stack" style="padding-top:24px;padding-bottom:24px"><h3>{{user?.status==='SUSPENDED' ? '解封账号' : '封禁账号'}}</h3><p class="muted small">账号：{{user?.username}}</p><van-field v-model="statusReason" label="操作原因" placeholder="请填写封禁或解封原因" type="textarea" maxlength="300" show-word-limit :disabled="statusBusy"/><van-button block round type="primary" :loading="statusBusy" :disabled="!statusReason.trim()" @click="applyStatus">继续确认</van-button></div></van-popup>
    <van-popup v-model:show="showTestPassword" position="bottom" round closeable :close-on-click-overlay="!savingTestPassword">
      <div style="padding: 24px 16px;">
        <h3 style="margin-top: 0;">设置测试密码</h3>
        <p class="muted small">为 {{ user?.username }} 设置新密码，保存后该账号原有登录失效。</p>
        <van-form @submit="saveTestPassword">
          <van-field v-model="testPassword" type="password" label="新密码" placeholder="至少8位，不超过72字节" autocomplete="new-password" :rules="[{ validator: validTestPassword, message: '密码至少8位且不超过72字节' }]" />
          <van-field v-model="testPasswordAgain" type="password" label="确认密码" autocomplete="new-password" :rules="[{ validator: value => value === testPassword && Boolean(value), message: '两次密码不一致' }]" />
          <van-button class="mt-16" block round type="primary" native-type="submit" :loading="savingTestPassword" :disabled="savingTestPassword">保存测试密码</van-button>
        </van-form>
      </div>
    </van-popup>
    <van-popup v-model:show="showResult" position="bottom" round>
      <div style="padding: 20px 16px 24px;">
        <div class="card-title"><span>已重置为初始密码</span></div>
        <p class="muted small" style="margin: 0 0 12px; line-height: 1.7;">
          请告知
          <strong>{{ result?.displayName }}（{{ result?.username }}）</strong>
          用下面的初始密码登录，并提醒他登录后先设置自己的密码。
        </p>

        <div class="temp-password">{{ result?.initialPassword }}</div>

        <p class="muted small" style="margin: 10px 0 0; line-height: 1.7;">
          初始密码是固定的，随时可以在本页重看。用户改密后它对这个账号就失效了；
          审计日志只记录"做过这次重置"，不记录密码本身。
        </p>

        <div class="row mt-16">
          <van-button block round plain @click="closeResult">知道了</van-button>
          <van-button block round type="primary" @click="copyPassword">复制密码</van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>
