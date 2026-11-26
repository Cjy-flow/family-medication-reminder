<script setup>
import VoiceInputIcon from '../../components/VoiceInputIcon.vue'
import SendArrowIcon from '../../components/SendArrowIcon.vue'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showImagePreview, showSuccessToast, showToast } from 'vant'
import AppTabbar from '../../components/AppTabbar.vue'
import ProfileSwitcher from '../../components/ProfileSwitcher.vue'
import AiModuleNav from '../../components/AiModuleNav.vue'
import MedicationScanner from '../../components/MedicationScanner.vue'
import http from '../../api/http'
import {
  askAi,
  deleteAiConversations,
  getAiConversation,
  listAiConversations,
  pinAiConversation,
  renameAiConversation,
  uploadAiImage
} from '../../api/ai'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { formatDateTime } from '../../utils/format'
import { clearAiConversationId, getAiConversationId, setAiConversationId } from '../../utils/session'

const router = useRouter(), route = useRoute()
const auth = useAuthStore()
const profileStore = useProfileStore()

const messages = ref([])
const question = ref('')
const sending = ref(false)
const conversationId = ref('')
const conversations = ref([])
const switcher = ref(null)
const listRef = ref(null)
const composerRef=ref(null), composerHeight=ref(104)
let composerObserver=null
onMounted(()=>{if(window.ResizeObserver && composerRef.value){composerObserver=new ResizeObserver(entries=>{composerHeight.value=Math.ceil(entries[0].target.getBoundingClientRect().height)});composerObserver.observe(composerRef.value)}})
let chatVersion = 0

const examples = [
  { icon: 'clock-o', text: '今天我需要吃哪些药？', detail: '查看今天的用药安排' },
  { icon: 'description-o', text: '这条提醒来自哪里？', detail: '查找计划与原始资料' },
  { icon: 'records-o', text: '最近的服药记录有哪些？', detail: '回顾已记录的服药情况' },
  { icon: 'description-o', text: '过往有哪些用药计划？', detail: '查询历史计划和资料来源' }
]
const onQuestionEnter = event => {
  if (event.isComposing || event.shiftKey) return
  event.preventDefault()
  send()
}

/**
 * 滚到最新一条消息。
 *
 * 必须滚 window，不能只给 .chat-body 赋 scrollTop：
 * .chat-body 没有 height/overflow，高度由内容撑开，scrollHeight 恒等于 clientHeight，
 * 给它赋 scrollTop 不会报错、也不会有任何效果——表现就是"提问后回答被挤到下面看不见"。
 * 这个页面真正在滚的是整页文档。
 *
 * 容器那一份也保留：宽屏/窄屏下到底谁在滚会变（同 scrolledBy 的注释），
 * 只有它自己有滚动条时才动它，免得将来布局改回容器内滚动又静默失效。
 */
const scrollToBottom = async () => {
  await nextTick()
  const el = listRef.value
  if (el && el.scrollHeight > el.clientHeight) el.scrollTop = el.scrollHeight
  // 文档高取两者较大值：不同浏览器把整页高度挂在不同元素上
  const bottom = Math.max(document.body.scrollHeight, document.documentElement.scrollHeight)
  window.scrollTo({ top: bottom, behavior: 'smooth' })
}

const load = async () => {
  try {
    await profileStore.ensure()
    if (/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(String(route.query.historyPlan || ''))) {
      question.value=`请溯源查询这份过往用药计划（计划编号：${route.query.historyPlan}）：请说明药品、计划时间、来源、提供人、已登记的服药情况及操作留痕。`
      clearAiConversationId(auth.user?.id); conversationId.value=''; messages.value=[]
      conversations.value=(await listAiConversations()) || []
      return
    }
    conversations.value = (await listAiConversations()) || []
    // 从别的页面返回时，本组件是全新的实例、messages 是空的。
    // 会话里存过对话 id 就按它复原——这正是"看一眼说明回来，聊天还在"。
    const remembered = getAiConversationId(auth.user?.id)
    if (remembered && !messages.value.length) {
      const restored = await openConversation({ id: remembered }, { asHistory: false })
      /*
       * 复原失败说明这段对话已经不在了（被删、或这份 id 根本不属于当前账号）。
       *
       * 必须把记下来的 id 清掉并说明情况：留着它，下一句提问会继续带着这个无效 id
       * 打过去并被后端拒绝；而什么都不说的话，用户看到的是"聊天突然空了"，
       * 只会以为是自己点错了。
       */
      if (!restored) {
        clearAiConversationId(auth.user?.id)
        showToast('上一段对话已不可用，已回到新对话')
      }
    }
  } catch (error) {
    conversations.value = []
  }
}

onMounted(load)

/** 离开顶部 / 底部超过这个距离才显示对应按钮——刚滚一点点就冒出来会挡住内容 */
const TO_TOP_THRESHOLD = 120
const TO_BOTTOM_THRESHOLD = 120

/**
 * 按钮的"待命"状态：任意一次操作（滚动、点按、按键）都让按钮出现，
 * 之后 3 秒无操作自动淡出。
 *
 * 两个按钮都浮在内容上，常驻就会随内容滚动盖住气泡文字。
 * 做成"操作时在、静下来就散"：想看的时候一定看得到，不看的时候绝不挡路。
 */
const IDLE_HIDE_DELAY = 3000
const idle = ref(false)
let idleTimer = null

const poke = () => {
  idle.value = false
  if (idleTimer) clearTimeout(idleTimer)
  idleTimer = setTimeout(() => { idle.value = true }, IDLE_HIDE_DELAY)
}

/**
 * 当前滚了多远（取两个滚动宿主中较大的那个）。
 *
 * 这个页面到底谁在滚，会随视口与布局变化：窄视口下可能是消息容器自己滚，
 * 桌面宽屏下是整页滚。只认其中一个，另一种情形下按钮就永远不出现（或永远不消失），
 * 而且不会有任何报错——所以两个都看。
 */
const scrolledBy = () => {
  const inner = listRef.value ? listRef.value.scrollTop : 0
  const outer = window.scrollY || document.documentElement.scrollTop || 0
  return Math.max(inner, outer)
}

/**
 * 距离底部还有多远。
 *
 * 这里不能照抄上面的"取较大者"：容器自己没有滚动条时，
 * scrollHeight - scrollTop - clientHeight 恒为 0，若取较小值就会永远判定"已经到底"，
 * "回底部"按钮于是永远不出现。所以先判断谁真的在滚，只问那一个。
 */
const distanceToBottom = () => {
  const el = listRef.value
  if (el && el.scrollHeight > el.clientHeight) {
    return el.scrollHeight - el.scrollTop - el.clientHeight
  }
  const total = Math.max(document.body.scrollHeight, document.documentElement.scrollHeight)
  const scrolled = window.scrollY || document.documentElement.scrollTop || 0
  return total - scrolled - window.innerHeight
}

const farFromTop = ref(false)
const farFromBottom = ref(false)
// 满足距离条件之外还得"没静下来"（见 poke）：静置 3 秒后自动让开
const showToTop = computed(() => farFromTop.value && !idle.value)
const showToBottom = computed(() => farFromBottom.value && !idle.value)

const syncFloatState = () => {
  farFromTop.value = scrolledBy() > TO_TOP_THRESHOLD
  farFromBottom.value = distanceToBottom() > TO_BOTTOM_THRESHOLD
}

const onChatScroll = () => {
  syncFloatState()
  poke()
}

const scrollToTop = () => {
  const el = listRef.value
  if (el) el.scrollTo({ top: 0, behavior: 'smooth' })
  window.scrollTo({ top: 0, behavior: 'smooth' })
  // 不在这里手动改位置状态：滚动动画本身会持续触发 onChatScroll，
  // 状态跟着真实位置走才不会出现"先隐藏、动画途中又冒出来"的闪烁。
  // poke 只负责让按钮在动画期间别淡出。
  poke()
}

const scrollToBottomNow = () => {
  scrollToBottom()
  poke()
}

/*
 * 拖滚动条、点按屏幕任意位置都算"操作"，按钮随之出现。
 * 故意不听 mousemove：桌面上鼠标一直在动，听了等于按钮永不消失，与需求正好相反。
 */
const ACTIVITY_EVENTS = ['pointerdown', 'touchstart', 'keydown']
// 页面级滚动也要监听：容器滚不动时，滚的是 window
onMounted(() => {
  ACTIVITY_EVENTS.forEach((name) => window.addEventListener(name, poke, { passive: true }))
  window.addEventListener('scroll', onChatScroll, { passive: true })
  // 进页面先亮 3 秒：否则首屏这两个按钮要等用户先动一下才出现
  poke()
  // 刷新时浏览器会把上次的滚动位置还回来，而这个过程不一定抛 scroll 事件；
  // 补一次主动同步，免得"明明停在中间，却两个按钮都不给"。
  nextTick(syncFloatState)
})
onBeforeUnmount(() => {
  composerObserver?.disconnect()
  holdActive = false
  stopVoice(true)
  pendingSend = false
  chatVersion++
  ACTIVITY_EVENTS.forEach((name) => window.removeEventListener(name, poke))
  window.removeEventListener('scroll', onChatScroll)
  if (idleTimer) clearTimeout(idleTimer)
})

/** 正在查看的历史对话 id；为空表示当前是新对话 */
const viewingId = ref('')
const loadingHistory = ref(false)

/**
 * 历史消息里的图片按 imageId 带鉴权取回。
 * img 标签发不了 Authorization 头，走 blob → objectURL；
 * 同一张图（同一 id）在本页生命周期内只取一次，切换历史对话不重复下载。
 */
const imageCache = new Map()
const resolveMessageImages = async () => {
  for (const message of messages.value) {
    if (!message.imageId || message.imageUrl) continue
    if (!imageCache.has(message.imageId)) {
      try {
        const blob = await http.get(`/ai/images/${message.imageId}`, { responseType: 'blob' })
        imageCache.set(message.imageId, blob ? URL.createObjectURL(blob) : '')
      } catch (error) {
        imageCache.set(message.imageId, '')
      }
    }
    message.imageUrl = imageCache.get(message.imageId) || null
  }
}

/**
 * 打开一条历史对话，把当时的消息与引用回填到消息流里。
 *
 * 这里不做任何权限判断：能不能看由服务端按 requester_id 定
 * （后端只返回"本人发起的"对话，看不该看的只会得到 404）。
 * 前端自己判权限既判不准，也会和服务端规则漂开——那才是真正的越权来源。
 *
 * 返回值表示这段对话是否真的打开了：调用方（挂载时恢复上一段对话）要靠它
 * 判断"是拉取失败"还是"对话已经不在了"，否则只能两者都当成功，静默留下一个无效 id。
 */
const openConversation = async (item, { asHistory = true } = {}) => {
  if (loadingHistory.value) return false
  loadingHistory.value = true
  const version = chatVersion
  try {
    const detail = await getAiConversation(item.id)
    if (version !== chatVersion) return false
    if (detail?.profileId) auth.setProfile(detail.profileId)
    conversationId.value = detail?.id || item.id
    // 只有从历史里点开才标记"正在查看"；恢复离开前的对话不算"在看历史"
    if (asHistory) viewingId.value = conversationId.value
    // 正在看的这一段也要记下来：否则"看完 A 段又翻到 B 段，离开再回来"会跳回 A
    rememberConversation(conversationId.value)
    messages.value = (detail?.messages || []).map((message) => ({
      id: message.id,
      role: message.role,
      content: message.content,
      // 历史消息里这个字段叫 refusalReason，实时回答才叫 refusal。
      // 不映射的话，历史里的拒答气泡会丢掉拒答样式，看起来像一条普通回答。
      refusal: message.refusalReason,
      citations: message.citations || [],
      // 演示模式的消息直接带 imageDataUrl，真实环境按 imageId 再取
      imageId: message.imageId || null,
      imageUrl: message.imageDataUrl || null
    }))
    resolveMessageImages()
    showToast(`已载入 ${messages.value.length} 条历史消息`)
    scrollToBottom()
    return true
  } catch (error) {
    // 已提示
    return false
  } finally {
    loadingHistory.value = false
  }
}

/** 回到新对话：只清空当前视图，不删任何历史记录 */
const startNew = () => {
  // 换对话时把还在跑的语音识别掐掉，免得转写结果落进新对话的输入框
  holdActive = false
  stopVoice(true)
  pendingSend = false
  cancelZone.value = false
  voiceMode.value = false
  chatVersion++
  viewingId.value = ''
  conversationId.value = ''
  messages.value = []
  // 主动开新对话就把暂存清掉：否则离开再回来会被"恢复"成上一段，与用户的动作相反
  rememberConversation('')
}
watch(() => auth.profileId, startNew, { flush: 'sync' })

/** 历史抽屉开关。列表与聊天区分离，聊天区永远只显示"当前这一段" */
const historyOpen = ref(false)

/* ---------------------- 历史对话多选与删除 ---------------------- */

const selecting = ref(false)
const selectedIds = ref([])
const deleting = ref(false)
const selectedCount = computed(() => selectedIds.value.length)
const allSelected = computed(() =>
  conversations.value.length > 0 && selectedIds.value.length === conversations.value.length
)

const enterSelectMode = () => {
  if (!conversations.value.length) return
  selecting.value = true
  selectedIds.value = []
}

const exitSelectMode = () => {
  selecting.value = false
  selectedIds.value = []
}

const isSelected = (id) => selectedIds.value.includes(id)

const toggleSelect = (id) => {
  selectedIds.value = isSelected(id)
    ? selectedIds.value.filter((item) => item !== id)
    : [...selectedIds.value, id]
}

const toggleSelectAll = () => {
  selectedIds.value = allSelected.value ? [] : conversations.value.map((item) => item.id)
}

const refreshConversations = async () => {
  conversations.value = (await listAiConversations()) || []
  // 刷新后可能少了几段（别的设备删过），别让"已选择"指向不存在的行
  const present = new Set(conversations.value.map((item) => item.id))
  selectedIds.value = selectedIds.value.filter((id) => present.has(id))
}

/** 打开抽屉时顺带刷新一次：在别的设备上聊过的记录也能立刻出现 */
const openHistory = async () => {
  historyOpen.value = true
  // 每次打开都从普通浏览状态开始，避免上次勾了一半再进来
  exitSelectMode()
  try {
    await refreshConversations()
  } catch (error) {
    // 已提示；保留原有列表，避免抽屉突然空掉
  }
}

const selectConversation = async (item) => {
  await openConversation(item)
  historyOpen.value = false
}

const startNewAndClose = () => {
  startNew()
  historyOpen.value = false
}

const onHistoryRowClick = (item) => {
  // 长按菜单打开后的那一次 click 不算"点开对话"
  if (Date.now() < suppressClickUntil.value) return
  if (selecting.value) toggleSelect(item.id)
  else selectConversation(item)
}

const deleteSelected = async () => {
  if (!selectedCount.value || deleting.value) return
  // 回答还在路上时删掉当前对话，回答落库会撞外键（对话已不存在），只能得到一句 500
  if (sending.value) {
    showToast('请等待本次回答完成后再删除对话')
    return
  }
  const ids = [...selectedIds.value]
  const count = ids.length
  try {
    await showConfirmDialog({
      title: '删除对话',
      message: `将永久删除选中的 ${count} 段对话及其全部消息、引用，无法恢复。审计日志不包含聊天正文，会继续保留删除动作的记录。`,
      confirmButtonText: '删除',
      confirmButtonColor: '#ee0a24'
    })
  } catch (error) {
    return
  }
  deleting.value = true
  try {
    const result = await deleteAiConversations(ids)
    // 后端会返回实际删掉的 id；万一旧版后端只有数量，勾选的都是本人列表里的，按整批处理
    const deletedIds = result?.deletedIds?.length ? result.deletedIds : (result?.deleted ? ids : [])
    conversations.value = conversations.value.filter((item) => !deletedIds.includes(item.id))
    // 正在看的这段被删了：聊天区必须回到新对话，不能留着一段已经不存在的内容
    if (deletedIds.includes(conversationId.value)) startNew()
    showSuccessToast(`已删除 ${result?.deleted ?? deletedIds.length} 段对话`)
    exitSelectMode()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    deleting.value = false
  }
}

/* ---------- 长按菜单：批量操作 / 编辑名称 / 置顶 / 删除 ---------- */

const LONG_PRESS_MS = 520
const menuOpen = ref(false)
const menuItem = ref(null)
const menuStyle = ref({})
// 长按结束后浏览器还会补一次 click；抑制它，否则菜单刚出现就被"打开对话"顶掉
const suppressClickUntil = ref(0)
const renameOpen = ref(false)
const renameText = ref('')
const renameTargetId = ref('')
let pressTimer = null
let pressOrigin = null

const cancelLongPress = () => {
  if (pressTimer) {
    clearTimeout(pressTimer)
    pressTimer = null
  }
  pressOrigin = null
}

/**
 * 在触点附近弹出菜单，并把它夹在视口内。
 *
 * 菜单是 fixed 定位而不是挂在行内：抽屉本身可滚动，
 * 行内绝对定位会随列表一起滚走，菜单看起来像"飘在半空不知道该点哪一行"。
 */
const openHistoryMenu = (item, x, y) => {
  if (!item) return
  menuItem.value = item
  const width = 168
  const height = 208
  const margin = 10
  menuStyle.value = {
    left: `${Math.min(Math.max(x - 24, margin), window.innerWidth - width - margin)}px`,
    top: `${Math.min(Math.max(y - 24, margin), window.innerHeight - height - margin)}px`
  }
  menuOpen.value = true
  suppressClickUntil.value = Date.now() + 450
}

const closeHistoryMenu = () => {
  menuOpen.value = false
  menuItem.value = null
}

const onMenuMaskClick = () => {
  if (Date.now() < suppressClickUntil.value) return
  closeHistoryMenu()
}

const startLongPress = (item, event) => {
  if (selecting.value || event.isPrimary === false) return
  cancelLongPress()
  pressOrigin = { x: event.clientX, y: event.clientY }
  pressTimer = setTimeout(() => {
    pressTimer = null
    openHistoryMenu(item, pressOrigin.x, pressOrigin.y)
  }, LONG_PRESS_MS)
}

const moveLongPress = (event) => {
  if (!pressTimer || !pressOrigin) return
  // 手指在滚动列表，不是长按：超过阈值就放弃
  if (Math.hypot(event.clientX - pressOrigin.x, event.clientY - pressOrigin.y) > 10) cancelLongPress()
}

const onRowContextMenu = (item, event) => {
  cancelLongPress()
  openHistoryMenu(item, event.clientX, event.clientY)
}

const menuBatch = () => {
  const item = menuItem.value
  closeHistoryMenu()
  if (!item) return
  selecting.value = true
  selectedIds.value = [item.id]
}

const menuRename = () => {
  const item = menuItem.value
  if (!item) return
  renameTargetId.value = item.id
  renameText.value = item.title || ''
  closeHistoryMenu()
  renameOpen.value = true
}

const submitRename = async () => {
  const title = renameText.value.trim()
  if (!title) {
    showToast('对话名称不能为空')
    return false
  }
  try {
    await renameAiConversation(renameTargetId.value, title)
    const target = conversations.value.find((item) => item.id === renameTargetId.value)
    if (target) target.title = title
    showSuccessToast('名称已更新')
    return true
  } catch (error) {
    return false
  }
}

const beforeRenameClose = (action) => (action === 'confirm' ? submitRename() : true)

// 抽屉关掉时一并收起浮层，避免菜单留在屏幕上指向一个已经看不见的列表
watch(historyOpen, (open) => {
  if (!open) {
    closeHistoryMenu()
    renameOpen.value = false
  }
})

const menuPin = async () => {
  const item = menuItem.value
  closeHistoryMenu()
  if (!item) return
  try {
    await pinAiConversation(item.id, !item.pinned)
    await refreshConversations()
    showSuccessToast(item.pinned ? '已取消置顶' : '已置顶')
  } catch (error) {
    // 请求层已统一提示
  }
}

const menuDelete = async () => {
  const item = menuItem.value
  closeHistoryMenu()
  if (!item) return
  if (sending.value) {
    showToast('请等待本次回答完成后再删除对话')
    return
  }
  try {
    await showConfirmDialog({
      title: '删除对话',
      message: `将永久删除「${item.title || '未命名对话'}」及其全部消息、引用，无法恢复。`,
      confirmButtonText: '删除',
      confirmButtonColor: '#ee0a24'
    })
  } catch (error) {
    return
  }
  deleting.value = true
  try {
    const result = await deleteAiConversations([item.id])
    const deletedIds = result?.deletedIds?.length ? result.deletedIds : [item.id]
    conversations.value = conversations.value.filter((entry) => !deletedIds.includes(entry.id))
    if (deletedIds.includes(conversationId.value)) startNew()
    showSuccessToast('对话已删除')
  } catch (error) {
    // 请求层已统一提示
  } finally {
    deleting.value = false
  }
}

/**
 * 反查当前所在对话的显示信息。
 *
 * 抽屉关着的时候也必须能看出"我在哪一段"——否则用户读完历史、
 * 又提了一个问题，就再也分不清这条回答落进了哪次对话里。
 */
const conversationLabel = (id) => {
  const item = conversations.value.find((entry) => entry.id === id)
  return item ? `正在查看 ${formatDateTime(item.createdAt)} 的对话` : '正在查看历史对话'
}

/**
 * 按「今天 / 本周 / 本月 / 更早」分组。
 *
 * 平铺一堆时间戳时，想找"上周问的那件事"只能逐行读时间；分组之后是扫一眼标题。
 *
 * 分界线用**自然周（周一起算）**，而不是"往前推 7 天"：
 * 后者会把上上周的周日也算进"本周"，与人对"这周"的理解对不上，
 * 而且这种错位不会报错，只会让人怀疑自己记错了日期。
 *
 * 用普通函数而不是 computed：列表上限 20 条，重算成本可以忽略；
 * 换成 computed 要多引一个 API，收益为零。
 */
const conversationGroups = () => {
  const now = new Date()
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const weekday = (now.getDay() + 6) % 7 // JS 里周日是 0，这里换算成"周一起算"
  const weekStart = todayStart - weekday * 86400000
  const monthStart = new Date(now.getFullYear(), now.getMonth(), 1).getTime()

  const buckets = [
    { label: '今天', from: todayStart, to: Infinity },
    { label: '本周', from: weekStart, to: todayStart },
    { label: '本月', from: monthStart, to: weekStart },
    { label: '更早', from: -Infinity, to: monthStart }
  ]
  const groups = buckets.map((bucket) => ({ label: bucket.label, items: [] }))
  conversations.value.forEach((item) => {
    // 置顶项固定在顶部，不再按日期分散到各分组
    if (item.pinned) return
    const at = new Date(item.createdAt).getTime()
    const index = buckets.findIndex((bucket) => at >= bucket.from && at < bucket.to)
    if (index >= 0) groups[index].items.push(item)
  })
  const pinned = conversations.value.filter((item) => item.pinned)
  if (pinned.length) groups.unshift({ label: '置顶', items: pinned })
  // 空分组不渲染：否则会留下只有标题没有内容的空档
  return groups.filter((group) => group.items.length)
}

/*
 * 当前对话 id 的暂存：进"安全边界"这类页面是路由跳转，本组件会卸载，
 * messages 是组件内状态、随之丢失——用户只是想看一眼说明，回来发现聊天没了。
 * 所以把对话 id 存到会话级存储里，返回时按 id 重新拉一次即可复原。
 *
 * 真正的实现在 utils/session.js：它不再只是本页面的私事——登录流程
 * （stores/auth.js）也必须能清掉它，否则重新登录会带着上一段对话的 id 提问。
 * 这里保留同名薄封装，调用点保持不变。
 */
const rememberConversation = (id) => setAiConversationId(id, auth.user?.id)

/* ---------------------------- 图片输入 ---------------------------- */

/*
 * 相机/相册入口复用计划录入的 MedicationScanner：同一套取景、快门、相册与确认交互，
 * 用户不用为两个功能学两套拍照方式。拍完先挂在输入条上当附件（可撤下重拍），
 * 发送时才上传——拆成"上传拿 imageId + 提问带 imageId"两步，提问的 JSON 契约不变。
 */
const scannerOpen = ref(false)
const attachment = ref(null)
const uploading = ref(false)

/** 压到长边 1600px 的 JPEG：聊天里看清药盒文字足够，也把上传体积压到几百 KB */
const compressImage = (file) => new Promise((resolve) => {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) return resolve(file)
  const source = URL.createObjectURL(file)
  const image = new Image()
  image.onload = () => {
    URL.revokeObjectURL(source)
    const scale = Math.min(1, 1600 / Math.max(image.width, image.height))
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(image.width * scale))
    canvas.height = Math.max(1, Math.round(image.height * scale))
    canvas.getContext('2d').drawImage(image, 0, 0, canvas.width, canvas.height)
    canvas.toBlob((blob) => {
      resolve(blob && blob.size < file.size ? new File([blob], '图片.jpg', { type: 'image/jpeg' }) : file)
    }, 'image/jpeg', 0.85)
  }
  image.onerror = () => { URL.revokeObjectURL(source); resolve(file) }
  image.src = source
})

const onImageSelected = async (file) => {
  if (!file) return
  const compressed = await compressImage(file)
  if (attachment.value) URL.revokeObjectURL(attachment.value.url)
  attachment.value = { file: compressed, url: URL.createObjectURL(compressed) }
}

const removeAttachment = () => {
  if (attachment.value) URL.revokeObjectURL(attachment.value.url)
  attachment.value = null
}

const previewMessageImage = (message) => {
  if (message.imageUrl) showImagePreview([message.imageUrl])
}

/* ---------------------------- 语音输入 ---------------------------- */

/*
 * 用浏览器自带的 Web Speech API，只取转写后的文字，不录音、不上传音频。
 *
 * 交互对齐元宝的语音条：按住说话，松开直接把转写结果作为问题发送，
 * 手指上滑进入取消区（浮层变红），松开即取消；发送后停在语音态，方便连着问。
 * 点一下开始、再点一下结束的开关式在手机上很容易误触成一直录音，不用。
 * 桌面端按住鼠标同样有效，键盘用 Enter 按下/松开。
 */
const SpeechRecognitionCtor = window.SpeechRecognition || window.webkitSpeechRecognition
/* 文字输入与语音输入是同一个输入区的两种形态，共用 question，切换不丢内容 */
const voiceMode = ref(false)
const recording = ref(false)
/* 录音浮层当前是否处于"上滑取消"区：只影响浮层颜色与文案，判定在 onVoiceUp */
const cancelZone = ref(false)
let recognition = null
let voiceTimer = null
let voiceSession = 0
let voiceBase = ''
let voiceFinal = ''
let voiceStartedAt = 0
let holdStartY = 0
/* 松开时若已成功启动识别，等 onend 交付最终转写后再发送 */
let pendingSend = false
/* 本次按住是否真的启动过识别；自然结束后 recognition 会清空，但不能据此强制切回文本框 */
let holdActive = false

/** 已输入的文字和转写结果之间：中文直接接，英文/数字留一个空格 */
const joinVoiceText = (base, text) => {
  if (!base) return text
  return /[A-Za-z0-9]$/.test(base) ? `${base} ${text}` : `${base}${text}`
}

/**
 * 结束识别。
 *
 * discard=true 用于"离开页面/切换对话/发送"：直接 abort 并递增会话号，
 * 让随后才到的 onresult 认不出自己属于哪一次，避免把旧转写填回已经清空的输入框。
 */
const stopVoice = (discard = false) => {
  if (!recognition) return
  const current = recognition
  recognition = null
  if (voiceTimer) {
    clearTimeout(voiceTimer)
    voiceTimer = null
  }
  if (discard) {
    voiceSession++
    // 丢弃转写的同时必须取消"松开发送"的约定，否则 onend 还会把旧结果发出去
    pendingSend = false
  }
  recording.value = false
  try {
    if (discard) current.abort()
    else current.stop()
  } catch (error) {
    // 已经结束的识别再 stop 会抛，忽略
  }
}

/** 语音/文字两种形态互切；只有这个主动动作才改变输入形态 */
const toggleVoiceMode = () => {
  if (sending.value || loadingHistory.value) return
  holdActive = false
  stopVoice(true)
  voiceMode.value = !voiceMode.value
}

/**
 * 松开"按住说话"：发送或取消后都保持语音输入框，方便继续操作；
 * 文本发送同理，send 本身不改变 voiceMode。
 *
 * 只有本次语音根本没启动成功时才退回文本框，避免用户卡在不可用的录音条上。
 */
const onVoiceUp = () => {
  if (!holdActive) {
    recording.value = false
    cancelZone.value = false
    pendingSend = false
    voiceMode.value = false
    return
  }
  holdActive = false
  if (cancelZone.value) {
    // 取消只放弃本次转写，仍停在语音输入框；用户可立即重新按住
    pendingSend = false
    question.value = voiceBase
    stopVoice(true)
    cancelZone.value = false
    return
  }
  if (recognition) {
    // 正常松开：转写要等 onend 交付最终结果，约定好再发送
    pendingSend = true
    stopVoice()
    return
  }
  // 识别服务可能在松手前已自然结束：结果已写入 question，直接发送，保持语音形态
  pendingSend = false
  cancelZone.value = false
  const content = question.value.trim()
  if (content) send(content)
  else showToast('没有识别到内容，请重试')
}

/** 按住期间手指上滑超过阈值即进入取消区，浮层随之变红 */
const onVoiceMove = (event) => {
  if (!holdActive) return
  cancelZone.value = event.clientY < holdStartY - 70
}

/**
 * 按住时把指针捕获到按钮上。
 *
 * 录音浮层出现会让底部区域重新布局，按钮可能"从手指底下挪开"；
 * 不捕获的话，浏览器会立刻判定为 pointerleave，录音刚开始就结束。
 * 捕获之后 pointermove/pointerup 都送回这里，上滑取消才有坐标可用。
 */
const onVoicePointerDown = (event) => {
  if (event.button != null && event.button !== 0) return
  holdStartY = event.clientY
  cancelZone.value = false
  holdActive = false
  try {
    event.currentTarget.setPointerCapture?.(event.pointerId)
  } catch (error) {
    // 老浏览器不支持指针捕获：仍按普通 pointerup 处理
  }
  startVoice()
}

const startVoice = () => {
  if (sending.value || loadingHistory.value || recording.value) return
  /*
   * 浏览器只在安全上下文里开放麦克风与语音识别：
   * localhost / HTTPS 可以，手机用局域网 IP 的 http:// 打开会被直接禁用。
   * 先讲清楚原因，比让用户对着一个永远没反应的按钮强。
   */
  if (window.isSecureContext === false) {
    showToast('语音输入需要 HTTPS 或本机访问；当前 HTTP 局域网会被浏览器禁用')
    return
  }
  if (!SpeechRecognitionCtor) {
    showToast('当前浏览器不支持语音输入，可改用系统键盘上的语音键')
    return
  }
  const instance = new SpeechRecognitionCtor()
  const session = ++voiceSession
  voiceBase = question.value
  voiceFinal = ''
  voiceStartedAt = Date.now()
  // 上一轮如果 onend 没来得及清，残留的发送约定会让这次说完"自动发出旧话"
  pendingSend = false
  instance.lang = 'zh-CN'
  instance.continuous = true
  instance.interimResults = true
  instance.maxAlternatives = 1
  instance.onresult = (event) => {
    if (session !== voiceSession) return
    let interim = ''
    for (let i = event.resultIndex; i < event.results.length; i += 1) {
      const result = event.results[i]
      const text = result[0]?.transcript || ''
      if (result.isFinal) voiceFinal += text
      else interim += text
    }
    question.value = joinVoiceText(voiceBase, voiceFinal + interim).slice(0, 2000)
  }
  instance.onerror = (event) => {
    if (session !== voiceSession) return
    const tips = {
      'not-allowed': '麦克风权限被拒绝，请在浏览器设置中允许',
      'service-not-allowed': '当前环境不允许语音识别，请改用 HTTPS 或本机访问',
      'audio-capture': '没有检测到可用的麦克风',
      'no-speech': '没有听清，请再说一次',
      network: '语音服务连接失败，请检查网络'
    }
    if (event.error === 'no-speech' && Date.now() - voiceStartedAt < 700) {
      // 只是点了一下就松手：这是"没按住"，不是"没听清"
      showToast('按住麦克风说话，松开结束')
      return
    }
    if (event.error !== 'aborted' && tips[event.error]) showToast(tips[event.error])
  }
  instance.onend = () => {
    if (session !== voiceSession) return
    recording.value = false
    recognition = null
    if (voiceTimer) {
      clearTimeout(voiceTimer)
      voiceTimer = null
    }
    /*
     * 松开发送：等 onend 才有最终转写，此时 question 里已是完整文本。
     * 发送、取消和识别自然结束都不改 voiceMode；文本发送也保持文本框。
     */
    if (pendingSend) {
      pendingSend = false
      cancelZone.value = false
      const content = question.value.trim()
      if (content) {
        send(content)
        return
      }
      showToast('没有识别到内容，请重试')
    }
  }
  try {
    instance.start()
    recognition = instance
    holdActive = true
    recording.value = true
    // 识别服务偶尔不会自己收尾，兜一个上限，别让按钮一直停在录音态
    voiceTimer = setTimeout(() => stopVoice(), 60000)
  } catch (error) {
    showToast('语音输入启动失败，请稍后重试')
  }
}

const send = async (text) => {
  const content = (text ?? question.value).trim()
  if (!content || sending.value || loadingHistory.value || uploading.value) return
  // 发送意味着这次说话结束：丢掉还没返回的转写，免得它落进刚清空的输入框
  stopVoice(true)
  /*
   * 先传图再提问：上传失败时保持原状（附件仍在输入条上），重试即可；
   * 预览地址的所有权交给消息气泡，附件清空时不再释放。
   */
  let imageId = null
  let imageUrl = null
  if (attachment.value) {
    uploading.value = true
    try {
      const result = await uploadAiImage(attachment.value.file, attachment.value.url)
      imageId = result?.id || null
      imageUrl = attachment.value.url
    } catch (error) {
      uploading.value = false
      return
    }
    uploading.value = false
  }
  messages.value.push({ id: `local-${Date.now()}`, role: 'USER', content, imageId, imageUrl })
  question.value = ''
  attachment.value = null
  sending.value = true
  const version = chatVersion
  scrollToBottom()
  try {
    // 档案列表来自演示数据时不要把它的 id 传给后端（后端不认识这些 id）
    const result = await askAi({
      question: content,
      conversationId: conversationId.value || undefined,
      profileId: profileStore.fromDemo ? undefined : auth.profileId || undefined,
      imageId: imageId || undefined
    })
    if (version !== chatVersion) return
    /*
     * 后端在"拒答""没有可依据的已审核资料"等未落库的分支里不返回 conversationId。
     *
     * 这时绝不能把当前对话 id 清掉：清掉之后，下一句提问就不带 id 了，
     * 后端会另开一段对话——用户看到的就是"聊着聊着话题自己切换了"，
     * 而且完全不知道为什么。只有用户主动点"新建对话"（startNew）或重新登录，
     * 才允许丢掉当前这一段。
     */
    if (result.conversationId) {
      conversationId.value = result.conversationId
      rememberConversation(conversationId.value)
    }
    messages.value.push({
      id: result.messageId || `ai-${Date.now()}`,
      role: 'ASSISTANT',
      content: result.answer,
      refusal: result.refusal,
      citations: result.citations || [],
      suggestion: result.suggestion
    })
    scrollToBottom()
  } catch (error) {
    // 已提示
  } finally {
    sending.value = false
  }
}

</script>

<template>
  <div class="page page--footer ai-page" :class="{'ai-page--empty':!messages.length}" :style="{'--qa-composer-height':composerHeight+'px'}">
    <!--
      顶部固定条：三个动作常驻页首。

      用 fixed 而不是 sticky：sticky 依赖"祖先链上没有 overflow 裁剪"，
      这个页面里任何一层祖先将来加了 overflow 都会让它静默失效——
      表现是"滚下去按钮就不见了"，且不会有任何报错。
      fixed 没有这个前提，代价是需要一个等高占位（否则首屏内容会被压到条下面）。
    -->
    <header class="ai-header">
      <div class="ai-header-main">
        <button type="button" class="ai-icon-button" aria-label="历史对话" @click="openHistory()"><van-icon name="wap-nav" /></button>
        <div class="ai-heading"><h1>智能问答</h1><span><i /> 依据可查</span></div>
        <div class="ai-header-actions"><button type="button" class="ai-icon-button" aria-label="问答范围与安全边界" @click="router.push('/safety')"><van-icon name="shield-o" /></button><button type="button" class="ai-icon-button" aria-label="新建对话" :disabled="sending" @click="startNew"><van-icon name="edit" /></button></div>
      </div>
      <AiModuleNav active="qa" :disabled="sending" />
      <button type="button" class="ai-profile" @click="switcher.open()"><van-icon name="contact-o" /><span>当前档案：{{ profileStore.current?.displayName || '未选择档案' }}</span><van-icon name="arrow-down" /></button>
    </header>

    <div class="ai-main" :class="{ 'ai-main--empty': !messages.length }">
        <div v-if="!messages.length" class="ai-welcome">
          <!--
            打招呼用账号昵称，而不是当前档案里的姓名：
            档案姓名是"给谁用药"（可能是家里老人），这声招呼是对着正在使用系统的人说的。
            昵称在注册时必填、个人资料里可改，正常不会为空；留个兜底是为了
            极端情况下（旧数据没有昵称）不至于显示成"Hi，undefined"。
          -->
          <div class="ai-welcome-mark" aria-hidden="true"><van-icon name="chat-o" /><span>✦</span></div>
          <p class="ai-hello">Hi，{{ auth.user?.displayName || '你好' }}</p>
          <h2>从用药记录里，找到答案</h2>
          <p class="ai-intro">查询已授权的计划、服药记录和资料来源。<br />此处只回答与解释，不创建或修改计划。</p>
          <div class="ai-prompts"><button v-for="item in examples" :key="item.text" type="button" :disabled="sending || loadingHistory" @click="send(item.text)"><van-icon :name="item.icon" /><span><strong>{{ item.text }}</strong><small>{{ item.detail }}</small></span><van-icon name="arrow" /></button></div>
        </div>

      <!-- 当前所在对话的提示条：抽屉关着时也要能一眼看出"我在哪一段" -->
      <div v-if="viewingId" class="viewing-bar">
        <span class="muted small">{{ conversationLabel(viewingId) }}</span>
        <span class="muted small" @click="startNew">新对话</span>
      </div>

      <div ref="listRef" class="chat-body" aria-live="polite" aria-busy="sending || loadingHistory" @scroll.passive="onChatScroll">
        <p v-if="loadingHistory" class="ai-loading"><van-loading size="16px" /> 正在载入对话…</p>
        <template v-for="message in messages" :key="message.id">
          <div v-if="message.role === 'USER'" class="bubble bubble--user">
            <img v-if="message.imageUrl" :src="message.imageUrl" class="bubble-image" alt="随提问发送的图片" @click="previewMessageImage(message)" />
            <p v-if="message.content" style="margin: 0;">{{ message.content }}</p>
          </div>
          <div v-else class="bubble bubble--ai" :class="{ 'bubble--refusal': message.refusal }">
            <p style="margin: 0;">{{ message.content }}</p>
            <details v-if="message.citations?.length" class="citation">
              <summary>查看引用来源 <span>{{message.citations.length}} 项依据</span></summary>
              <div class="citation-excerpts">
              <p v-for="citation in message.citations" :key="citation.id" style="margin: 0 0 4px;">
                · {{ citation.sourceTitle }}（{{ citation.sourceVersion }}）
                <span v-if="citation.reviewerName"> · {{ citation.sourceType === 'SYSTEM_NOTICE' ? '提供／核对人' : '资料审核人' }} {{ citation.reviewerName }}</span>
                <br />{{ citation.excerpt }}
              </p>
              </div>
            </details>
            <div v-if="message.suggestion" class="citation">
              <p style="margin:0 0 8px">如需录入用药资料，请进入独立的计划录入助手核对。</p>
              <router-link to="/plan-assistant">打开计划录入助手 <van-icon name="arrow"/></router-link>
            </div>
          </div>
        </template>
        <div v-if="sending" class="bubble bubble--ai muted">正在根据已授权数据整理回答…</div>
      </div>

    </div>

    <!--
      历史对话抽屉：把列表从消息流里搬出来，聊天区永远只显示"当前这一段"。

      这就是其他 AI 客户端的样子——历史不堆在对话下方，
      否则一屏里既不是聊天也不是列表，两件事都不好读。
      顺序沿用服务端：列表按时间倒序（最近的在最上），
      对话内的消息按时间正序（后端 ORDER BY created_at, id）。
    -->
    <van-popup v-model:show="historyOpen" class="ai-history-popup" position="left" :style="{ width: '78%', height: '100%' }">
      <div class="history-panel">
        <div class="history-scroll">
          <!-- 新建对话放在最上、独立成块：它是抽屉里唯一"什么都不选"的动作，
               和下面一长串历史混在同一行里，反而容易被当成一个筛选项 -->
          <div v-if="!selecting" class="new-chat" @click="startNewAndClose">
            <van-icon name="plus" />
            <span>新建对话</span>
          </div>

          <!-- 多选态：全选 / 已选择 N 条 / 取消，与列表一起吸在抽屉顶部 -->
          <div v-if="selecting" class="select-head">
            <div class="select-all" @click="toggleSelectAll">
              <van-icon :name="allSelected ? 'checked' : 'circle'" :color="allSelected ? '#1684e8' : '#c8d2e0'" />
              <span>全选</span>
            </div>
            <span class="select-count">已选择 {{ selectedCount }} 条</span>
            <span class="select-cancel" @click="exitSelectMode">取消</span>
          </div>
          <div v-else-if="conversations.length" class="history-toolbar">
            <span class="muted small">历史对话</span>
            <span class="history-manage" @click="enterSelectMode">管理</span>
          </div>

          <div v-if="!conversations.length" class="muted small">还没有历史对话。</div>

          <div v-for="group in conversationGroups()" :key="group.label">
            <div class="chat-group-title">{{ group.label }}</div>
            <div
              v-for="item in group.items"
              :key="item.id"
              class="history-row"
              :class="{ 'is-active': item.id === viewingId, 'is-selected': selecting && isSelected(item.id) }"
              @click="onHistoryRowClick(item)"
              @pointerdown="startLongPress(item, $event)"
              @pointermove="moveLongPress"
              @pointerup="cancelLongPress"
              @pointercancel="cancelLongPress"
              @pointerleave="cancelLongPress"
              @contextmenu.prevent="onRowContextMenu(item, $event)"
            >
              <van-icon
                v-if="selecting"
                :name="isSelected(item.id) ? 'checked' : 'circle'"
                :color="isSelected(item.id) ? '#1684e8' : '#c8d2e0'"
                class="history-check"
              />
              <div class="history-row-body">
                <div class="history-row-title">
                  {{ item.title || '（未命名对话）' }}
                  <!-- 不能只靠底色区分：色弱用户看不出高亮，必须有一个文字标记 -->
                  <span v-if="item.id === viewingId" class="kv-tag">当前</span>
                </div>
                <div class="history-row-meta">{{ formatDateTime(item.createdAt) }} · {{ item.messageCount }} 条</div>
              </div>
            </div>
          </div>

          <p v-if="!selecting" class="muted small mt-8" style="margin-bottom: 0;">按时间倒序，只显示你自己发起的对话。</p>
        </div>

        <!-- 删除条固定在抽屉底部，不随列表滚动；未选中时置灰 -->
        <div v-if="selecting" class="history-delete-bar">
          <button type="button" class="history-delete-btn" :disabled="!selectedCount || deleting" @click="deleteSelected">
            <van-icon name="delete-o" />
            <span>删除<span v-if="selectedCount">（{{ selectedCount }}）</span></span>
          </button>
        </div>
      </div>
    </van-popup>

    <!--
      长按菜单：浮在触点附近，而不是固定居中。
      透明遮罩只负责"点空白处关闭"，不改变页面布局；z-index 高于抽屉。
    -->
    <div v-if="menuOpen" class="history-menu-mask" @click="onMenuMaskClick" @contextmenu.prevent></div>
    <div v-if="menuOpen" class="history-menu" :style="menuStyle" role="menu">
      <button type="button" class="history-menu-item" @click="menuBatch">批量操作</button>
      <button type="button" class="history-menu-item" @click="menuRename">编辑名称</button>
      <button type="button" class="history-menu-item" @click="menuPin">{{ menuItem?.pinned ? '取消置顶' : '置顶' }}</button>
      <button type="button" class="history-menu-item history-menu-item--danger" @click="menuDelete">删除</button>
    </div>

    <van-dialog
      v-model:show="renameOpen"
      title="编辑名称"
      show-cancel-button
      :before-close="beforeRenameClose"
    >
      <div style="padding: 10px 16px 8px;">
        <van-field
          v-model="renameText"
          maxlength="60"
          show-word-limit
          placeholder="给这段对话起个名字"
          autocomplete="off"
        />
      </div>
    </van-dialog>

    <div ref="composerRef" class="ai-composer-wrap">
      <!--
        示范提问句：挂在输入框正上方，随底部操作条一起固定。
        放在这里而不是页面顶端，是为了不被不断增长的对话文本盖住——
        无论聊了多少轮、滚到哪里，它都在原地，随时可以点一下直接提问。
      -->
      <div class="ai-composer">
        <!--
          拍照入口（对齐元宝）：点开全屏相机，拍药盒/处方/检查单，
          确认后作为附件挂在输入条上，随下一条提问一起发送。
        -->
        <button
          type="button"
          class="ai-camera-button"
          aria-label="拍照问用药"
          title="拍照问用药"
          :disabled="sending || uploading || loadingHistory"
          @click="scannerOpen = true"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M3 8a2 2 0 0 1 2-2h2.2l1.1-1.7A2 2 0 0 1 10 3.4h4a2 2 0 0 1 1.7.9L16.8 6H19a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" />
            <circle cx="12" cy="12.2" r="3.3" />
          </svg>
        </button>
        <!--
          这个输入框必须显式关掉浏览器的表单记忆（autocomplete="off"），并给一个独立的 name。
          它不是表单字段，而是"问一句话"的入口；不给的话浏览器会把同源下**别的表单**里
          填过的值当作候选塞进来（实测出现"本人型""08:00""2026-09-22"这类档案/提醒表单的输入），
          看起来就像系统在乱猜——比没有任何提示更糟。
          name 也必须给：没有 name 时浏览器把同源所有无名文本框的历史混在一起，正是上面那种串台。
        -->
        <van-field
          v-if="!voiceMode"
          v-model="question"
          name="ai-question"
          autocomplete="off"
          autocorrect="off"
          autocapitalize="off"
          :spellcheck="false"
          type="textarea"
          :autosize="{minHeight:24,maxHeight:112}"
          rows="1"
          maxlength="2000"
          aria-label="用药问题"
          placeholder="问问用药安排或资料来源…"
          :disabled="sending || loadingHistory"
          :readonly="recording"
          @keydown.enter="onQuestionEnter"
        />
        <!--
          语音形态：整条输入区变成"按住说话"，松开后回到文字框展示转写结果。
          touch-action:none 必须给，否则手机按住时页面会跟着滚动，录音被 pointercancel 打断。
        -->
        <button
          v-else
          type="button"
          class="ai-hold-button"
          :class="{ 'is-recording': recording }"
          :aria-label="recording ? '松开发送，上滑取消' : '按住说话'"
          :aria-pressed="recording"
          :disabled="sending || loadingHistory"
          @pointerdown.prevent="onVoicePointerDown($event)"
          @pointerup.prevent="onVoiceUp"
          @pointercancel="onVoiceUp"
          @pointermove="onVoiceMove"
          @keydown.enter.prevent="startVoice"
          @keyup.enter.prevent="onVoiceUp"
          @contextmenu.prevent
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <rect x="9" y="3" width="6" height="11" rx="3" />
            <path d="M5 11a7 7 0 0 0 14 0" />
            <path d="M12 18v3M8.5 21h7" />
          </svg>
          <span>{{ recording ? '正在聆听…' : '按住 说话' }}</span>
        </button>
        <!-- 两种输入形态互切：文字态显示声波图标，语音态显示键盘图标 -->
        <button
          type="button"
          class="ai-mode-button"
          :aria-label="voiceMode ? '切换为文字输入' : '切换为语音输入'"
          :title="voiceMode ? '切换为文字输入' : '切换为语音输入'"
          :disabled="sending || loadingHistory"
          @click="toggleVoiceMode"
        >
          <VoiceInputIcon v-if="!voiceMode" />
          <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <rect x="3" y="6" width="18" height="12" rx="2" />
            <path d="M7 10h.01M11 10h.01M15 10h.01M7 14h.01M11 14h.01M15 14h.01M18 10h.01M18 14h.01" />
          </svg>
        </button>
        <button v-if="!voiceMode" type="button" class="ai-send-button" aria-label="发送问题" :disabled="sending || uploading || loadingHistory || !question.trim()" @click="send()"><van-loading v-if="sending || uploading" size="18px" color="white" /><SendArrowIcon v-else /></button>
      </div>
      <!-- 已拍好待发的图片：可撤下重拍；发送时随提问一起上传 -->
      <div v-if="attachment" class="ai-attachment">
        <img :src="attachment.url" alt="待发送的图片" />
        <span>图片已就绪，随下一条提问一起发送</span>
        <button type="button" class="ai-attachment-remove" aria-label="移除图片" @click="removeAttachment"><van-icon name="cross" /></button>
      </div>
      <p class="ai-composer-note" :class="{ 'is-listening': recording }">
        {{ recording ? '正在聆听…' : voiceMode ? '按住说话，松开发送 · 上滑取消' : '仅查询与解释已授权资料 · 不创建或修改用药计划' }}
      </p>
    </div>

    <!--
      录音浮层：对齐元宝的按住说话反馈——声波动画 + "松开发送 上滑取消"，
      手指上滑进入取消区后整条变红、文案换成"松开 取消"。
      纯视觉层，pointer-events 关掉：触摸事件仍由按住条接收（指针捕获在它身上），
      颜色语义用品牌蓝=发送、警示红=取消，而不是照抄元宝的绿色。
    -->
    <div v-if="recording" class="voice-overlay" :class="{ 'is-cancel': cancelZone }" aria-hidden="true">
      <div class="voice-wave">
        <i v-for="i in 26" :key="i" :style="{ animationDelay: `${(i % 13) * 70}ms` }" />
      </div>
      <p class="voice-hint">{{ cancelZone ? '松开 取消' : '松开发送 上滑取消' }}</p>
      <div class="voice-bar"></div>
    </div>

    <!--
      悬浮操作按钮：回顶部 / 到底部。
      只在"确实滚出去了一段"时才有意义，且静置 3 秒自动淡出；
      任何一次触摸、点按、按键或滚动都会让它们重新出现（见 poke）。
    -->
    <Transition name="float-fade">
      <div v-if="showToTop" class="float-btn to-top" @click="scrollToTop">
        <van-icon name="arrow-up" />
      </div>
    </Transition>
    <Transition name="float-fade">
      <div v-if="showToBottom" class="float-btn to-bottom" @click="scrollToBottomNow">
        <van-icon name="arrow-down" />
      </div>
    </Transition>

    <AppTabbar active="ai" />
    <ProfileSwitcher ref="switcher" />
    <!-- 拍照 / 相册选择：与计划录入助手共用同一个扫描组件，流程文案按问答场景给 -->
    <MedicationScanner
      v-model:show="scannerOpen"
      note="对准药盒、处方或检查单，确认后图片会挂在输入框上"
      privacy="图片仅用于本次提问，确认前不会上传"
      @select="onImageSelected"
    />
  </div>
</template>

<style scoped>
.ai-page { min-height:100vh; min-height:100dvh; padding-top:164px; padding-bottom:calc(var(--qa-composer-height,104px) + var(--app-tabbar-height) + var(--app-tabbar-gap) + 24px + env(safe-area-inset-bottom)); background:radial-gradient(ellipse at 90% 88%,#ddf5ef80,transparent 45%),linear-gradient(160deg,#fbfcfe,#f5f8fa); }
.ai-header { position:fixed; inset:0 0 auto; z-index:20; padding:12px 20px 10px; background:rgba(250,252,253,.94); backdrop-filter:blur(18px); }
.ai-header-main { display:flex; align-items:center; gap:12px; max-width:900px; margin:auto; }
.ai-icon-button { display:grid; place-items:center; width:38px; height:38px; flex:none; border:0; border-radius:50%; background:#fff; color:#354450; font-size:22px; cursor:pointer; }
.ai-heading { display:flex; align-items:center; gap:10px; min-width:0; }
.ai-heading h1 { margin:0; font-size:20px; font-weight:650; letter-spacing:.3px; color:#20353f; white-space:nowrap; }
.ai-heading > span { display:flex; align-items:center; gap:4px; padding:4px 7px; font-size:10px; color:#4f8c7c; background:#eaf6f1; border-radius:12px; white-space:nowrap; }
.ai-heading i { width:4px; height:4px; background:#55a48e; border-radius:50%; }
.ai-header-actions { margin-left:auto; display:flex; gap:5px; }
.ai-header-actions .ai-icon-button { background:transparent; font-size:21px; }
.ai-profile { display:flex; align-items:center; gap:6px; margin:12px auto 0; padding:5px 11px; max-width:min(90%,500px); background:#eff3f6; border:0; border-radius:15px; color:#72828d; font-size:11px; cursor:pointer; }
.ai-profile span { white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.ai-main { max-width:730px; width:100%; padding:8px 24px 0; margin:0 auto; }
.ai-main--empty { min-height:calc(100dvh - 380px); display:flex; flex-direction:column; justify-content:center; }
.ai-main--empty .chat-body { display:none; }
.ai-welcome { max-width:580px; width:100%; padding:8px 0 0; margin:auto; }
.ai-welcome-mark { position:relative; width:52px; height:52px; display:grid; place-items:center; color:#208fbd; background:linear-gradient(135deg,#e2f2ff,#d8f4ec); border:1px solid #fff; border-radius:17px; margin-bottom:23px; font-size:31px; box-shadow:0 6px 16px #2f8c9a0a; }
.ai-welcome-mark > span { position:absolute; right:-5px; top:-7px; font-size:22px; color:#54ae9b; }
.ai-hello { margin:0 0 7px; color:#778992; font-size:16px; overflow-wrap:anywhere; }
.ai-welcome h2 { margin:0; font-size:25px; line-height:1.5; font-weight:650; letter-spacing:-.5px; color:#243d48; }
.ai-intro { margin:11px 0 24px; color:#8b9ba3; font-size:13px; line-height:1.9; }
.ai-prompts { display:grid; gap:10px; }
.ai-prompts button { display:flex; align-items:center; gap:12px; width:100%; padding:13px 15px; border:1px solid #e9eef1; border-radius:16px; background:#ffffffdf; box-shadow:0 4px 14px #486e7e03; cursor:pointer; text-align:left; font:inherit; }
.ai-prompts button > .van-icon:first-child { display:grid; place-items:center; flex:none; width:32px; height:32px; color:#5997ae; font-size:19px; background:#f0f7fa; border-radius:10px; }
.ai-prompts button > span { display:flex; flex-direction:column; gap:5px; min-width:0; }
.ai-prompts strong { font-weight:500; font-size:14px; color:#4b616e; }
.ai-prompts small { color:#9aa8af; font-size:11px; }
.ai-prompts button > .van-icon:last-child { margin-left:auto; color:#bdc9cf; font-size:13px; }
.ai-page .chat-body { padding:12px 0 24px; }
.ai-page .bubble { max-width:92%; padding:15px 17px; font-size:14px; line-height:1.9; }
.ai-page .bubble--user { max-width:84%; background:#e3f1fc; color:#30536b; border:1px solid #daebf8; border-radius:20px 20px 5px 20px; }
.ai-page .bubble--ai { max-width:100%; background:#ffffffdb; border:1px solid #e9eff3; box-shadow:0 4px 14px #28526104; border-radius:5px 20px 20px; }
.ai-page .bubble--refusal { background:#fff7ed; border-color:#f8e8d2; color:#986329; }
.ai-page .bubble + .bubble { margin-top:20px; }
.ai-page .citation { white-space:normal; font-size:12px; border-top:1px solid #e7edf0; margin-top:13px; padding-top:12px; color:#83939b; }
.citation summary { cursor:pointer; color:#5f8d9b; font-weight:500; padding:3px 0; }
.citation summary span { float:right; font-size:10px; font-weight:400; color:#9aadb3; }
.citation-excerpts { max-height:260px; overflow-y:auto; margin-top:14px; padding-right:8px; line-height:1.9; }
.ai-page .viewing-bar { padding:8px 0; display:flex; gap:10px; justify-content:space-between; }
.ai-loading { display:flex; gap:8px; align-items:center; justify-content:center; color:#92a2ad; font-size:12px; }
.ai-composer-wrap { position:fixed; left:0; right:0; bottom:calc(var(--app-tabbar-height) + var(--app-tabbar-gap) + 12px + env(safe-area-inset-bottom)); z-index:20; padding:20px 16px 4px; background:linear-gradient(0deg,#f3fbf9 50%,#f3fbf9e8 85%,#f3fbf900); }
.ai-composer { display:flex; align-items:flex-end; gap:5px; max-width:690px; margin:auto; padding:9px 10px; border:1px solid #fff; border-radius:28px; background:white; box-shadow:0 5px 24px #497f9010; }
.ai-composer :deep(.van-field) { flex:1; min-width:0; padding:7px 3px; background:transparent; }
.ai-composer :deep(.van-cell::after) { display:none; }
.ai-composer :deep(.van-field__control) { font-size:14px; line-height:24px; }
.ai-composer :deep(.van-field__control::placeholder) { color:#acb8bc; }
.ai-camera-button { display:grid; place-items:center; flex:none; width:34px; height:38px; padding:0; border:0; border-radius:50%; background:transparent; color:#5f8d9b; cursor:pointer; -webkit-tap-highlight-color:transparent; }
.ai-camera-button svg { width:22px; height:22px; }
.ai-attachment { display:flex; align-items:center; gap:10px; max-width:690px; margin:0 auto 8px; padding:6px 10px; border-radius:14px; background:#eef6fb; }
.ai-attachment img { width:44px; height:44px; border-radius:10px; object-fit:cover; flex:none; }
.ai-attachment span { flex:1; min-width:0; font-size:12px; color:#4b616e; }
.ai-attachment-remove { display:grid; place-items:center; flex:none; width:26px; height:26px; padding:0; border:0; border-radius:50%; background:#dcebf5; color:#4b616e; cursor:pointer; }
.ai-page .bubble-image { display:block; width:min(220px,100%); border-radius:14px; margin-bottom:8px; cursor:zoom-in; }
.ai-page .bubble-image:only-child { margin-bottom:0; }
.ai-mode-button { display:grid; place-items:center; flex:none; width:34px; height:37px; padding:0; border:0; border-radius:50%; background:transparent; color:#7297a3; cursor:pointer; -webkit-tap-highlight-color:transparent; }
.ai-mode-button svg { width:24px; height:24px; }
.ai-hold-button { display:flex; align-items:center; justify-content:center; gap:8px; flex:1; min-width:0; height:38px; padding:0 14px; border:1px solid #e4eef2; border-radius:21px; background:#f6fafc; color:#4b616e; font-size:15px; letter-spacing:1px; cursor:pointer; touch-action:none; -webkit-user-select:none; user-select:none; -webkit-tap-highlight-color:transparent; }
.ai-hold-button svg { width:18px; height:18px; flex:none; }
.ai-hold-button.is-recording { color:#1684e8; background:#e8f4ff; border-color:#cfe6fb; animation:voice-pulse 1.2s ease-out infinite; }
.ai-composer-note.is-listening { color:#1684e8; }
/* 录音浮层：纯视觉，pointer-events 关掉，触摸事件仍由按住条（指针捕获）接收 */
.voice-overlay { position:fixed; inset:0; z-index:60; pointer-events:none; }
.voice-wave { position:fixed; top:56%; left:0; right:0; display:flex; align-items:center; justify-content:center; gap:4px; height:44px; color:#1684e8; }
.voice-overlay.is-cancel .voice-wave { color:#ee0a24; }
.voice-wave i { width:5px; height:8px; border-radius:3px; background:currentColor; animation:voice-wave .9s ease-in-out infinite; }
@keyframes voice-wave {
  0%,100% { height:6px; }
  50% { height:38px; }
}
.voice-hint { position:fixed; top:calc(56% + 58px); left:0; right:0; margin:0; text-align:center; font-size:14px; letter-spacing:.5px; color:#5d6b75; }
.voice-overlay.is-cancel .voice-hint { color:#b3261e; }
.voice-bar { position:fixed; left:16px; right:16px; bottom:calc(var(--app-tabbar-height) + var(--app-tabbar-gap) + 12px + env(safe-area-inset-bottom)); height:52px; border-radius:26px; background:rgba(22,132,232,.92); }
.voice-overlay.is-cancel .voice-bar { background:rgba(238,10,36,.92); }
@keyframes voice-pulse {
  0% { box-shadow:0 0 0 0 rgba(22,132,232,.28); }
  70% { box-shadow:0 0 0 9px rgba(22,132,232,0); }
  100% { box-shadow:0 0 0 0 rgba(22,132,232,0); }
}
.ai-send-button { display:grid; place-items:center; flex:none; width:37px; height:37px; padding:0; border:0; border-radius:50%; background:#08b978; color:white; font-size:23px; cursor:pointer; transition:background-color .18s ease; }
.ai-composer-note { max-width:690px; margin:9px auto 0; text-align:center; font-size:10px; line-height:1.5; color:#9aadae; }
.ai-page button:disabled { opacity:.5; cursor:default; }
.ai-page button:focus-visible { outline:2px solid #1684e8; outline-offset:3px; }
.ai-page .to-bottom { bottom:calc(210px + env(safe-area-inset-bottom)); }
.ai-page .to-top { bottom:calc(260px + env(safe-area-inset-bottom)); }
@media(min-width:1024px) {
  .ai-page { padding-left:var(--app-sidebar-width); padding-bottom:calc(var(--qa-composer-height,104px) + 24px); }
  .ai-header,.ai-composer-wrap { left:var(--app-sidebar-width); }
  .ai-header { padding-top:20px; }
  .ai-composer-wrap { bottom:0; padding-bottom:16px; }
  /* 宽屏下输入条贴底，浮层的色条跟它对齐，并让开侧栏 */
  .voice-bar { left:calc(var(--app-sidebar-width) + 16px); bottom:16px; }
  .ai-main--empty { min-height:calc(100dvh - 300px); }
  .ai-welcome { padding-top:35px; }
  .ai-welcome h2 { font-size:30px; }
  .ai-page .to-bottom { bottom:155px; }
  .ai-page .to-top { bottom:205px; }
}
@media(max-width:360px) { .ai-header { padding-left:12px; padding-right:12px; } .ai-heading { gap:5px; } .ai-heading h1 { font-size:18px; } .ai-main { padding-left:18px; padding-right:18px; } .ai-welcome h2 { font-size:23px; } }
@media(max-height:720px) {
  .ai-page { padding-top:158px; }
  .ai-header { padding-top:8px; }
  .ai-profile { margin-top:8px; }
  .ai-welcome-mark { width:42px; height:42px; font-size:26px; margin-bottom:12px; }
  .ai-hello { font-size:14px; }
  .ai-welcome h2 { font-size:22px; }
  .ai-intro { display:none; }
  .ai-prompts { margin-top:20px; gap:8px; }
  .ai-prompts button { padding:10px 12px; }
  .ai-prompts button > .van-icon:first-child { width:28px; height:28px; }
  .ai-prompts small { display:none; }
}
@media(prefers-reduced-motion:reduce) { .ai-page * { scroll-behavior:auto!important; } .voice-wave i { animation:none; height:20px; } }
</style>

<style scoped>
.ai-send-button svg { width:23px; height:23px; }
.ai-history-popup { border-radius:12px; overflow:hidden; }
.ai-page .ai-send-button:disabled { background:#dcebe5; color:white; opacity:1; cursor:not-allowed; }
.ai-send-button:not(:disabled):hover { background:#009e65; }
.ai-send-button:focus-visible { outline:2px solid #08b978; outline-offset:3px; }
</style>
