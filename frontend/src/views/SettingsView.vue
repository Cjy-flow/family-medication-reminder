<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import AppNav from '../components/AppNav.vue'
import { useReminderTicker } from '../composables/useReminderTicker'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { useReminderStore } from '../stores/reminder'
import { APP_VERSION } from '../utils/appInfo'
import { elderMode } from '../utils/elderMode'
import { aiFloatingPreferences, resetAiFloatingPosition } from '../utils/aiFloatingPreferences'
import { formatDuration } from '../utils/format'
import {
  MISSED_MINUTES_MAX,
  MISSED_MINUTES_MIN,
  missedWindowMinutes,
  notificationPermission,
  notificationPermissionText,
  reminderPrefs,
  requestNotificationPermission
} from '../utils/preferences'
import { getRecentAccounts } from '../utils/recentAccounts'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()
const ticker = useReminderTicker()

/* -------------------------------- 功能与权限 -------------------------------- */

/*
 * 入口内容与跳转全部保持原样，只是按"这段是干什么的"拆成了两组：
 * 「用药」是每天都会点的四件事，「家庭与权限」是跟别人、跟身份有关的事。
 * 原来八条挤在一个「功能与权限」里，找东西要逐行扫。
 *
 * 角色判断仍留在前端这一层：管理员能看到管理后台，普通用户看不到。
 * 但它只是"要不要给你看这个入口"，真正的边界在后端（/api/v1/admin/** 需要 ADMIN）。
 */
const medicineMenus = [
  { key: 'profiles', title: '用药档案', label: '本人档案与可访问档案', icon: 'notes-o', to: '/profiles' },
  { key: 'calendar', title: '服药日历', label: '按天查看服药周期与依从情况', icon: 'calendar-o', to: '/calendar' },
  { key: 'records', title: '服药记录', label: '不可覆盖的服药事实记录', icon: 'records', to: '/records' },
  { key: 'prescriptions', title: '家庭计划码', label: '接收家人或照护者代录的用药计划', icon: 'orders-o', to: '/plans/invitation' },
  { key: 'channels', title: '多渠道提醒', label: '设备日历、语音、系统消息与短信', icon: 'bell', to: '/reminder-channels' }
]

/* 家庭照护是普通用户的核心能力；管理员额外看到管理后台。 */
const familyMenus = computed(() => {
  const list = [
    { key: 'family', title: '家庭与照护', label: '邀请家属并设置查看、提醒与服药确认权限', icon: 'friends-o', to: '/family' }
  ]
  if (auth.isAdmin) list.push({ key: 'admin', title: '管理后台', label: '安全告警、用户与审计记录', icon: 'setting-o', to: '/admin' })
  return list
})

/* --------------------------------- 提醒设置 --------------------------------- */

const permission = ref(notificationPermission())
const permissionHint = computed(() => notificationPermissionText[permission.value] || '')

/**
 * 浏览器只允许在用户手势里申请通知授权，所以必须由开关点击触发，
 * 不能在页面加载时自动弹——那样既会被忽略，也属于滥用。
 */
const toggleBrowserNotify = async (value) => {
  if (!value) {
    reminderPrefs.browser = false
    return
  }
  const result = await requestNotificationPermission()
  permission.value = result
  if (result === 'granted') {
    reminderPrefs.browser = true
    showSuccessToast('已开启浏览器通知')
    return
  }
  // 授权失败不影响页内提醒：这是刻意保留的兜底通道
  showToast({
    message: result === 'unsupported' ? '当前浏览器不支持系统通知，页内提醒照常可用' : '未获得通知授权，页内提醒照常可用',
    position: 'bottom'
  })
}

const showMissedPicker = ref(false)
const showMissedCustom = ref(false)
const missedCustom = ref('90')

const missedOptions = [
  { name: '30 分钟', value: 30 },
  { name: '1 小时', value: 60 },
  { name: '2 小时', value: 120 },
  { name: '4 小时', value: 240 },
  { name: '自定义时长…', custom: true }
]

const missedQuick = [45, 90, 180, 480, 720]

/** 判定时长的边界夹取集中在 missedWindowMinutes()，这里只负责展示 */
const missedText = computed(() => formatDuration(missedWindowMinutes()))

const onMissedSelect = (option) => {
  if (option.custom) {
    showMissedPicker.value = false
    // 回填当前值，便于在已有设置上微调，而不是每次都从头输
    missedCustom.value = String(missedWindowMinutes())
    showMissedCustom.value = true
    return
  }
  reminderPrefs.autoMissedMinutes = option.value
  showMissedPicker.value = false
}

const confirmMissedCustom = () => {
  const minutes = Math.round(Number(missedCustom.value))
  if (!Number.isFinite(minutes) || minutes < MISSED_MINUTES_MIN) {
    showToast(`判定时长至少 ${MISSED_MINUTES_MIN} 分钟`)
    return
  }
  if (minutes > MISSED_MINUTES_MAX) {
    showToast(`判定时长最多 ${formatDuration(MISSED_MINUTES_MAX)}`)
    return
  }
  reminderPrefs.autoMissedMinutes = minutes
  showMissedCustom.value = false
  showSuccessToast(`漏服判定时长已设为 ${formatDuration(minutes)}`)
}

const noChannel = computed(() => !reminderPrefs.inPage && !reminderPrefs.browser)

/* --------------------------------- 账号操作 --------------------------------- */

const switchTargets = ref([])
const showSwitchSheet = ref(false)

/**
 * 清掉这一轮登录留下的全部本地状态。
 * 退出登录与切换用户共用同一段收尾，避免两条路径各写一份、日后漏清某个 store。
 */
const leaveSession = async () => {
  await auth.signOut()
  profileStore.items = []
  profileStore.loaded = false
  reminderStore.reset()
}

const goLogin = async (username) => {
  await leaveSession()
  router.replace(username ? { path: '/login', query: { username } } : '/login')
}

/**
 * 切换用户。
 *
 * 本项目不存密码（见 utils/recentAccounts.js），所以做不到微信那种"两个账号同时在线、
 * 一键切过去"。能做的是把记得的账号名带过去：选中后直接退出并回登录页，
 * 用户名已经填好，只需再输密码。这比"退出登录"多的正是这一步——
 * 否则两个按钮做的事完全一样，留着只会让人以为其中一个坏了。
 */
const openSwitchSheet = () => {
  const current = (auth.user?.username || '').trim().toLowerCase()
  const others = getRecentAccounts().filter((name) => name.trim().toLowerCase() !== current)
  if (!others.length) {
    // 没有别的账号可切：直接回登录页，别再弹一个只有"取消"的空面板
    goLogin('')
    return
  }
  switchTargets.value = [
    ...others.map((name) => ({ key: name, name, subname: '切换到该账号' })),
    { key: 'other', name: '使用其他账号登录', subname: '手动输入用户名' }
  ]
  showSwitchSheet.value = true
}

const onSwitchSelect = (action) => {
  showSwitchSheet.value = false
  goLogin(action.key === 'other' ? '' : action.key)
}

const logout = async () => {
  try {
    await showConfirmDialog({ title: '退出登录', message: '退出后需要重新登录才能查看用药信息。' })
  } catch (error) {
    // 用户点了取消：不退出。这里必须接住，否则会留下一个 unhandled rejection
    return
  }
  await goLogin('')
}
</script>

<template>
  <div class="page page--plain">
    <AppNav title="设置" />
    <div class="content">
      <!-- 账号：个人资料的入口。「我的」页点头像打开的也是这一页 -->
      <div class="settings-group-title">账号</div>
      <div class="settings-group">
        <van-cell
          title="个人资料"
          label="头像、昵称、用户名、性别与密码"
          icon="user-o"
          is-link
          @click="router.push('/account')"
        />
        <van-cell title="注销账号" label="永久删除账号及个人数据" icon="warning-o" is-link to="/account/close" />
      </div>

      <div class="settings-group-title">AI助手</div>
      <div class="settings-group">
        <van-cell title="AI悬浮球" label="在应用页面显示快捷入口，可拖动调整位置">
          <template #right-icon><van-switch v-model="aiFloatingPreferences.enabled" aria-label="显示AI悬浮球" /></template>
        </van-cell>
        <van-cell title="悬浮球语音播报" label="朗读快捷问答的新回答，关闭即为静音">
          <template #right-icon><van-switch :model-value="!aiFloatingPreferences.muted" aria-label="悬浮球语音播报" @update:model-value="aiFloatingPreferences.muted=!$event" /></template>
        </van-cell>
        <van-cell title="重置悬浮球位置" label="恢复到页面右侧" is-link @click="resetAiFloatingPosition(); showToast('悬浮球位置已重置')" />
        <van-cell title="智能问答" label="查询已授权资料与来源" icon="chat-o" is-link to="/ai" />
        <van-cell title="计划录入助手" label="语音、拍照、扫描与文本录入" icon="edit" is-link to="/plan-assistant" />
      </div>

      <!-- 用药：每天都会点的四件事 -->
      <div class="settings-group-title">用药</div>
      <div class="settings-group">
        <van-cell
          v-for="menu in medicineMenus"
          :key="menu.key"
          :title="menu.title"
          :label="menu.label"
          :icon="menu.icon"
          is-link
          @click="router.push(menu.to)"
        />
      </div>

      <!-- 提醒：开关与判定时长 -->
      <div class="settings-group-title">提醒</div>
      <div class="settings-group">
        <van-cell title="页内提醒条" label="到期时在页面底部弹出，不需要任何授权">
          <template #right-icon>
            <van-switch v-model="reminderPrefs.inPage" />
          </template>
        </van-cell>
        <van-cell title="浏览器系统通知" :label="`${permissionHint}；关闭页面后收不到`">
          <template #right-icon>
            <van-switch :model-value="reminderPrefs.browser" @update:model-value="toggleBrowserNotify" />
          </template>
        </van-cell>
        <van-cell title="提示音" label="到期时播放一声短提示音">
          <template #right-icon>
            <van-switch v-model="reminderPrefs.sound" />
          </template>
        </van-cell>
        <van-cell title="超时自动记录漏服" :label="`超过 ${missedText} 未确认时自动写入服药记录，该记录不可覆盖`">
          <template #right-icon>
            <van-switch v-model="reminderPrefs.autoMissed" />
          </template>
        </van-cell>
        <!--
          判定时长在「自动记录漏服」关闭时也保留：
          它不只是"要不要自动写记录"，更是"这一剂药最晚算作按时"的定义，
          「延后」的上限就按它计算——藏起来会让人不知道为什么延后选项变少了。
        -->
        <van-cell
          title="漏服判定时长"
          label="同时决定「延后」最晚能推到什么时候"
          :value="missedText"
          is-link
          @click="showMissedPicker = true"
        />
      </div>

      <!-- 开关背后的限制说明放在白块外的灰底上：它不是设置项，是解释 -->
      <div class="stack mt-12">
        <div v-if="noChannel" class="notice notice--warn">
          <van-icon name="warning-o" />
          <span>页内提醒与浏览器通知都已关闭，到期时不会有任何提示。</span>
        </div>
        <div class="notice notice--plain">
          <van-icon name="info-o" />
          <span>
            提醒依赖页面处于打开状态：本版本没有服务端调度与推送通道，关闭页面期间不会送达。
            超时自动记漏服会把事实写入不可覆盖的服药记录，默认关闭。
          </span>
        </div>
        <van-button block round plain type="primary" icon="bell" @click="ticker.preview()">
          试一次提醒效果
        </van-button>
      </div>

      <!-- 显示与无障碍：只影响"看得清、点得中"，不影响任何业务行为 -->
      <div class="settings-group-title">显示与无障碍</div>
      <div class="settings-group">
        <van-cell title="长者模式" label="放大全站文字与按钮，适合长辈使用；仅本机生效">
          <template #right-icon>
            <van-switch v-model="elderMode" />
          </template>
        </van-cell>
      </div>

      <!-- 家庭与权限：家属照护授权对所有普通用户开放；管理员额外看到管理后台 -->
      <template v-if="familyMenus.length">
        <div class="settings-group-title">家庭与权限</div>
        <div class="settings-group">
          <van-cell
            v-for="menu in familyMenus"
            :key="menu.key"
            :title="menu.title"
            :label="menu.label"
            :icon="menu.icon"
            is-link
            @click="router.push(menu.to)"
          />
        </div>
      </template>

      <!-- 帮助与关于 -->
      <div class="settings-group-title">帮助与关于</div>
      <div class="settings-group">
        <van-cell title="安全边界" label="系统能做什么、不做什么" icon="shield-o" is-link @click="router.push('/safety')" />
        <!-- 行尾版本号与关于页同源（utils/appInfo.js），避免两处各写一份后对不上 -->
        <van-cell title="关于" icon="info-o" :value="`v${APP_VERSION}`" is-link @click="router.push('/about')" />
      </div>

      <div class="stack mt-12">
        <div class="notice notice--warn">
          <van-icon name="warning-o" />
          <span>本系统为校内教学原型，全部数据均为虚构数据；不提供诊断、处方、剂量调整或购药服务。</span>
        </div>
      </div>

      <!--
        切换用户 / 退出登录：对齐微信设置页最后那两个独立操作块。
        不做成带箭头的列表项——它们不进入任何页面，点下去就结束当前的登录状态，
        样式上必须和上面的导航项分开，否则会被当成"又一个入口"。
      -->
      <div class="settings-actions">
        <button type="button" class="setting-action" @click="openSwitchSheet">切换用户</button>
        <button type="button" class="setting-action setting-action--danger" @click="logout">退出登录</button>
      </div>
    </div>

    <van-action-sheet
      v-model:show="showSwitchSheet"
      :actions="switchTargets"
      cancel-text="取消"
      close-on-click-action
      title="切换用户"
      @select="onSwitchSelect"
    />

    <van-action-sheet
      v-model:show="showMissedPicker"
      :actions="missedOptions"
      cancel-text="取消"
      close-on-click-action
      title="超时多久算漏服"
      @select="onMissedSelect"
    />

    <van-popup v-model:show="showMissedCustom" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>自定义漏服判定时长</span></div>
        <van-field v-model="missedCustom" type="digit" label="判定" placeholder="例如 90" maxlength="4">
          <template #button><span class="muted small">分钟</span></template>
        </van-field>
        <div class="row-wrap" style="margin-top: 10px;">
          <span
            v-for="minutes in missedQuick"
            :key="minutes"
            class="chip chip--plain"
            @click="missedCustom = String(minutes)"
          >
            {{ formatDuration(minutes) }}
          </span>
        </div>
        <p class="muted small" style="margin: 10px 0 0; line-height: 1.7;">
          可填 {{ MISSED_MINUTES_MIN }} ~ {{ MISSED_MINUTES_MAX }} 分钟。
          这个时长同时是「延后」可以推到的最晚时点——延后不能把一剂药推出判定窗口，
          否则漏服判定就形同虚设、依从率也会把很晚的服药算成按时。
          想要更长的延后，把它调大即可。
        </p>
        <div class="row mt-16">
          <van-button block round plain @click="showMissedCustom = false">取消</van-button>
          <van-button block round type="primary" @click="confirmMissedCustom">确定</van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>
