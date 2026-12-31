const WEEK = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

/** 「确认服药」窗口：仅本日、且时间点不晚于当前时间 + 120 分钟的剂次可确认 */
const CONFIRM_AHEAD_MINUTES = 120

function pad(n) {
  return n < 10 ? '0' + n : '' + n
}

function todayStr() {
  const d = new Date()
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

/** 后端时间是不带时区的本地 ISO：2026-11-26T08:00 */
function parse(value) {
  if (!value) return null
  const m = String(value).match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})/)
  if (!m) return null
  return {
    date: m[1] + '-' + m[2] + '-' + m[3],
    time: m[4] + ':' + m[5],
    month: Number(m[2]),
    day: Number(m[3]),
    year: Number(m[1]),
    hour: Number(m[4]),
    minute: Number(m[5])
  }
}

function timeText(value) {
  const p = parse(value)
  return p ? p.time : '--:--'
}

function dateText(value) {
  const p = parse(value)
  if (!p) return ''
  const now = new Date()
  const today = todayStr()
  const yesterday = new Date(now.getTime() - 86400000)
  const tomorrow = new Date(now.getTime() + 86400000)
  const y = yesterday.getFullYear() + '-' + pad(yesterday.getMonth() + 1) + '-' + pad(yesterday.getDate())
  const t = tomorrow.getFullYear() + '-' + pad(tomorrow.getMonth() + 1) + '-' + pad(tomorrow.getDate())
  if (p.date === today) return '今天'
  if (p.date === y) return '昨天'
  if (p.date === t) return '明天'
  return p.month + '月' + p.day + '日'
}

/** 可确认 = 本日 且 scheduledAt <= now + aheadMinutes（含等号）；解析失败 fail-closed */
function canConfirmMedication(scheduledAt, aheadMinutes = CONFIRM_AHEAD_MINUTES) {
  const p = parse(scheduledAt)
  if (!p) return false
  if (p.date !== todayStr()) return false
  const at = new Date(p.year, p.month - 1, p.day, p.hour, p.minute).getTime()
  return at <= Date.now() + aheadMinutes * 60000
}

function dateTimeText(value) {
  const p = parse(value)
  if (!p) return ''
  return dateText(value) + ' ' + p.time
}

function weekdayText(value) {
  const p = parse(value)
  if (!p) return ''
  const d = new Date(p.year, p.month - 1, p.day)
  return WEEK[d.getDay()]
}

function greeting() {
  const h = new Date().getHours()
  if (h < 6) return '夜深了'
  if (h < 11) return '早上好'
  if (h < 14) return '中午好'
  if (h < 18) return '下午好'
  return '晚上好'
}

function statusMeta(status) {
  const map = {
    PENDING: { text: '待服药', cls: 'tag--orange' },
    POSTPONED: { text: '已延后', cls: 'tag--orange' },
    COMPLETED: { text: '已服用', cls: 'tag--green' },
    MISSED: { text: '漏服', cls: 'tag--red' },
    SKIPPED: { text: '已跳过', cls: 'tag--gray' },
    CANCELLED: { text: '已取消', cls: 'tag--gray' }
  }
  return map[status] || { text: status || '未知', cls: 'tag--gray' }
}

function recordActionText(action) {
  const map = {
    TAKEN: '已服用',
    PARTIAL: '部分服用',
    MISSED: '漏服',
    SKIPPED: '已跳过',
    POSTPONED: '延后'
  }
  return map[action] || action || '记录'
}

const AUTHORIZATION_LABELS = {
  EDIT_PROFILE_INFO: '编辑档案资料',
  MANAGE_PROFILE_MEDICINES: '管理档案药品',
  EDIT_PLAN_MEDICINE: '编辑计划药品和用量',
  EDIT_PLAN_SCHEDULE: '编辑计划周期和服药时间',
  MANAGE_REMINDER_SETTINGS: '管理提醒方式和预设时间',
  VIEW_PROFILE: '查看档案',
  VIEW_REMINDERS: '查看提醒',
  ADD_OTC_REMINDER: '代录用药计划',
  EDIT_OWN_REMINDER: '调整计划',
  DELETE_OWN_REMINDER: '停止或撤回计划',
  CONFIRM_MEDICATION: '确认服药',
  VIEW_MEDICATION_RECORDS: '查看记录',
  MANAGE_EMERGENCY_CONTACT: '紧急联系人'
}

function authorizationLabels(codes) {
  return (codes || []).map((code) => AUTHORIZATION_LABELS[code] || code)
}

/* ---------------- 档案字段常量（与后端 V39 / ProfileDtos 保持一致） ---------------- */
/** 档案类型只保留本人型与被照护型 */
const PROFILE_TYPE_LABELS = { SELF: '本人型', DEPENDENT: '照护型' }

/** 性别：只有男/女，可空表示未填写 */
const GENDER_OPTIONS = [{ key: 'MALE', label: '男' }, { key: 'FEMALE', label: '女' }]
const GENDER_LABELS = { MALE: '男', FEMALE: '女' }

/** 被照护家属关系（15 项），码值与数据库 CHECK、后端 @Pattern 一致 */
const DEPENDENT_RELATION_OPTIONS = [
  { key: 'FATHER', label: '爸爸' }, { key: 'MOTHER', label: '妈妈' },
  { key: 'HUSBAND', label: '老公' }, { key: 'WIFE', label: '老婆' },
  { key: 'SON', label: '儿子' }, { key: 'DAUGHTER', label: '女儿' },
  { key: 'OLDER_BROTHER', label: '哥哥' }, { key: 'YOUNGER_BROTHER', label: '弟弟' },
  { key: 'OLDER_SISTER', label: '姐姐' }, { key: 'YOUNGER_SISTER', label: '妹妹' },
  { key: 'PATERNAL_GRANDFATHER', label: '爷爷' }, { key: 'PATERNAL_GRANDMOTHER', label: '奶奶' },
  { key: 'MATERNAL_GRANDFATHER', label: '外公' }, { key: 'MATERNAL_GRANDMOTHER', label: '外婆' },
  { key: 'OTHER', label: '其他' }
]
const DEPENDENT_RELATION_LABELS = DEPENDENT_RELATION_OPTIONS.reduce((map, item) => {
  map[item.key] = item.label
  return map
}, {})

module.exports = {
  PROFILE_TYPE_LABELS,
  GENDER_OPTIONS,
  GENDER_LABELS,
  DEPENDENT_RELATION_OPTIONS,
  DEPENDENT_RELATION_LABELS,
  todayStr,
  parse,
  timeText,
  dateText,
  canConfirmMedication,
  dateTimeText,
  weekdayText,
  greeting,
  statusMeta,
  recordActionText,
  authorizationLabels
}
