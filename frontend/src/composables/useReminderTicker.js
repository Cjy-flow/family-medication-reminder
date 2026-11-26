import { systemReminder, speakReminder } from '../utils/reminderChannels'
import { computed, ref } from 'vue'
import { showToast } from 'vant'
import router from '../router'
import { useAuthStore } from '../stores/auth'
import { useReminderStore } from '../stores/reminder'
import { isToday } from '../utils/format'
import { missedWindowMinutes, notificationPermission, reminderPrefs, tickerEnabled } from '../utils/preferences'

/**
 * 用药提醒的「到期扫描」引擎。
 *
 * 背景：本项目后端没有调度器，浏览器也没有 Service Worker，
 * 所以提醒不可能在页面关闭时送达。这里落地的是**页面打开期间**的提醒：
 *
 * 1. 每 TICK_MS 扫一次已加载的提醒任务；
 * 2. 找出「已到点且尚未确认」的任务，当轮出现的新到期任务触发页内提醒条；
 * 3. 可选叠加浏览器系统通知与提示音；
 * 4. 可选把长时间未确认的任务自动记为漏服（会写不可覆盖的服药记录，默认关闭）。
 *
 * 投递能力按「能力探测 + 优雅降级」处理：没有通知授权、浏览器不支持、
 * 甚至 localStorage 不可用，页内提醒条都照常工作。
 *
 * 状态放在模块级，因此全应用共享同一份扫描状态，重复调用 useReminderTicker()
 * 不会产生多个定时器。
 */

/** 扫描周期。20 秒足以覆盖"到点即提醒"的体验，又不会造成明显开销 */
const TICK_MS = 20000

/** 首次扫描时，只有「刚过点这么久」的任务才主动打扰，更早的只进提醒条 */
const FRESH_WINDOW_MS = 5 * 60 * 1000

/**
 * 到期扫描只关心 PENDING 任务。
 *
 * 已延后的原任务（POSTPONED）不参与扫描：延后已经生成了新的 PENDING 任务来承载这一剂药，
 * 若把原任务也算作到期，同一剂药会同时命中「原任务」和「新任务」——
 * 表现为双份通知，开了「超时自动记漏服」还会写出两条漏服记录。
 * 原任务保留 POSTPONED 状态只是留痕，不再是待办。
 */
const SCANNABLE_STATUS = ['PENDING']

/**
 * 扫描用的漏服阈值（毫秒）。
 *
 * 未开启「超时自动记录漏服」时返回 Infinity：那只是不自动**写记录**，
 * 但"什么算按时"的定义依然存在（延后上限按它计算），由 missedWindowMinutes() 提供。
 */
function missedThresholdMs() {
  if (!reminderPrefs.autoMissed) return Infinity
  return missedWindowMinutes() * 60000
}

/** 待处理且已到点的任务，供页内提醒条渲染 */
const dueTasks = ref([])
const running = ref(false)

/** 本次会话已主动打扰过的任务，避免每 20 秒重复弹一次 */
const notifiedIds = new Set()
/** 用户点了「稍后」的任务，本次会话内不再出现在提醒条里 */
const dismissedIds = new Set()
/** 已自动记为漏服的任务，避免重复写入**/
const autoMissedIds = new Set()

let timer = null
let seeded = false
/**
 * 扫描器上一次为哪个档案拉过提醒列表。
 *
 * 用它代替简单的"只试一次"：切换用药档案会清空列表，而切换入口所在的页面
 * 并不都会自己加载提醒（服药日历只取日历接口，不碰提醒列表）。
 * 若只按"试过一次就不再拉"，用户从日历切完档案停在那里，扫描器就永远是空的，
 * 到点提醒再也不会响。这里改成"档案变了就重新拉一次"——
 * 同一个档案仍然只拉一次，不会退化成每 20 秒一次的无效请求。
 */
let loadedProfileId = ''

/**
 * 任务的"生效时间"。
 * 延后产生的新任务用 scheduledAt 承载延后到的目标时间（postponedUntil 会清空），
 * 所以这里统一取 scheduledAt 即可。
 */
function effectiveTime(task) {
  return new Date(task.scheduledAt).getTime()
}

/** 已到点且仍待处理的任务，只取今天的，避免把陈旧数据当成新提醒 */
function collectDue() {
  const reminderStore = useReminderStore()
  const now = Date.now()
  return reminderStore.items
    .filter((task) => SCANNABLE_STATUS.includes(task.status))
    .filter((task) => {
      const at = effectiveTime(task)
      return !Number.isNaN(at) && at <= now && isToday(task.scheduledAt)
    })
    .sort((a, b) => effectiveTime(a) - effectiveTime(b))
}

function refresh() {
  dueTasks.value = collectDue().filter((task) => !dismissedIds.has(task.id))
}

/* ------------------------------- 提醒投递 -------------------------------- */

let audioContext = null

/** 用 WebAudio 合成短提示音，不引入音频文件，避免额外资源与版权问题 */
function playChime() {
  try {
    const Ctx = window.AudioContext || window.webkitAudioContext
    if (!Ctx) return
    audioContext = audioContext || new Ctx()
    if (audioContext.state === 'suspended') audioContext.resume()
    const oscillator = audioContext.createOscillator()
    const gain = audioContext.createGain()
    oscillator.type = 'sine'
    oscillator.frequency.value = 880
    gain.gain.setValueAtTime(0.0001, audioContext.currentTime)
    gain.gain.exponentialRampToValueAtTime(0.22, audioContext.currentTime + 0.02)
    gain.gain.exponentialRampToValueAtTime(0.0001, audioContext.currentTime + 0.45)
    oscillator.connect(gain)
    gain.connect(audioContext.destination)
    oscillator.start()
    oscillator.stop(audioContext.currentTime + 0.5)
  } catch (error) {
    // 浏览器未允许自动播放时静默忽略，不能因为提示音失败而吞掉提醒本身
  }
}

function pushSystemNotification(tasks) {
  tasks.forEach(task => { systemReminder(task).catch(() => {}) })
}

/** 主动打扰：页内提示 +（可选）提示音与系统通知 */
function announce(tasks) {
  if (!tasks.length) return
  if (reminderPrefs.sound) playChime()
  if (reminderPrefs.voice) speakReminder()
  if (reminderPrefs.browser && notificationPermission() === 'granted') pushSystemNotification(tasks)
  if (reminderPrefs.inPage) {
    showToast({
      message: tasks.length === 1 ? `该服药了：${tasks[0].medicineName}` : `${tasks.length} 条用药提醒已到时间`,
      position: 'bottom'
    })
  }
}

/**
 * 超时未确认自动记为漏服。
 * 走的是与手动「标记漏服」完全相同的接口，因此服务端校验、留痕和服药记录都一致。
 */
async function autoRecordMissed(due, now) {
  const threshold = missedThresholdMs()
  if (threshold === Infinity) return
  const minutes = Math.round(threshold / 60000)
  const stale = due.filter((task) => !autoMissedIds.has(task.id) && now - effectiveTime(task) > threshold)
  if (!stale.length) return

  // 先登记再发请求：请求失败也不重试，避免每轮都重复产生记录
  stale.forEach((task) => autoMissedIds.add(task.id))

  const reminderStore = useReminderStore()
  try {
    await reminderStore.actMany(
      stale.map((task) => ({
        id: task.id,
        payload: { action: 'MISSED', note: `超过 ${minutes} 分钟未确认，由到期扫描自动记录` }
      }))
    )
    // 已判定为漏服的任务不能继续留在提醒条上：
    // 否则页面上会同时出现「该服药了」和「已记录漏服」两种互相矛盾的说法
    stale.forEach((task) => dismissedIds.add(task.id))
    refresh()
    showToast({ message: `已自动记录 ${stale.length} 条漏服`, position: 'bottom' })
  } catch (error) {
    // 失败静默：下一轮不会重复写入，用户仍可手动标记
  }
}

/* --------------------------------- 扫描 ---------------------------------- */

function scan() {
  const due = collectDue()
  const now = Date.now()

  if (!seeded) {
    seeded = true
    // 首轮把"早就在等着"的任务标记为已打扰：打开应用时不该被当天积压的提醒刷屏，
    // 它们仍会出现在提醒条里，只是不再逐条弹提示。刚过点的不算积压，照常提醒。
    due.forEach((task) => {
      if (now - effectiveTime(task) > FRESH_WINDOW_MS) notifiedIds.add(task.id)
    })
  }

  const threshold = missedThresholdMs()
  const fresh = due.filter(
    (task) =>
      !notifiedIds.has(task.id) &&
      !dismissedIds.has(task.id) &&
      // 已经超过漏服阈值的任务不再打扰：它会被直接记为漏服，
      // 这时再弹「该服药了」与事实不符
      now - effectiveTime(task) <= threshold
  )
  fresh.forEach((task) => notifiedIds.add(task.id))

  dueTasks.value = due.filter((task) => !dismissedIds.has(task.id))

  if (fresh.length) announce(fresh)
  if (reminderPrefs.autoMissed) autoRecordMissed(due, now)
}

async function tick() {
  const auth = useAuthStore()
  if (!auth.loggedIn) return
  const reminderStore = useReminderStore()
  try {
    // 列表为空、且还没为当前档案拉过，才补拉一次：
    // 同一个档案下"用户确实没有提醒"不会被每 20 秒重复请求；
    // 换了档案则必须重新拉，否则切到新档案后到点提醒不会响。
    const profileId = auth.profileId || ''
    if (!reminderStore.items.length && loadedProfileId !== profileId) {
      loadedProfileId = profileId
      await reminderStore.load()
    }
    scan()
  } catch (error) {
    // 扫描失败不打断用户操作，等下一轮
  }
}

function start() {
  if (!tickerEnabled || running.value) return
  running.value = true
  seeded = false
  loadedProfileId = ''
  notifiedIds.clear()
  dismissedIds.clear()
  autoMissedIds.clear()
  tick()
  timer = window.setInterval(tick, TICK_MS)
}

function stop() {
  if (timer) window.clearInterval(timer)
  timer = null
  running.value = false
  dueTasks.value = []
}

/* ------------------------------- 对外接口 -------------------------------- */

/** 用户在提醒条上直接确认或延后；处理完就移出提醒条 */
async function act(task, payload) {
  const reminderStore = useReminderStore()
  await reminderStore.act(task.id, payload)
  dismissedIds.add(task.id)
  refresh()
}

/** 「稍后」：本次会话内不再弹出，但任务本身仍是待服药状态 */
function dismiss(task) {
  dismissedIds.add(task.id)
  notifiedIds.add(task.id)
  refresh()
}

/**
 * 试用：不写任何数据，直接演示一次"页内提醒 + 系统通知 + 提示音"。
 * 答辩时需要现场看到效果，而等到真实时间点不现实。
 */
function preview() {
  const sample = {
    id: `preview-${Date.now()}`,
    preview: true,
    medicineName: '示例药品（试用，不写入任何数据）',
    dosageText: '一次一片，饭后服',
    frequencyText: '每日 3 次',
    sourceLabel: '提醒试用',
    scheduledAt: new Date().toISOString(),
    status: 'PENDING'
  }
  announce([sample])
  dueTasks.value = [sample, ...dueTasks.value]
}

const tickerSummary = computed(() =>
  dueTasks.value.length ? `${dueTasks.value.length} 条提醒已到时间` : ''
)

export function useReminderTicker() {
  return { dueTasks, running, tickerSummary, start, stop, scan, act, dismiss, preview }
}

export { TICK_MS }
