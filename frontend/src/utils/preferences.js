import { reactive, watch } from 'vue'

const PREFS_KEY = 'medremind_reminder_prefs'
let preferenceOwner = ''
let restoring = false
const preferenceKey = () => `${PREFS_KEY}:${preferenceOwner}`

/**
 * 提醒偏好。
 *
 * 默认值的选择偏保守：凡是会「主动打扰用户」或「写数据」的能力一律默认关闭，
 * 只把纯展示的页内提醒条默认打开——这样任何人第一次进来都能看到提醒长什么样，
 * 但不会在没同意的情况下收到系统通知，也不会被自动改掉服药记录。
 */
const DEFAULTS = {
  /** 页内提醒条：到点在页面内弹出，无权限要求、不写数据 */
  inPage: true,
  /** 浏览器系统通知：需要用户授权，关掉页面就收不到 */
  browser: false,
  /** 提示音：用 WebAudio 合成，不依赖音频文件 */
  sound: false,
  voice: false,
  /** 超时未确认自动记为漏服：会写入不可覆盖的服药记录，默认关闭 */
  autoMissed: false,
  /** 超时多少分钟后算漏服 */
  autoMissedMinutes: 60
}

function readPreferences() {
  try {
    const raw = preferenceOwner ? localStorage.getItem(preferenceKey()) : null
    if (!raw) return { ...DEFAULTS }
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? { ...DEFAULTS, ...parsed } : { ...DEFAULTS }
  } catch (error) {
    // 存储损坏或隐私模式禁用 localStorage 时退回默认值，不影响功能
    return { ...DEFAULTS }
  }
}

export const reminderPrefs = reactive(readPreferences())

export function setPreferenceOwner(userId) {
  const next = userId || ''
  if (next === preferenceOwner) return
  preferenceOwner = next
  restoring = true
  Object.assign(reminderPrefs, readPreferences())
  restoring = false
}

watch(
  reminderPrefs,
  () => {
    if (restoring || !preferenceOwner) return
    try {
      localStorage.setItem(preferenceKey(), JSON.stringify(reminderPrefs))
    } catch (error) {
      // 写入失败只影响下次打开时的记忆，不打断当前会话
    }
  },
  { deep: true, flush: 'sync' }
)

/**
 * 全局开关：VITE_REMINDER_TICKER=false 时整体停用到期扫描。
 * 用于演示时做对照（"没有提醒能力时是什么样"），也方便排查问题。
 */
export const tickerEnabled = import.meta.env.VITE_REMINDER_TICKER !== 'false'

/* ------------------------------ 漏服判定时长 ------------------------------ */

/**
 * 允许范围。下限避免"刚过点就算漏服"，上限 24 小时——再长就等于没有判定了。
 * 上限必须覆盖单次延后的最大值（12 小时），否则最长的延后永远无法使用。
 */
export const MISSED_MINUTES_MIN = 5
export const MISSED_MINUTES_MAX = 24 * 60

/**
 * 漏服判定时长（分钟）。
 *
 * 这是**单一来源**：到期扫描、延后上限、「我的」页文案都读它。
 * 若各处各写一遍 `Math.max(5, ...)`，边界会慢慢漂开，
 * 最后出现"页面上写着 1 小时、实际按 30 分钟判"这种自相矛盾的情况。
 *
 * 语义上它不只是"要不要自动写漏服记录"，而是**这剂药最晚算作按时服用的时点**：
 * 到期扫描据此判断是否已积压，延后也据此设上限。
 */
export function missedWindowMinutes() {
  const raw = Math.round(Number(reminderPrefs.autoMissedMinutes))
  if (!Number.isFinite(raw)) return DEFAULTS.autoMissedMinutes
  return Math.min(MISSED_MINUTES_MAX, Math.max(MISSED_MINUTES_MIN, raw))
}

/* ----------------------------- 浏览器通知能力 ----------------------------- */

export const notificationSupported = () => typeof window !== 'undefined' && 'Notification' in window

/** 当前授权状态：granted / denied / default（未询问）/ unsupported（浏览器不支持） */
export function notificationPermission() {
  if (!notificationSupported()) return 'unsupported'
  return Notification.permission
}

export const notificationPermissionText = {
  granted: '已授权',
  denied: '已被拒绝，需在浏览器地址栏的站点设置里手动允许',
  default: '尚未授权',
  unsupported: '当前浏览器不支持'
}

/**
 * 申请通知授权。
 * 浏览器要求必须由用户手势触发，所以只能在开关点击这类交互里调用，
 * 不能在页面加载时自动弹——那样会被浏览器忽略甚至直接判定为滥用。
 */
export async function requestNotificationPermission() {
  if (!notificationSupported()) return 'unsupported'
  if (Notification.permission === 'granted') return 'granted'
  try {
    return await Notification.requestPermission()
  } catch (error) {
    return 'denied'
  }
}
