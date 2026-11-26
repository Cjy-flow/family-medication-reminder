const pad = (n) => String(n).padStart(2, '0')

export function formatDate(value) {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return String(value)
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

export function formatTime(value) {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '-'
  return `${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function formatDateTime(value) {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return String(value)
  return `${formatDate(date)} ${formatTime(date)}`
}

/** 相对日期描述：今天 / 明天 / 昨天 / 具体日期 */
export function formatDayLabel(value) {
  if (!value) return '-'
  const target = new Date(value)
  if (Number.isNaN(target.getTime())) return String(value)
  const startOf = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
  const diff = Math.round((startOf(target) - startOf(new Date())) / 86400000)
  if (diff === 0) return '今天'
  if (diff === 1) return '明天'
  if (diff === -1) return '昨天'
  return formatDate(target)
}

export function isToday(value) {
  return formatDayLabel(value) === '今天'
}

/*
 * 客户端有效身份只有普通用户（含家属联动账号）与管理员。
 * 历史数据里可能仍残留 DOCTOR 角色代码，界面统一按普通用户展示，不再暴露医生入口。
 */
export const ROLE_LABELS = {
  USER: '普通用户',
  FAMILY: '家属',
  ADMIN: '管理员'
}

export const roleText = (roles) => (roles || []).map((role) => ROLE_LABELS[role] || '普通用户').join('、')

/*
 * 以下常量仅用于兼容历史演示数据与旧记录展示，客户端不再提供医生申请、
 * 审核或工作台入口。新流程中线下医嘱由用户本人在计划录入助手中核对录入。
 */
export const DOCTOR_APPLY_ROLE_LABELS = { DOCTOR: '医生用户' }
export const DOCTOR_APPLY_ROLE_HINTS = {
  DOCTOR: '依据已有医嘱录入计划，并生成用药计划码供患者接收'
}
export const DOCTOR_APPLY_ROLE_VALUES = Object.keys(DOCTOR_APPLY_ROLE_LABELS)

/*
 * 状态码是通用的，文案不是。
 *
 * StatusTag 的通用表里 PENDING 写作"待服药"——那是提醒任务的语境。
 * 医生资质、机构绑定、家庭邀请、医患关系也用 PENDING，直接复用就会出现
 * "资质状态：待服药"这种句子，把一个审核状态说成了吃药动作。
 * 下面几套按业务覆盖文案，颜色仍由状态本身决定。
 */
export const DOCTOR_STATUS_LABELS = {
  NOT_SUBMITTED: '未提交',
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  SUSPENDED: '已暂停',
  LEFT: '已离职'
}

/** 账号状态：ACTIVE 在资质/医嘱里叫"生效中"，对账号必须叫"正常" */
export const ACCOUNT_STATUS_LABELS = {
  ACTIVE: '正常',
  SUSPENDED: '已封禁',
  DISABLED: '已停用',
  CLOSED: '已注销'
}

/** 机构状态：ACTIVE 是"启用"而不是"生效中" */
export const INSTITUTION_STATUS_LABELS = {
  ACTIVE: '已启用',
  INACTIVE: '已停用'
}

export const DOCTOR_BINDING_STATUS_LABELS = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  SUSPENDED: '已暂停',
  ENDED: '已结束'
}

/** 家庭邀请：PENDING 是"等对方确认"，与服药无关 */
export const INVITATION_STATUS_LABELS = {
  PENDING: '待确认',
  ACCEPTED: '已接受',
  REJECTED: '已拒绝',
  REVOKED: '已撤销',
  EXPIRED: '已过期'
}

/** 医患关系申请：PENDING 同样是"待对方确认" */
export const PATIENT_DOCTOR_STATUS_LABELS = {
  PENDING: '待确认',
  ACTIVE: '生效中',
  REJECTED: '已拒绝',
  EXPIRED: '已过期',
  ENDED: '已结束'
}

export const PROFILE_TYPE_LABELS = { SELF: '本人型', DEPENDENT: '被照护型', MIXED: '混合型' }
export const RELATION_LABELS = { SELF: '本人', PARENT: '父母', CHILD: '子女', SPOUSE: '配偶', RELATIVE: '亲属', CAREGIVER: '照护人' }
export const CARE_PERMISSION_LABELS = {
  VIEW_PROFILE: '查看档案',
  VIEW_REMINDERS: '查看提醒',
  ADD_OTC_REMINDER: '添加 OTC 提醒',
  EDIT_PROFILE_INFO: '编辑档案信息',
  EDIT_OWN_REMINDER: '修改本人提醒',
  DELETE_OWN_REMINDER: '删除本人提醒',
  CONFIRM_MEDICATION: '确认服药',
  VIEW_MEDICATION_RECORDS: '查看服药记录',
  MANAGE_EMERGENCY_CONTACT: '管理紧急联系人'
}

/**
 * 按出生日期计算周岁。
 * 只做展示与提示，不参与任何用量判断——用量只能来自医生已审核的医嘱原文。
 */
export function ageText(birthDate) {
  if (!birthDate) return ''
  const birth = new Date(birthDate)
  if (Number.isNaN(birth.getTime())) return ''
  const now = new Date()
  let age = now.getFullYear() - birth.getFullYear()
  const monthDiff = now.getMonth() - birth.getMonth()
  if (monthDiff < 0 || (monthDiff === 0 && now.getDate() < birth.getDate())) age -= 1
  if (age < 0 || age > 150) return ''
  return `${age} 岁`
}
export const recordActionLabels = { TAKEN: '已服用', MISSED: '漏服', SKIPPED: '已跳过', POSTPONED: '已延后', PARTIAL: '部分服用' }

/**
 * 把一组提醒按**服药时间**归并成「时间槽」。
 *
 * 为什么需要：两份或更多用药计划并行时，同一时刻会有多条提醒
 * （08:00 布洛芬 + 08:00 维生素 C）。平铺出来的列表就是好几行只差药名的条目，
 * 扫一眼分不清是"两条不同的计划"还是"同一条重复显示了"，也没法一眼看出
 * 这个时间点到底要吃几种药。归到一个槽里之后，时间只出现一次，
 * 下面各计划一行、各自独立的状态。
 *
 * 槽内按药品名排序，而不是沿用接口顺序：接口对同一时刻的先后没有约定，
 * 顺序若是不稳定的，同一剂药在列表里的位置每天都会变，反而更难认。
 *
 * shared 为 false 时表示这个时间点只有一条提醒——那种情况保持原来的整行样式，
 * 不因为"有可能并行"就把最常见的情况也改掉。
 */
export function groupByTimeSlot(tasks) {
  const slots = new Map()
  ;(tasks || []).forEach((task) => {
    const time = formatTime(task.scheduledAt)
    if (!slots.has(time)) slots.set(time, [])
    slots.get(time).push(task)
  })

  return [...slots.entries()]
    .sort((a, b) => a[0].localeCompare(b[0]))
    .map(([time, items]) => ({
      time,
      shared: items.length > 1,
      items: [...items].sort((a, b) =>
        String(a.medicineName).localeCompare(String(b.medicineName), 'zh-Hans-CN')
      )
    }))
}

/**
 * 服药间隔上限（每 30 天一次）。
 * 服务端校验与界面 stepper 共用同一个值，避免"界面能填、提交被拒"这种不一致。
 */
export const MAX_INTERVAL_DAYS = 30

/**
 * 只要间隔本身的说法：每天 / 隔日 / 每 3 天。
 * 2 天说「隔日」比「每 2 天」顺口，日常处方也都这么写。
 */
export function intervalLabel(intervalDays) {
  const interval = Math.max(1, Math.round(Number(intervalDays) || 1))
  if (interval === 1) return '每天'
  if (interval === 2) return '隔日'
  return `每 ${interval} 天`
}

/**
 * 频次文案：把「服药间隔 + 每个服药日的时间点数」拼成一句人话。
 *
 * 日次数与时间点一一对应，所以次数直接由时间点数量给出，两处不会对不上。
 * 每天的场合用「每日 N 次」（比"每天 N 次"更符合用药说明的写法）。
 */
export function frequencyLabel(intervalDays, timesPerDay) {
  const interval = Math.max(1, Math.round(Number(intervalDays) || 1))
  const times = Math.max(1, Math.round(Number(timesPerDay) || 1))
  if (interval === 1) return `每日 ${times} 次`
  return `${intervalLabel(interval)} ${times} 次`
}

/**
 * 一个周期内共有几个服药日：首日算第 1 个，之后每 interval 天一个。
 * 注意天数按**日历天数**算（那是周期的长度），剂数由它推导——
 * 隔日服药时最后一天通常不是周期的最后一天，两者不能混为一谈。
 */
export function doseDayCount(durationDays, intervalDays) {
  const days = Math.max(0, Math.floor(Number(durationDays) || 0))
  const interval = Math.max(1, Math.round(Number(intervalDays) || 1))
  return days <= 0 ? 0 : Math.floor((days - 1) / interval) + 1
}

/** 把分钟数转成好读的时长文案：45 → 45 分钟、90 → 1 小时 30 分钟、120 → 2 小时 */
export function formatDuration(minutes) {
  const value = Math.max(1, Math.round(Number(minutes) || 0))
  if (value < 60) return `${value} 分钟`
  if (value % 60 === 0) return `${value / 60} 小时`
  return `${Math.floor(value / 60)} 小时 ${value % 60} 分钟`
}
