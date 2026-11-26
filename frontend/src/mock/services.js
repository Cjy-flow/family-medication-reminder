/**
 * 演示服务层：后端未连接或接口尚未实现时，按照 docs/api-contract.md 的返回结构
 * 提供虚构数据的读写实现。所有写操作只影响内存中的演示数据，刷新页面即恢复。
 */
import { demoRuntime } from './runtime'
import {
  aiConversations, alarmActionLabels, alarms, at, auditLogs, demoAccounts, doctorProfiles, doctorReviews, familyInvitations,
  familyRelations, institutions, localDay, medicationRecords, medicines, nextId, patientDoctorRelations,
  prescriptions, profiles, reminders, specialMedicineRequests
} from './dataset'
import {
  DOCTOR_APPLY_ROLE_LABELS,
  DOCTOR_APPLY_ROLE_VALUES,
  MAX_INTERVAL_DAYS,
  frequencyLabel
} from '../utils/format'
import { getStoredProfileId, getToken } from '../utils/session'

const nowIso = () => new Date().toISOString()

/** 演示令牌格式：demo-token-<accountId>，用于刷新页面后恢复演示身份 */
const DEMO_TOKEN_PREFIX = 'demo-token-'

export function currentUser() {
  const token = getToken()
  const accountId = token.startsWith(DEMO_TOKEN_PREFIX) ? token.slice(DEMO_TOKEN_PREFIX.length) : ''
  const account = demoAccounts.find((item) => item.id === accountId)
  if (!account) throw new Error('演示会话无效，请重新登录')
  if (demoRuntime.session.user?.id === accountId) return demoRuntime.session.user
  const user = {
    id: account.id,
    username: account.username,
    displayName: account.displayName,
    roles: [...account.roles],
    avatar: account.avatar || '',
    gender: account.gender || 'UNSPECIFIED'
  }
  demoRuntime.session.user = user
  return user
}

/**
 * 找到当前会话对应的演示账号（要改数据时用，只读场景不必）。
 *
 * 先按 id 匹配：走演示登录时 user.id 就是演示账号的 id，精确命中。
 *
 * id 找不到就按用户名再找一次——演示账号在真后端下也能登录（库里有这 3 个账号），
 * 这时 user.id 是后端的 UUID，和演示数据集里的 'u-patient' 这类 id 不是一套主键。
 * 少了这层兜底，改了昵称点保存会得到"演示数据里找不到当前账号"：
 * 用户以为自己的操作错了，实际只是两个数据集的主键对不上。
 * 用户名是 request.js 判断"当前是不是演示账号"的唯一依据，这里用同一条依据才不会自相矛盾。
 */
function currentAccount(user = currentUser()) {
  const byId = demoAccounts.find((item) => item.id === user.id)
  if (byId) return byId
  const username = String(user.username || '').toLowerCase()
  if (!username) return null
  return demoAccounts.find((item) => item.username.toLowerCase() === username) || null
}

function currentDoctor(user = currentUser()) {
  return doctorProfiles.find((doctor) => doctor.userId === user.id) || null
}

/**
 * 资质审核通过后，把角色真正发给账号。
 *
 * 只改 doctor_profiles.status 是不够的：路由守卫和医嘱审核都按账号 roles 判断，
 * 那样用户会看到「已通过审核」，却仍然进不了医生工作台、也审不了医嘱。
 *
 * 只加不删——被驳回时本来就没有授予过角色；已持有的角色属于历史授权，
 * 不在这次申请的处理范围内。
 */
function grantDoctorRole(userId, role) {
  const account = demoAccounts.find((item) => item.id === userId)
  if (!account || account.roles.includes(role)) return
  account.roles.push(role)
  if (demoRuntime.session.user?.id === account.id) {
    demoRuntime.session.user.roles = [...account.roles]
  }
}

/** 当前账号可访问的用药档案：本人 / 被照护 / 有效医患关系 */
export function accessibleProfiles(user = currentUser()) {
  const doctor = currentDoctor(user)
  const managed = doctor?.status === 'APPROVED'
    ? patientDoctorRelations.filter((r) => r.doctorId === doctor.id && r.status === 'ACTIVE').map((r) => r.profileId) : []
  const related = familyRelations.filter((r) => r.relatedUserId === user.id && r.status === 'ACTIVE'
    && (r.authorizations || []).length && (!r.expiresAt || new Date(r.expiresAt) > new Date())).map((r) => r.profileId)
  const mine = profiles.filter((p) => p.status === 'ACTIVE' && (p.ownerUserId === user.id || p.primaryContactUserId === user.id
    || related.includes(p.id) || managed.includes(p.id)))
  if (mine.length) return mine
  return [ensureDemoProfile(user)]
}

/**
 * 演示数据兜底：真实后端注册的账号在演示数据里没有任何档案，
 * 若直接返回空列表，提醒、医嘱、问答等页面会因为缺少档案上下文而不可用。
 * 这里为该账号补一个属于它自己的"本人档案"（只挂在它自己名下，不会串到其他档案的数据）。
 */
function ensureDemoProfile(user) {
  const created = {
    id: nextId('p'),
    profileType: 'SELF',
    displayName: `${user.displayName}·演示档案`,
    birthDate: null,
    ownerUserId: user.id,
    primaryContactUserId: null,
    emergencyContactName: null,
    emergencyContactPhoneMasked: null,
    creationReason: '演示数据：账号在演示数据中没有档案时自动创建，用于走通用药提醒与问答流程',
    status: 'ACTIVE'
  }
  profiles.push(created)
  return created
}

function requireProfile(profileId) {
  const profile = profiles.find((p) => p.id === profileId)
  if (!profile || !accessibleProfiles().some((item) => item.id === profileId)) throw new Error('用药档案不存在或无权访问')
  return profile
}

function requireDemoPermission(profileId, permission) {
  const user = currentUser()
  const profile = requireProfile(profileId)
  if (profile.ownerUserId === user.id || profile.primaryContactUserId === user.id) return
  const doctor = currentDoctor(user)
  if (permission.startsWith('VIEW_') && doctor?.status === 'APPROVED'
    && patientDoctorRelations.some((r) => r.profileId === profileId && r.doctorId === doctor.id && r.status === 'ACTIVE')) return
  const allowed = familyRelations.some((r) => r.profileId === profileId && r.relatedUserId === user.id && r.status === 'ACTIVE'
    && (!r.expiresAt || new Date(r.expiresAt) > new Date()) && (r.authorizations || []).includes(permission))
  if (!allowed) throw new Error('未获得该操作的照护授权')
}

/**
 * 演示层同样遵守权限边界：只允许访问当前账号被授权的档案。
 * 传入了未授权的档案 id 或 localStorage 里残留的旧 id 时，一律忽略并回退到首个可访问档案；
 * 没有任何可访问档案时返回空字符串，调用方据此返回空列表，避免串到别人的数据。
 */
function resolveProfileId(requested) {
  const allowed = accessibleProfiles().map((profile) => profile.id)
  if (requested) {
    if (!allowed.includes(requested)) throw new Error('用药档案不存在或无权访问')
    return requested
  }
  const stored = getStoredProfileId()
  if (stored && allowed.includes(stored)) return stored
  return allowed[0] || ''
}

/* ---------------------------------- 认证 ---------------------------------- */

function issueSession(account) {
  const user = {
    id: account.id,
    username: account.username,
    displayName: account.displayName,
    roles: [...account.roles],
    avatar: account.avatar || '',
    gender: account.gender || 'UNSPECIFIED',
    // 演示层也要带这个标记：管理员在演示后台重置密码后，被重置的账号同样要被拦住改密
    mustChangePassword: Boolean(account.mustChangePassword)
  }
  demoRuntime.session.user = user
  const firstProfile = accessibleProfiles(user)[0]
  return {
    accessToken: `demo-token-${account.id}`,
    tokenType: 'Bearer',
    expiresIn: 7200,
    userId: user.id,
    username: user.username,
    displayName: user.displayName,
    roles: user.roles,
    currentProfileId: firstProfile ? firstProfile.id : '',
    avatar: user.avatar,
    gender: user.gender,
    mustChangePassword: user.mustChangePassword
  }
}

/**
 * 演示登录：校验顺序与措辞都对齐真后端 AuthService.login（先账号、后密码）。
 * 两边文案若漂开，演示模式和连真后端时看到的提示就会不一致，
 * 排查时反而更迷惑，所以这里保持同款措辞。
 */
export function demoLogin(payload = {}) {
  const account = demoAccounts.find((item) => item.username === payload.username)
  if (!account) throw new Error('账号不存在，请检查用户名是否正确（演示模式仅支持登录页列出的演示账号）')
  if (account.password !== payload.password) throw new Error('密码错误，请重新输入')
  return issueSession(account)
}

export function demoRegister(payload = {}) {
  if (demoAccounts.some((item) => item.username === payload.username)) throw new Error('用户名已存在')
  const account = {
    id: nextId('u'),
    username: payload.username,
    password: payload.password,
    displayName: payload.displayName || payload.username,
    roles: ['USER']
  }
  demoAccounts.push(account)
  return issueSession(account)
}

export function demoLogout() {
  demoRuntime.session.user = null
  return null
}

export function demoMe() {
  const user = currentUser()
  return {
    id: user.id,
    username: user.username,
    displayName: user.displayName,
    roles: [...user.roles],
    currentProfileId: getStoredProfileId() || accessibleProfiles(user)[0]?.id || '',
    avatar: user.avatar || '',
    gender: user.gender || 'UNSPECIFIED',
    mustChangePassword: Boolean(user.mustChangePassword)
  }
}

/**
 * 演示模式下的「账号」资料修改（头像/昵称/用户名/性别）。
 *
 * 名字必须和文件下方那个 demoUpdateProfile(profileId, payload) 区分开——
 * 那个改的是"用药档案"（患者资料），这里改的是登录账号本身，两者不是一回事。
 * 校验顺序与措辞对齐真后端 AuthService.updateProfile：先看昵称，再看用户名格式与查重。
 */
export function demoUpdateAccount(payload = {}) {
  const user = currentUser()
  const account = currentAccount(user)
  if (!account) throw new Error('演示数据里找不到当前账号')

  const displayName = String(payload.displayName || '').trim()
  const username = String(payload.username || '').trim()
  if (!displayName) throw new Error('昵称不能为空')
  if (!/^[A-Za-z0-9_]{4,64}$/.test(username)) throw new Error('用户名须为4至64位字母、数字或下划线')
  if (
    username.toLowerCase() !== account.username.toLowerCase() &&
    demoAccounts.some((item) => item.username.toLowerCase() === username.toLowerCase())
  ) {
    throw new Error('该用户名已被占用，换一个试试')
  }

  account.displayName = displayName
  account.username = username
  if (payload.gender) account.gender = payload.gender
  if (payload.avatar !== undefined) account.avatar = payload.avatar || ''

  const updated = {
    id: account.id,
    username,
    displayName,
    roles: [...account.roles],
    avatar: account.avatar || '',
    gender: account.gender || 'UNSPECIFIED'
  }
  demoRuntime.session.user = updated
  return {
    ...updated,
    currentProfileId: getStoredProfileId() || accessibleProfiles(updated)[0]?.id || ''
  }
}

/**
 * 演示模式下的头像上传。
 *
 * 后端不可用时没有地方存文件，所以这里收的是前端已经压缩好的 data URL，
 * 直接记在演示账号上——效果和真实上传一致（页面立刻换图），
 * 区别是它只活在当前标签页里，刷新就回到演示数据集里的原图。
 * 这一点由页面顶部的演示数据提示来说明，不做额外解释。
 */
export function demoUploadAvatar(payload = {}) {
  const user = currentUser()
  const account = currentAccount(user)
  if (!account) throw new Error('演示数据里找不到当前账号')
  if (!payload.avatar) throw new Error('图片读取失败，请换一张试试')

  account.avatar = payload.avatar
  demoRuntime.session.user = { ...user, avatar: account.avatar }
  return demoMe()
}

/** 演示模式下的改密：同样先验当前密码，再校验新密码 */
export function demoChangePassword(payload = {}) {
  const user = currentUser()
  const account = currentAccount(user)
  if (!account) throw new Error('演示数据里找不到当前账号')
  if (account.password !== payload.currentPassword) throw new Error('当前密码不正确')
  if (!payload.newPassword || payload.newPassword.length < 8) throw new Error('密码长度须为8至72位')
  if (payload.currentPassword === payload.newPassword) throw new Error('新密码不能与当前密码相同')
  account.password = payload.newPassword
  // 本人改完密，管理员代设的初始密码就作废了——真后端在同一条 UPDATE 里清掉这个标记
  account.mustChangePassword = false
  if (demoRuntime.session.user) demoRuntime.session.user.mustChangePassword = false
  return null
}

export const demoHealth = () => ({ status: 'UP', service: 'medremind-backend-demo' })

export function demoSwitchProfile(payload = {}) {
  const user = currentUser()
  const target = accessibleProfiles(user).find((profile) => profile.id === payload.profileId)
  if (!target) throw new Error('无权切换到该用药档案')
  return { profileId: target.id, profileType: target.profileType, displayName: target.displayName }
}

/* -------------------------------- 用药档案 -------------------------------- */

export function demoListProfiles() {
  const user = currentUser()
  return accessibleProfiles(user).map((profile) => ({
    ...profile,
    isOwner: profile.ownerUserId === user.id,
    relationLabel: profile.ownerUserId === user.id ? '本人档案' : '被授权档案',
    // 前端据 editableFields 决定是否显示编辑入口；真正的权限校验在 demoUpdateProfile 里再执行一次
    editableFields: profileEditScope(profile, user)
  }))
}

export function demoCreateProfile(payload = {}) {
  const user = currentUser()
  if (!payload.displayName) throw new Error('请填写档案名称')
  if (!payload.creationReason) throw new Error('请填写创建原因，供审计留痕')
  const profile = {
    id: nextId('p'),
    profileType: payload.profileType || 'SELF',
    displayName: payload.displayName,
    birthDate: payload.birthDate || null,
    ownerUserId: payload.profileType === 'SELF' ? user.id : null,
    primaryContactUserId: user.id,
    emergencyContactName: payload.emergencyContactName || null,
    emergencyContactPhoneMasked: payload.emergencyContactPhoneMasked || null,
    creationReason: payload.creationReason,
    status: 'ACTIVE'
  }
  profiles.push(profile)
  return profile
}

/* ------------------------------ 档案编辑权限 ------------------------------ */

const PROFILE_FIELD_LABELS = {
  displayName: '档案名称',
  birthDate: '出生日期',
  emergencyContactName: '紧急联系人',
  emergencyContactPhoneMasked: '联系方式'
}

const OWNER_EDITABLE_FIELDS = ['displayName', 'birthDate', 'emergencyContactName', 'emergencyContactPhoneMasked']

/**
 * 当前账号对该档案可修改的字段，空数组表示无权限。
 * 依据开题报告的三角色：普通用户、家属（照护授权）、管理员。
 * - 账号本人：ownerUserId 命中；
 * - 主要联系人 / 监护人：primaryContactUserId 命中（代建的被照护档案）；
 * - 其他家属：有效家庭关系 + 明确授予 EDIT_PROFILE_INFO；
 * - 管理员（审计/处置需要）不能修改患者身份信息。
 */
export function profileEditScope(profile, user = currentUser()) {
  if (!profile || !user) return []
  if (profile.ownerUserId === user.id || profile.primaryContactUserId === user.id) return [...OWNER_EDITABLE_FIELDS]

  const relation = familyRelations.find(
    (item) => item.profileId === profile.id && item.relatedUserId === user.id && item.status === 'ACTIVE'
  )
  if (relation && (relation.authorizations || []).includes('EDIT_PROFILE_INFO')) return [...OWNER_EDITABLE_FIELDS]

  return []
}

/**
 * 修改用药档案。
 * 逐字段比对，只更新真正发生变化的字段，并把「谁、什么时候、哪一项从什么改成什么」写入审计——
 * 出生日期是提醒时的年龄提示依据，变更必须可追溯。
 */
export function demoUpdateProfile(profileId, payload = {}) {
  const user = currentUser()
  const profile = requireProfile(profileId)
  const allowed = profileEditScope(profile, user)
  if (!allowed.length) throw new Error('你没有修改该档案的权限')

  const changes = []
  allowed.forEach((field) => {
    if (!(field in payload)) return
    const raw = payload[field]
    const next = typeof raw === 'string' ? raw.trim() || null : raw ?? null
    if (field === 'displayName' && !next) throw new Error('档案名称不能为空')
    const before = profile[field] ?? null
    if (String(before ?? '') === String(next ?? '')) return
    profile[field] = next
    changes.push(`${PROFILE_FIELD_LABELS[field]}：${before ?? '未填写'} → ${next ?? '未填写'}`)
  })

  if (!changes.length) return { ...profile, changed: false, changes: [] }

  profile.updatedAt = nowIso()
  profile.updatedBy = user.displayName
  pushAudit({
    action: 'PROFILE_UPDATE',
    targetType: '用药档案',
    targetName: `${profile.displayName}（${profile.id}）`,
    detail: changes.join('；')
  })
  return { ...profile, changed: true, changes }
}

/* --------------------------------- 药品 ---------------------------------- */

export function demoListMedicines(params = {}) {
  const keyword = (params.keyword || '').trim()
  return medicines
    .filter((item) => item.status === 'PUBLISHED')
    .filter((item) => !params.categoryType || item.categoryType === params.categoryType)
    .filter((item) => !keyword || item.displayName.includes(keyword) || item.genericName.includes(keyword))
    .map((item) => ({ ...item }))
}

export function demoGetMedicine(id) {
  const medicine = medicines.find((item) => item.id === id)
  if (!medicine) throw new Error('药品不存在或未发布')
  return { ...medicine }
}

/* ------------------------------ 提醒与服药记录 ----------------------------- */

/** 今天是哪一天（本地日期） */
const todayText = () => localDay(new Date())

/**
 * 把"相对今天的第几天"换算成 YYYY-MM-DD。
 * 取当天中午再格式化，避免夏令时切换导致日期整体偏移一天。
 */
const dateOfOffset = (dayOffset) => localDay(at(12, 0, dayOffset))

/** 取 HH:MM（本地时间），用于审计与变更说明文案 */
const timeText = (value) => {
  const date = new Date(value)
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`
}

/** 把 YYYY-MM-DD 换算成相对今天的自然日偏移：今天 0、昨天 -1、明天 1 */
function dayOffsetOf(dateText) {
  const target = new Date(`${dateText}T00:00:00`)
  if (Number.isNaN(target.getTime())) return 0
  const todayStart = new Date()
  todayStart.setHours(0, 0, 0, 0)
  return Math.round((target.getTime() - todayStart.getTime()) / 86400000)
}

/**
 * 长期提醒（持续天数填 0）一次生成多少天。
 * 真实系统由调度器按滚动窗口生成任务，这里用固定窗口模拟，避免一次性生成无限多任务。
 */
const LONG_TERM_WINDOW_DAYS = 7

/**
 * 一条提醒最多延后几次。
 * 延后只是把服用推迟一会儿，不能变成无限拖延——到上限就必须明确处理（服药或记漏服）。
 */
export const MAX_POSTPONE_TIMES = 2

/** 单次延后的分钟数上限（12 小时）。再长就已经不是"延后"而是换了时间点 */
const MAX_POSTPONE_MINUTES = 12 * 60

/**
 * 漏服判定时长的边界兜底，与前端 utils/preferences.js 的允许范围保持一致。
 * 判定时长属于用户偏好（存于本机）并随请求带上，这里只做边界夹取，
 * 避免传入离谱数值把延后上限撑开。
 */
const MIN_MISSED_MINUTES = 5
const MAX_MISSED_MINUTES = 24 * 60

/**
 * 一剂药的「任务谱系」：从最早的原始任务到当前承载它的任务，按顺序返回。
 *
 * 延后不是原地改时间，而是"原任务置为 POSTPONED + 生成一条新任务"，
 * 新任务用 sourceTaskId 指回原任务。所以一剂药就是一条 sourceTaskId 链。
 *
 * 必须先沿 sourceTaskId 回到根、再从根向下收集全部后继。
 * 只向上回溯不够：被延后过的原任务自身看不到后继，
 * 延后次数会算少，用户还能从那条「已延后」的记录上继续延后，绕过次数上限。
 *
 * 延后次数的统计、窗口起点的确定、取消延后，都建立在同一个谱系概念上，
 * 所以集中在这里算一次——三处各写一遍容易出现"有的地方按根算、有的地方按当前任务算"。
 */
function lineageOf(task) {
  if (!task) return []

  let root = task
  const upTrail = new Set([root.id])
  while (root.sourceTaskId) {
    const parent = reminders.find((item) => item.id === root.sourceTaskId)
    if (!parent || upTrail.has(parent.id)) break // 防御脏数据构成的环
    upTrail.add(parent.id)
    root = parent
  }

  // 这里必须用独立的 collected 集合：若复用上一步的 upTrail，
  // 起点任务会被当成"已收集"而跳过，谱系少一个节点，延后次数就会算少。
  const lineage = [root]
  const collected = new Set([root.id])
  for (let index = 0; index < lineage.length; index += 1) {
    reminders
      .filter((item) => item.sourceTaskId === lineage[index].id)
      .forEach((child) => {
        if (collected.has(child.id)) return
        collected.add(child.id)
        lineage.push(child)
      })
  }
  return lineage
}

/**
 * 这一剂药一共被延后过几次。
 *
 * 已作废（CANCELLED）的延后不计入：取消延后就是把那次延后撤回，
 * 若还占着额度，用户取消后就再也延后不了了。
 */
export function postponeCountOf(task) {
  const lineage = lineageOf(task)
  return lineage.slice(1).filter((item) => item.status !== 'CANCELLED').length
}

/**
 * 这一剂药的原定服药时间。
 *
 * 取谱系根的时间——注意是**原定时间**，不是当前任务的 scheduledAt。
 * 延后会用新任务承载新的时间，如果按当前任务的 scheduledAt 起算窗口，
 * 每延后一次窗口就往后重置一次，等于可以无限拖延，漏服判定也就失效了。
 */
export function doseOriginAt(task) {
  return lineageOf(task)[0]?.scheduledAt || null
}

/**
 * 「取消延后」的可用性。
 *
 * 只有"这一剂药确实处于延后状态、且延后的目标时间还没到"时才可撤销。
 * 一旦目标时间到了，撤销就等于把这一剂直接变成一笔过期欠账——
 * 那时正确做法是重新安排时间（再延后一次），而不是假装没延后过。
 *
 * 从谱系判断而不是只看当前任务：列表里「已延后」的那条和延后后的新任务
 * 是同一剂药，从任何一条点进来都应该得到同一个答案。
 *
 * 返回 targetAt 为 null 表示"这一剂没处于延后状态"，此时前端不必显示任何相关说明。
 */
function cancelPostponeInfoOf(task) {
  // 已作废的延后不算数：取消延后之后这一剂就回到"没有被延后过"的状态，
  // 不能再显示"已到延后时间"这种说明——那条延后已经被用户撤回了。
  const lineage = lineageOf(task).filter((item) => item.status !== 'CANCELLED')
  if (lineage.length < 2) return { targetAt: null, allowed: false, reason: null }

  // 谱系里尚未确认的待服药任务，才是这一剂当前的时间载体
  const carried = lineage.filter((item) => item.status === 'PENDING')
  if (!carried.length) return { targetAt: null, allowed: false, reason: null }

  const current = carried[carried.length - 1]
  const targetAt = current.scheduledAt
  if (Date.now() >= new Date(targetAt).getTime()) {
    return {
      targetAt,
      allowed: false,
      reason: `已到延后时间（${timeText(targetAt)}），不能再取消延后，请重新安排时间。`
    }
  }
  return { targetAt, allowed: true, reason: null }
}

export function demoListReminders(params = {}) {
  const profileId = resolveProfileId(params.profileId)
  if (!profileId) return []
  requireDemoPermission(profileId, 'VIEW_REMINDERS')
  // 待办提醒只包含今天及以后的任务。演示数据回填的历史任务仅用于日历与服药记录，
  // 否则提醒页会被三周历史淹没，首页"待服药"计数也会把过去算进去。
  const startOfToday = new Date()
  startOfToday.setHours(0, 0, 0, 0)

  // 计划周期长度按"该计划所有未取消任务的起止日期"推导，随任务一起下发。
  // 不在前端自己数（前端拿到的只有今天及以后的任务，算出来会偏短）。
  const spanByPlan = new Map()
  reminders.forEach((task) => {
    if (task.profileId !== profileId || task.status === 'CANCELLED' || !task.planId) return
    const date = localDay(task.scheduledAt)
    const span = spanByPlan.get(task.planId) || { first: date, last: date }
    if (date < span.first) span.first = date
    if (date > span.last) span.last = date
    spanByPlan.set(task.planId, span)
  })

  return reminders
    .filter((task) => task.profileId === profileId)
    .filter((task) => new Date(task.scheduledAt).getTime() >= startOfToday.getTime())
    // 被取消的提醒不再需要用户处理，默认不返回。
    // 记录仍保留在数据里且取消动作已写入审计日志，可追溯性不受影响，
    // 但让它们留在提醒列表里只会变成"缩短周期后多出一堆已取消条目"的噪音。
    .filter((task) => task.status !== 'CANCELLED')
    .filter((task) => !params.status || task.status === params.status)
    // 已删除计划的残留记录排到当天最后：它们是历史，不能和当前待办混在一起，
    // 但也不能藏起来——已服用/已跳过是既成事实，今天确实发生过
    .sort((a, b) => {
      const deletedDiff = (deletedPlans.has(a.planId) ? 1 : 0) - (deletedPlans.has(b.planId) ? 1 : 0)
      return deletedDiff || new Date(a.scheduledAt) - new Date(b.scheduledAt)
    })
    .map((task) => {
      const postponedTimes = postponeCountOf(task)
      const span = spanByPlan.get(task.planId)
      const cancel = cancelPostponeInfoOf(task)
      return {
        ...task,
        profileName: profiles.find((p) => p.id === task.profileId)?.displayName || '-',
        // 延后策略由服务端决定，前端只展示剩余次数，避免两边各写一套规则
        postponeCount: postponedTimes,
        postponeRemaining: Math.max(0, MAX_POSTPONE_TIMES - postponedTimes),
        // 这一剂药的原定时间，供前端计算"最晚可延后到什么时候"（漏服判定窗口的起点）
        doseOriginAt: doseOriginAt(task),
        // 取消延后的可用性与原因同样由服务端判定，前端只按结果展示。
        // targetAt 为 null 表示这一剂没处于延后状态，界面不必显示相关内容。
        postponeTargetAt: cancel.targetAt,
        cancelPostponeAllowed: cancel.allowed,
        cancelPostponeReason: cancel.reason,
        // 计划配置优先取任务自带的：隔日服药时最后一天不是周期的最后一天，
        // 用任务日期反推会把周期算短。旧数据没有这两个字段时再退回反推值。
        planStartDate: task.startDate || span?.first || null,
        planDurationDays: task.durationDays || (span ? dayOffsetOf(span.last) - dayOffsetOf(span.first) + 1 : null),
        planIntervalDays: task.intervalDays || 1,
        // 所属计划是否已被删除：前端据此把残留记录与当前待办区分开
        planDeletedAt: planDeletedAt(task.planId)
      }
    })
}

/* -------------------------------- 服药日历 -------------------------------- */

/** 日历只统计这些状态：CANCELLED（被计划调整取消）不算服药周期的一部分 */
const CALENDAR_STATUS = ['COMPLETED', 'MISSED', 'SKIPPED', 'PENDING', 'POSTPONED']

/**
 * 日历上区分用药计划的取色。
 *
 * 颜色只由计划在**该档案全部计划**中的固定序号决定，不按"本月出现的计划"临时编号——
 * 否则翻到 10 月时顺序一变，同一个药的标记颜色跟着变，用户会以为看错了药。
 * 超过 8 条计划时循环取色，这是展示上限而非数据上限。
 *
 * 刻意避开状态色（--ok #12b981 / --danger #ef4444 / --brand #1684e8 / 延后 #a855f7）：
 * 环与芯是同心圆，两者颜色若完全相同，那条计划的点看上去就是一颗纯色圆点，
 * 环与芯要表达的两个信息就都丢了。
 */
const PLAN_COLORS = ['#2563eb', '#f59e0b', '#0f9d76', '#9333ea', '#dc2626', '#0891b2', '#db2777', '#65a30d']

/**
 * 同一条计划当天有多个时间点时，用哪个状态代表这个计划当天的标记。
 * 取"最需要注意"的那个：还没吃 > 已延后 > 漏服 > 已服用 > 跳过。
 */
const DAY_STATUS_PRIORITY = { PENDING: 5, POSTPONED: 4, MISSED: 3, COMPLETED: 2, SKIPPED: 1 }

/**
 * 服药日历：按天汇总「计划服用几次 / 实际服用几次」。
 *
 * 依从率只统计已有明确结果的次数：已服用 ÷（已服用 + 漏服）。
 * - 「跳过」不计入：那是"本来就不该发生"的时间点，算作失败会误伤依从性；
 * - 「待服药」不计入：还没有结果。
 * 完全没有结果时返回 null，而不是 0——0% 会被误读成"一次都没吃"。
 */
export function demoReminderCalendar(params = {}) {
  const profileId = resolveProfileId(params.profileId)
  if (profileId) requireDemoPermission(profileId, 'VIEW_REMINDERS')
  const month = String(params.month || '').slice(0, 7)

  // 该档案有提醒记录的月份范围。
  // 前端用它来限定"上一月 / 下一月"的可点范围——只允许翻到当前月是不够的：
  // 「持续天数」最长 365 天，计划可能延伸到未来月份，那些任务必须也能翻到。
  const profileTasks = profileId
    ? reminders.filter((task) => task.profileId === profileId && CALENDAR_STATUS.includes(task.status))
    : []
  const months = profileTasks.map((task) => localDay(task.scheduledAt).slice(0, 7)).sort()
  const range = months.length ? { firstMonth: months[0], lastMonth: months[months.length - 1] } : null

  /*
   * 计划配色表。
   *
   * 排序依据是"该计划最早的服药日期"，取的是**全部**记录而不是本月记录，
   * 这样同一条计划在任何月份、任何一次请求里拿到的颜色都一样。
   * 按本月计划临时编号的话，翻月就会换色。
   */
  const planIds = [...new Set(profileTasks.map((task) => task.planId).filter(Boolean))]
  const firstDateOf = new Map()
  profileTasks.forEach((task) => {
    if (!task.planId) return
    const date = localDay(task.scheduledAt)
    const known = firstDateOf.get(task.planId)
    if (!known || date < known) firstDateOf.set(task.planId, date)
  })
  planIds.sort(
    (a, b) => String(firstDateOf.get(a) || '').localeCompare(String(firstDateOf.get(b) || '')) || String(a).localeCompare(String(b))
  )
  const planColor = (planId) => PLAN_COLORS[Math.max(0, planIds.indexOf(planId)) % PLAN_COLORS.length]

  const summary = { expected: 0, taken: 0, missed: 0, skipped: 0, pending: 0, activeDays: 0, rate: null }
  if (!profileId || !/^\d{4}-\d{2}$/.test(month)) return { month, days: [], plans: [], range, summary }

  const [year, monthNumber] = month.split('-').map(Number)
  const dayCount = new Date(year, monthNumber, 0).getDate()

  /*
   * 过去日期上过了漏服判定窗口还没确认的剂次，日历按漏服统计。
   *
   * 库里它仍是 PENDING（当天还能补记、到期扫描据此决定要不要写记录），
   * 但日历是回头看依从性的地方：几天前的时间点写成「待服药」，
   * 漏服次数和依从率都会少算。今天的剂次不动——本日内仍有机会补记。
   */
  const missedMinutes = Math.min(1440, Math.max(5, Math.round(Number(params.missedMinutes) || 60)))
  const now = new Date()
  const today = localDay(now.toISOString())
  const statusOf = (task) => {
    if (!['PENDING', 'POSTPONED'].includes(task.status)) return task.status
    const at = new Date(task.scheduledAt)
    if (Number.isNaN(at.getTime()) || localDay(task.scheduledAt) >= today) return task.status
    return now.getTime() - at.getTime() > missedMinutes * 60000 ? 'MISSED' : task.status
  }

  const monthTasks = profileTasks
    .filter((task) => localDay(task.scheduledAt).startsWith(month))
    .map((task) => {
      const status = statusOf(task)
      return status === task.status ? task : { ...task, status }
    })

  const days = []
  for (let dayNumber = 1; dayNumber <= dayCount; dayNumber += 1) {
    const date = `${month}-${String(dayNumber).padStart(2, '0')}`
    const tasks = monthTasks
      .filter((task) => localDay(task.scheduledAt) === date)
      .sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
    if (!tasks.length) continue

    const countOf = (status) => tasks.filter((task) => task.status === status).length
    const taken = countOf('COMPLETED')
    const missed = countOf('MISSED')
    const skipped = countOf('SKIPPED')
    const pending = countOf('PENDING') + countOf('POSTPONED')

    /*
     * 当天每个用药计划一个标记，而不是每一剂药一个标记。
     *
     * 三份计划并行时，按"每剂一点"画要在格子塞进 6 个点，挤成一团而且分不清谁是谁；
     * 按计划归并后最多只有"几个计划"那么多个点。环色表示计划、芯色表示
     * 该计划当天的汇总状态，两个信息各占一个视觉通道，不互相挤掉。
     */
    const marksByPlan = new Map()
    tasks.forEach((task) => {
      const mark = marksByPlan.get(task.planId) || {
        planId: task.planId,
        color: planColor(task.planId),
        status: task.status,
        doses: 0,
        taken: 0
      }
      mark.doses += 1
      if (task.status === 'COMPLETED') mark.taken += 1
      if ((DAY_STATUS_PRIORITY[task.status] || 0) > (DAY_STATUS_PRIORITY[mark.status] || 0)) {
        mark.status = task.status
      }
      marksByPlan.set(task.planId, mark)
    })

    days.push({
      date,
      dayNumber,
      // 应服次数不含"跳过"：那些时间点本来就不需要服用
      expected: tasks.length - skipped,
      taken,
      missed,
      skipped,
      pending,
      // 格子取色优先级：还有待服用 > 有漏服 > 已服用 > 仅跳过
      status: pending ? 'PENDING' : missed ? 'MISSED' : taken ? 'COMPLETED' : 'SKIPPED',
      planMarks: [...marksByPlan.values()],
      items: tasks.map((task) => ({
        id: task.id,
        // planId 供前端按计划筛选当日明细；没有它就没法回答"这个点属于哪个计划"
        planId: task.planId,
        scheduledAt: task.scheduledAt,
        medicineName: task.medicineName,
        dosageText: task.dosageText,
        status: task.status
      }))
    })
  }

  const sumOf = (key) => days.reduce((total, item) => total + item[key], 0)
  const taken = sumOf('taken')
  const missed = sumOf('missed')
  const settled = taken + missed

  /*
   * 本月涉及的用药计划。
   *
   * 日历是最容易看出"周期不对"的地方（一眼能看到覆盖到哪一天），所以把计划级的周期
   * 一并返回并支持就地调整，否则用户看到周期错了还得退回提醒列表逐条翻找。
   * canEdit 由服务端判定：前端若自己判断权限，就会和详情页形成两套规则。
   */
  const plans = [...new Set(monthTasks.map((task) => task.planId).filter(Boolean))]
    .map((planId) => {
      const group = reminders.filter((task) => task.planId === planId && task.status !== 'CANCELLED')
      if (!group.length) return null
      const dates = group.map((task) => localDay(task.scheduledAt)).sort()
      const blocked = planEditBlockReason(group)
      return {
        planId,
        medicineName: group[0].medicineName,
        sourceLabel: group[0].sourceLabel,
        // 与日历标记同源：前端图例与卡片上的色点直接用它，避免两处各挑一次颜色而对不上
        color: planColor(planId),
        // 频次把服药间隔说清楚，否则「共 30 天」看不出是每天还是隔日
        frequencyText: group[0].frequencyText,
        intervalDays: group[0].intervalDays || 1,
        startDate: group[0].startDate || dates[0],
        durationDays:
          group[0].durationDays || dayOffsetOf(dates[dates.length - 1]) - dayOffsetOf(dates[0]) + 1,
        // 服药时间与单次说明随计划下发：日历上也要能直接改"每天几点吃"，
        // 否则用户得先想到"要跳到某一条提醒里才能改计划"
        times: [...new Set(group.map((task) => timeText(task.scheduledAt)))].sort(),
        dosageText: group[0].dosageText,
        medicineId: group[0].medicineId,
        // 与日历标记同一套判定：过去日期的过期剂次已算漏服，不能再计数成"待服"
        pendingCount: group.filter((task) => ['PENDING', 'POSTPONED'].includes(statusOf(task))).length,
        // 已删除的计划是历史：日历上仍能看到它留下的记录，但不能再"管理"
        deleted: deletedPlans.has(planId),
        canEdit: !blocked,
        blockReason: blocked
      }
    })
    .filter(Boolean)
    .sort((a, b) => String(a.startDate).localeCompare(String(b.startDate)))

  return {
    month,
    days,
    plans,
    range,
    summary: {
      expected: sumOf('expected'),
      taken,
      missed,
      skipped: sumOf('skipped'),
      pending: sumOf('pending'),
      activeDays: days.length,
      rate: settled ? Math.round((taken / settled) * 1000) / 10 : null
    }
  }
}

/** 日期文案（YYYY-MM-DD → 9 月 23 日），错误信息里要让人一眼看懂是哪一段 */
const dayText = (date) => `${Number(String(date).slice(5, 7))} 月 ${Number(String(date).slice(8, 10))} 日`

/**
 * 一条计划当前仍覆盖的服药日期区间；不再构成冲突时返回 null。
 *
 * 两种情况不算冲突：
 * - 计划已删除：它只是历史记录，日历上还能看到，但不再是"在用的计划"；
 * - 最后一天已经过去：疗程结束了。同一个药吃完一个疗程、过段时间再开一个，
 *   是正常用法，挡掉它反而会逼用户去改历史计划。
 */
function activePlanSpan(planId) {
  if (deletedPlans.has(planId)) return null
  const group = reminders.filter((task) => task.planId === planId && task.status !== 'CANCELLED')
  if (!group.length) return null
  const dates = group.map((task) => localDay(task.scheduledAt)).sort()
  if (dayOffsetOf(dates[dates.length - 1]) < 0) return null
  return {
    first: dates[0],
    last: dates[dates.length - 1],
    medicineName: group[0].medicineName,
    frequencyText: group[0].frequencyText,
    times: [...new Set(group.map((task) => timeText(task.scheduledAt)))].sort()
  }
}

/**
 * 找出现在「同一档案 + 同一药品 + 服药日期区间重叠」的计划。
 *
 * 这条约束拦的是**重复用药**，不是"提醒重复"：两条计划并行意味着同一时刻
 * 要吃两次同一个药。同一种药需要一天服多次时，正确做法是在一条计划里加时间点，
 * 而不是建两条计划——那正是这个判断要挡住的用法。
 *
 * 只挡区间重叠：前后两个不重叠的疗程是合法的，按"药品维度一票否决"会误伤。
 */
function findPlanConflict({ profileId, medicineId, firstOffset, lastOffset }) {
  const planIds = [
    ...new Set(
      reminders
        .filter((task) => task.profileId === profileId && task.medicineId === medicineId)
        .map((task) => task.planId)
    )
  ]
  for (const planId of planIds) {
    const span = activePlanSpan(planId)
    if (!span) continue
    if (firstOffset <= dayOffsetOf(span.last) && lastOffset >= dayOffsetOf(span.first)) {
      return { planId, ...span }
    }
  }
  return null
}

/**
 * 构造冲突错误。
 *
 * 带 code 而不是让前端去匹配文案：提示要靠文字读懂，改一个字判断就会失效，
 * 而这类"要不要额外就地提示"的分支一旦静默失效，表现就是用户被拦住却看不到该怎么改。
 *
 * 文案刻意压短：它经由一个约 2 秒的 toast 展示，写长了读不完，
 * 反而比简单一句"不能创建"更糟——完整的操作指引放在表单里的常驻提示中。
 */
function planConflictError(conflict) {
  const error = new Error(
    `同一药品在同一时间段只能有一条计划：该档案已有「${conflict.medicineName}」` +
      `（${conflict.frequencyText}，${dayText(conflict.first)} 至 ${dayText(conflict.last)}）。`
  )
  error.code = 'PLAN_CONFLICT'
  error.conflict = conflict
  return error
}

export function demoCreateOtcReminder(payload = {}) {
  const user = currentUser()
  const profile = requireProfile(payload.profileId)
  const medicine = medicines.find((item) => item.id === payload.medicineId)
  if (!medicine) throw new Error('请选择需要提醒的药品')
  const times = (payload.times || []).filter(Boolean)
  if (!times.length) throw new Error('请至少设置一个服药时间')

  // 低风险告警：普通用户输入特殊药品时立即阻止并留痕
  if (medicine.isSpecial && !(user.roles || []).includes('ADMIN')) {
    alarms.push({
      id: nextId('al'),
      alarmType: 'SPECIAL_MEDICINE_SELF_INPUT_BLOCKED',
      alarmTypeLabel: '普通用户输入特殊药品被阻止',
      riskLevel: 'LOW',
      triggerUserName: user.displayName,
      targetProfileName: profile.displayName,
      targetMedicineName: medicine.displayName,
      requestSummary: '普通用户尝试为特殊管理药品创建提醒，前端已阻止提交',
      status: 'PENDING',
      restrictionActive: false,
      triggeredAt: nowIso(),
      actions: []
    })
    throw new Error('该药品属于特殊管理药品，普通用户不能直接创建提醒，已记录提示告警')
  }

  requireDemoPermission(profile.id, 'ADD_OTC_REMINDER')

  const planId = nextId('pl')
  const sourceType = profile.ownerUserId === user.id ? 'SELF_OTC' : 'GUARDIAN_OTC'
  const sourceLabel = sourceType === 'SELF_OTC' ? '本人添加的 OTC 提醒' : `监护人${user.displayName}添加的 OTC 提醒`
  // 创建时刻。首日早于这个时刻的时间点，提醒本身还不存在就已经过点了。
  const createdAt = Date.now()

  // 开始日期与持续天数决定要生成哪些天的任务。
  // 这两个字段以前被完全忽略（只生成"今天"一条），用户填了 7 天周期却在日历上看不到后续几天。
  const startDate = /^\d{4}-\d{2}-\d{2}$/.test(String(payload.startDate || '')) ? String(payload.startDate) : todayText()
  const durationDays = Math.max(0, Math.floor(Number(payload.durationDays) || 0))
  const spanDays = durationDays > 0 ? durationDays : LONG_TERM_WINDOW_DAYS
  // 服药间隔：1 = 每天，2 = 隔日，3 = 每 3 天……周期长度始终按日历天数记
  const intervalDays = Math.min(MAX_INTERVAL_DAYS, Math.max(1, Math.round(Number(payload.intervalDays) || 1)))
  // 频次文案由间隔与时间点数推导，不取客户端传来的值：两处各写一份必然会对不上
  const frequencyText = frequencyLabel(intervalDays, times.length)
  // 开始日期不能早于今天：往过去补提醒没有意义，这里兜底从今天开始
  const startOffset = Math.max(0, dayOffsetOf(startDate))

  /*
   * 同一档案同一药品，在同一时间段内只能有一条计划。
   *
   * 放在这里而不是函数开头：要先算出这次真正会生成任务的日期区间才能比。
   * 区间末点按"实际有任务的最后一天"算（周期的第 0、N、2N…… 天），
   * 隔日或每 3 天服药时，周期最后一天并不一定有任务。
   */
  const lastOffset = startOffset + Math.floor((spanDays - 1) / intervalDays) * intervalDays
  const conflict = findPlanConflict({
    profileId: profile.id,
    medicineId: medicine.id,
    firstOffset: startOffset,
    lastOffset
  })
  if (conflict) throw planConflictError(conflict)

  const created = []
  for (let index = 0; index < spanDays; index += 1) {
    // 服药间隔：只在周期的第 0、N、2N…… 天生成任务。
    // 「隔日服一次」「每 3 天一次」在真实处方里很常见，而"持续天数"始终是日历天数——
    // 两者必须分开表达，否则"共 30 天、隔日"会被算成 30 剂。
    if (index % intervalDays !== 0) continue
    times.forEach((time) => {
      const [hour, minute] = String(time).split(':').map(Number)
      const scheduledAt = at(
        Number.isFinite(hour) ? hour : 8,
        Number.isFinite(minute) ? minute : 0,
        startOffset + index
      )
      const task = {
        id: nextId('rt'),
        planId,
        profileId: profile.id,
        medicineId: medicine.id,
        medicineName: medicine.displayName,
        dosageText: payload.dosageText || '按本人填写说明',
        frequencyText,
        sourceType,
        createdBy: user.id,
        sourceLabel,
        /*
         * 计划自身的配置随任务一起存下来。
         * 周期长度不能靠任务日期反推：隔日服药时最后一天不是周期的最后一天，
         * 反推出来会比实际短；服药间隔更是完全反推不出来。
         */
        startDate,
        durationDays: durationDays > 0 ? durationDays : null,
        intervalDays,
        scheduledAt,
        // 首日已过点的记为「跳过」而不是「待服药」：
        // 「漏服」表示"该吃没吃"，而这里是"这条提醒本来就不该发生"——两者语义不同，
        // 混用会让人误以为患者漏吃药。次日及以后的同一时间点不受影响，仍是待服药。
        status: new Date(scheduledAt).getTime() <= createdAt ? 'SKIPPED' : 'PENDING',
        postponedUntil: null
      }
      reminders.push(task)
      created.push(task)
    })
  }

  // 自动跳过同样要进入不可覆盖的服药记录，否则那个时间点在记录里是一片空白，
  // 事后无法回答"为什么 08:00 没有服药记录"。
  created
    .filter((task) => task.status === 'SKIPPED')
    .forEach((task) => {
      medicationRecords.push({
        id: nextId('mr'),
        reminderTaskId: task.id,
        profileId: task.profileId,
        medicineName: task.medicineName,
        action: 'SKIPPED',
        actorName: user.displayName,
        actorRole: (user.roles || ['USER'])[0],
        actualAt: nowIso(),
        note: '创建提醒时该服药时间已过，系统自动记为跳过（不计入漏服）'
      })
    })

  return { planId, tasks: created }
}

/**
 * 已删除的计划（planId → 删除时间）。
 *
 * 演示层里"计划"是由任务隐式表达的，没有独立的表；但删除是**计划级**的动作，
 * 若把标记逐条打在任务上，"这个计划被删了吗"就得靠"扫它所有任务"来回答——
 * 语义绕，而且和"周期调整取消了几条"混在一起后根本分不清。
 * 单独记一份，对应真实库里的 medication_plans.deleted_at。
 *
 * 为什么必须记住：删除是软删除，已服用/已跳过/已延后的既成事实会留下来。
 * 不记住的话，这些残留会和新建计划的待办长得一模一样，
 * 用户分不清"这是我刚建的提醒"还是"某个已经删掉的计划的旧记录"。
 */
const deletedPlans = new Map()

/** 计划是否已被删除；删除时间用于展示与审计 */
export const planDeletedAt = (planId) => deletedPlans.get(planId) || null

/**
 * 校验「当前用户能否调整这个计划」，返回不可调整的原因（可调整时返回 null）。
 *
 * 提醒详情页与服药日历都提供"调整用药周期"，两处必须共用同一套规则：
 * 各写一份的话，只要有一处放宽，就会变成绕过权限的入口。
 */
function planEditBlockReason(group, actionLabel = '调整用药周期') {
  const user = currentUser()
  const profile = requireProfile(group[0].profileId)
  // 已删除的计划属于历史，不再接受任何计划级改动（重复删除也一并挡在这里）
  if (deletedPlans.has(group[0].planId)) return '该用药计划已删除，不能再修改'
  try {
    requireDemoPermission(profile.id, actionLabel.includes('删除') ? 'DELETE_OWN_REMINDER' : 'EDIT_OWN_REMINDER')
  } catch (error) { return error.message }
  if (profile.ownerUserId !== user.id && profile.primaryContactUserId !== user.id && group[0].createdBy !== user.id) {
    return '只能修改或删除本人创建的提醒'
  }
  if (!['SELF_OTC', 'GUARDIAN_OTC'].includes(group[0].sourceType)) {
    return '来自医嘱的提醒不能直接修改，请由医生改版医嘱'
  }
  return null
}

/**
 * 修改提醒计划：服药时间与单次说明。
 *
 * 关键边界（对应「记录不可覆盖」原则）：
 * - 只影响**尚未确认**的待服药任务；已确认或已产生服药记录的任务是既成事实，一律不动。
 *   保护的是"已经发生的事"，不是"配置"——所以计划可以改，事实不能改。
 * - 减少次数时把多余任务置为 CANCELLED，不物理删除。
 * - 药品本身不能改：换药属于另一条提醒，需要重新创建。
 * - 来自医嘱或证明复核的提醒不能自行修改，必须由医生改版医嘱。
 */
export function demoUpdateReminderPlan(planId, payload = {}) {
  const group = reminders.filter((item) => item.planId === planId)
  if (!group.length) throw new Error('提醒计划不存在')

  const blocked = planEditBlockReason(group, '修改提醒计划')
  if (blocked) throw new Error(blocked)

  const times = [...new Set((payload.times || []).filter(Boolean).map(String))]
  if (!times.length) throw new Error('请至少设置一个服药时间')

  const pending = group
    .filter((item) => item.status === 'PENDING')
    .sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
  if (!pending.length) throw new Error('该计划下的提醒都已处理，不能修改')

  const timeOf = (value) => new Date(value).toTimeString().slice(0, 5)
  const atOnDay = (dateText, time) => {
    const [hour, minute] = String(time).split(':').map(Number)
    return at(Number.isFinite(hour) ? hour : 8, Number.isFinite(minute) ? minute : 0, dayOffsetOf(dateText))
  }
  // 用 Set 去重：计划每天重复，同一处改动会在每一天各出现一次，
  // 直接 join 会得到一串重复描述，也会撑爆审计日志的 detail 字段。
  const changes = new Set()

  if ('dosageText' in payload) {
    const next = String(payload.dosageText || '').trim() || '按本人填写说明'
    if (next !== pending[0].dosageText) changes.add(`用法用量：${pending[0].dosageText} → ${next}`)
    pending.forEach((item) => { item.dosageText = next })
  }

  // 计划是"每天同一组时间点"，必须按天分别映射。
  // 若把整段计划的待办任务拉平成一个列表逐个对位，后续日期的任务会被当成多余时间点全部取消掉。
  //
  // 对位时用"该日全部未取消的任务"而不是只取待服药：
  // 已跳过 / 已漏服 / 已服用同样是计划里的一个时间点，它们占着位置但不参与改写。
  // 如果把这些排除在外，剩余时段会整体前移，改一次计划就会给首日凭空补出一条已经超时的待服药任务。
  const byDay = new Map()
  group
    .filter((item) => item.status !== 'CANCELLED')
    .forEach((item) => {
      const date = localDay(item.scheduledAt)
      if (!byDay.has(date)) byDay.set(date, [])
      byDay.get(date).push(item)
    })

  byDay.forEach((dayTasks, date) => {
    const ordered = [...dayTasks].sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
    const template = ordered[0]

    ordered.forEach((item, index) => {
      // 既成事实一律不动：已经产生服药记录的任务不能被改写，也不能被取消
      if (item.status !== 'PENDING') return
      if (index < times.length) {
        const nextAt = atOnDay(date, times[index])
        if (item.scheduledAt !== nextAt) changes.add(`服药时间 ${index + 1}：${timeOf(item.scheduledAt)} → ${times[index]}`)
        item.scheduledAt = nextAt
        item.postponedUntil = null
      } else {
        item.status = 'CANCELLED'
        changes.add(`取消多余的服药时间（原 ${timeOf(item.scheduledAt)}）`)
      }
    })

    // 计划增加了时间点：补在每一天，保持"每天同一组时间点"。
    // 该时间点若已经过点则记为「跳过」——与创建时同一套规则，
    // 否则改一次计划就会冒出一条一出生就已经超时的待服药任务。
    for (let index = ordered.length; index < times.length; index += 1) {
      const scheduledAt = atOnDay(date, times[index])
      reminders.push({
        id: nextId('rt'),
        planId,
        profileId: template.profileId,
        medicineId: template.medicineId,
        medicineName: template.medicineName,
        dosageText: template.dosageText,
        frequencyText: `每日 ${times.length} 次`,
        sourceType: template.sourceType,
        sourceLabel: template.sourceLabel,
        scheduledAt,
        status: new Date(scheduledAt).getTime() <= Date.now() ? 'SKIPPED' : 'PENDING',
        postponedUntil: null
      })
      changes.add(`新增服药时间：${times[index]}`)
    }
  })

  // 这里只改每天的服药时间点，间隔保持不变，所以频次文案要按计划原有的间隔重算：
  // 写死成「每日 N 次」的话，隔日计划一改时间就会被改口成每天服用。
  const frequencyText = frequencyLabel(group[0].intervalDays || 1, times.length)
  reminders
    .filter((item) => item.planId === planId && item.status === 'PENDING')
    .forEach((item) => { item.frequencyText = frequencyText })

  if (!changes.size) return { planId, changed: false, changes: [] }

  pushAudit({
    action: 'REMINDER_PLAN_UPDATE',
    targetType: '用药提醒',
    targetName: `${pending[0].medicineName}（计划 ${planId}）`,
    detail: [...changes].join('；')
  })
  return { planId, changed: true, changes: [...changes] }
}

/**
 * 修改计划里的药品：用于"选错药"这种录入错误。
 *
 * 药品确实是计划的配置项，但它比其他配置敏感得多——患者据此拿药，所以：
 * - 只能改成药品目录里**已发布**的 OTC 药品，不能借这个入口绕开特殊药品管控；
 * - 只对自行添加的 OTC 计划开放，医嘱来源的计划必须由医生改版医嘱；
 * - 作用于计划内**所有**任务：药品是"这个计划是什么药"，改一半会让同一个计划
 *   前后是两种药，比不改更糟；
 * - 历史服药记录保留原药名不动——那是追加式事实记录，封装的是"当时登记的是什么"，
 *   覆盖它就等于篡改留痕。变更本身写入审计日志，新旧药名都可追溯。
 */
export function demoUpdateReminderPlanMedicine(planId, payload = {}) {
  const group = reminders.filter((item) => item.planId === planId)
  if (!group.length) throw new Error('提醒计划不存在')

  const blocked = planEditBlockReason(group, '修改药品')
  if (blocked) throw new Error(blocked)

  const medicine = medicines.find((item) => item.id === payload.medicineId)
  if (!medicine) throw new Error('请选择需要提醒的药品')
  if (medicine.status !== 'PUBLISHED') throw new Error('该药品尚未发布，不能用于提醒')
  if (medicine.isSpecial) throw new Error('特殊管理药品不能通过修改计划加入，请走医嘱流程')

  const before = group[0].medicineName
  if (before === medicine.displayName) return { planId, changed: false, medicineName: before, previousName: before }

  group.forEach((item) => {
    item.medicineId = medicine.id
    item.medicineName = medicine.displayName
  })

  pushAudit({
    action: 'REMINDER_PLAN_MEDICINE_UPDATE',
    targetType: '用药提醒',
    targetName: `${medicine.displayName}（计划 ${planId}）`,
    detail: `药品由「${before}」更正为「${medicine.displayName}」；历史服药记录保留原药名`
  })

  return { planId, changed: true, medicineName: medicine.displayName, previousName: before }
}

/**
 * 删除用药计划：把计划内尚未确认的提醒整体作废。
 *
 * 是「取消」而不是物理删除——已经产生的服药记录与延后链都要留着，
 * 否则"为什么某天少了一条记录"事后再也回答不了。
 * 已确认 / 漏服 / 跳过的属于既成事实，保留并如实回报条数，
 * 免得用户以为删干净了，其实记录里还在。
 */
export function demoDeleteReminderPlan(planId) {
  const group = reminders.filter((item) => item.planId === planId)
  if (!group.length) throw new Error('提醒计划不存在')

  const blocked = planEditBlockReason(group, '删除计划')
  if (blocked) throw new Error(blocked)

  const template = group[0]
  // 先登记删除，再动任务：登录之外任何路径都能据此把这一计划识别为"历史"
  deletedPlans.set(planId, nowIso())

  let cancelled = 0
  const keptFacts = []
  group.forEach((item) => {
    if (item.status === 'PENDING' || item.status === 'POSTPONED') {
      // POSTPONED 的原任务本身不是待办，但它承载的那一剂药随计划一起取消，
      // 否则留着一条"已延后"会让人以为这一剂还等着处理
      item.status = 'CANCELLED'
      item.postponedUntil = null
      cancelled += 1
    } else if (item.status !== 'CANCELLED') {
      keptFacts.push(`${localDay(item.scheduledAt)} ${timeText(item.scheduledAt)}`)
    }
  })

  pushAudit({
    action: 'REMINDER_PLAN_DELETE',
    targetType: '用药提醒',
    targetName: `${template.medicineName}（计划 ${planId}）`,
    detail: `删除计划，作废 ${cancelled} 条待服药提醒${
      keptFacts.length ? `；保留 ${keptFacts.length} 条已处理的记录` : ''
    }`
  })

  return { planId, deleted: true, medicineName: template.medicineName, cancelled, keptFacts }
}

/**
 * 调整用药周期：改的是「这个计划持续多少天」与「隔几天服一次」。
 *
 * 与 demoUpdateReminderPlan 的分工：那个改的是**每天的时间点**，这个改的是**周期与间隔**。
 * 用于"实际要吃 12 天、创建时误填了 7 天""其实是隔日服、却按每天建了"这类情况——
 * 不必删了重建，重建会丢掉已经产生的服药记录与延后链。
 *
 * 边界与其它计划变更一致，都遵守「记录不可覆盖」：
 * - 周期延长 / 间隔变小：为新增的服药日补出各时间点的提醒；已经过点的记为跳过（与创建时同一规则）
 * - 周期缩短 / 间隔变大：落在新服药日之外的**待服药**提醒置为 CANCELLED，不物理删除；
 *   已经确认 / 漏服 / 跳过的是既成事实，保留不动并如实回报，
 *   否则用户会以为"已经删掉了"，而记录里其实还在。
 */
export function demoUpdateReminderPlanCycle(planId, payload = {}) {
  const group = reminders.filter((item) => item.planId === planId)
  if (!group.length) throw new Error('提醒计划不存在')

  const blocked = planEditBlockReason(group)
  if (blocked) throw new Error(blocked)

  const durationDays = Math.round(Number(payload.durationDays))
  if (!Number.isFinite(durationDays) || durationDays < 1 || durationDays > 365) {
    throw new Error('持续天数需要在 1 ~ 365 天之间')
  }
  const clampInterval = (value) => Math.min(MAX_INTERVAL_DAYS, Math.max(1, Math.round(Number(value) || 1)))
  // 不传间隔表示"只改周期长度"，沿用计划原有的间隔
  const intervalDays =
    payload.intervalDays === undefined || payload.intervalDays === null
      ? clampInterval(group[0].intervalDays || 1)
      : clampInterval(payload.intervalDays)

  const active = group.filter((item) => item.status !== 'CANCELLED')
  if (!active.length) throw new Error('该计划已没有有效提醒，无法调整周期')

  const template = active[0]
  const dates = active.map((item) => localDay(item.scheduledAt)).sort()
  // 起点优先取计划自己记录的：隔日服药时最后一天不是周期最后一天，
  // 用任务日期反推会把周期算短。旧数据没有该字段时退回最早任务日期。
  const startDate = template.startDate || dates[0]
  const startOffset = dayOffsetOf(startDate)
  const endOffset = startOffset + durationDays - 1
  const beforeDays = template.durationDays || dayOffsetOf(dates[dates.length - 1]) - startOffset + 1
  const beforeInterval = clampInterval(template.intervalDays || 1)
  // 每个服药日的时间点取该计划出现过的所有时刻，避免用某一天推断时漏掉
  const times = [...new Set(active.map((item) => timeText(item.scheduledAt)))].sort()
  const frequencyText = frequencyLabel(intervalDays, times.length)

  // ① 缩短周期：超出新结束日的待服药任务取消，既成事实保留
  let cancelled = 0
  const keptFacts = []
  active
    .filter((item) => dayOffsetOf(localDay(item.scheduledAt)) > endOffset)
    .forEach((item) => {
      if (item.status === 'PENDING') {
        item.status = 'CANCELLED'
        cancelled += 1
      } else {
        keptFacts.push(`${localDay(item.scheduledAt)} ${timeText(item.scheduledAt)}`)
      }
    })

  // ② 按新的周期与间隔重算服药日：每一天要么是服药日、要么不是
  let added = 0
  let restored = 0
  for (let offset = startOffset; offset <= endOffset; offset += 1) {
    const date = dateOfOffset(offset)
    // 首日永远是服药日，之后每 intervalDays 天一次
    const onDoseDay = (offset - startOffset) % intervalDays === 0
    times.forEach((time) => {
      const matched = active.filter(
        (item) =>
          item.status !== 'CANCELLED' && localDay(item.scheduledAt) === date && timeText(item.scheduledAt) === time
      )

      if (!onDoseDay) {
        // 间隔变大后不再需要服药的日子：待服药的要取消；
        // 已完成 / 已漏服是既成事实，保留并如实回报
        matched.forEach((item) => {
          if (item.status === 'PENDING') {
            item.status = 'CANCELLED'
            cancelled += 1
          } else if (!keptFacts.includes(`${date} ${time}`)) {
            keptFacts.push(`${date} ${time}`)
          }
        })
        return
      }

      if (matched.length) return

      const [hour, minute] = time.split(':').map(Number)
      const scheduledAt = at(hour, minute, offset)
      const nextStatus = new Date(scheduledAt).getTime() <= Date.now() ? 'SKIPPED' : 'PENDING'

      // 曾被取消过的时间点直接恢复，而不是新建——否则同一格会出现两条记录
      const revived = reminders.find(
        (item) =>
          item.planId === planId &&
          item.status === 'CANCELLED' &&
          localDay(item.scheduledAt) === date &&
          timeText(item.scheduledAt) === time
      )
      if (revived) {
        revived.status = nextStatus
        revived.postponedUntil = null
        restored += 1
        return
      }

      reminders.push({
        id: nextId('rt'),
        planId,
        profileId: template.profileId,
        medicineId: template.medicineId,
        medicineName: template.medicineName,
        dosageText: template.dosageText,
        frequencyText,
        sourceType: template.sourceType,
        sourceLabel: template.sourceLabel,
        startDate,
        durationDays,
        intervalDays,
        scheduledAt,
        status: nextStatus,
        postponedUntil: null
      })
      added += 1
    })
  }

  // 计划自身的配置同步到该计划的所有任务：列表与周期表单据此展示。
  // 即使这一轮没有增删任务，间隔也可能已经变了。
  group.forEach((item) => {
    item.intervalDays = intervalDays
    item.frequencyText = frequencyText
    item.startDate = startDate
    item.durationDays = durationDays
  })

  if (!cancelled && !added && !restored && beforeDays === durationDays && beforeInterval === intervalDays) {
    return { planId, changed: false, durationDays, intervalDays, startDate, added: 0, restored: 0, cancelled: 0, keptFacts: [] }
  }

  const changes = []
  if (beforeDays !== durationDays) changes.push(`周期由 ${beforeDays} 天调整为 ${durationDays} 天`)
  if (beforeInterval !== intervalDays) {
    changes.push(`服药间隔由 ${frequencyLabel(beforeInterval, times.length)} 调整为 ${frequencyText}`)
  }
  if (added) changes.push(`新增 ${added} 条提醒`)
  if (restored) changes.push(`恢复 ${restored} 条提醒`)
  if (cancelled) changes.push(`取消 ${cancelled} 条不再需要的待服药提醒`)
  if (keptFacts.length) {
    changes.push(
      `保留 ${keptFacts.length} 条已处理的记录（${keptFacts.slice(0, 3).join('、')}${keptFacts.length > 3 ? ' 等' : ''}）`
    )
  }

  pushAudit({
    action: 'REMINDER_PERIOD_UPDATE',
    targetType: '用药提醒',
    targetName: `${template.medicineName}（计划 ${planId}）`,
    detail: changes.join('；')
  })

  return { planId, changed: true, durationDays, intervalDays, startDate, added, restored, cancelled, keptFacts, changes }
}

/**
 * 只调整"当天这一条"提醒：服药时间与单次说明。
 *
 * 与 demoUpdateReminderPlan 的区别在于作用范围：
 * - 修改计划 = "以后每天都按新时间来"；
 * - 调整单条 = "就今天这一次时间不对"。
 * 两者都不改写既成事实，也都不允许改药品（换药属于另一条提醒）。
 */
export function demoUpdateReminderTask(id, payload = {}) {
  const task = reminders.find((item) => item.id === id)
  if (!task) throw new Error('提醒任务不存在')
  if (task.status !== 'PENDING') {
    throw new Error('只能调整尚未确认的提醒；已处理的记录是既成事实，不可改写')
  }

  const user = currentUser()
  const profile = requireProfile(task.profileId)
  if (profile.ownerUserId !== user.id) {
    const relation = familyRelations.find(
      (item) => item.profileId === profile.id && item.relatedUserId === user.id && item.status === 'ACTIVE'
    )
    if (!relation || !(relation.authorizations || []).includes('ADD_OTC_REMINDER')) {
      throw new Error('未获得该档案的“添加 OTC 提醒”授权，无法调整提醒')
    }
  }
  if (!['SELF_OTC', 'GUARDIAN_OTC'].includes(task.sourceType)) {
    throw new Error('来自医嘱的提醒不能自行修改，请让医生改版医嘱')
  }

  const date = localDay(task.scheduledAt)
  const changes = []

  if (typeof payload.time === 'string' && /^\d{1,2}:\d{2}$/.test(payload.time)) {
    const [hour, minute] = payload.time.split(':').map(Number)
    const nextAt = at(hour, minute, dayOffsetOf(date))
    if (nextAt !== task.scheduledAt) {
      // 与数据库的 uk_plan_schedule(plan_id, scheduled_at) 对齐：
      // 同一计划在同一天不允许出现两个相同时间点，否则真实库上会直接插入失败
      const duplicated = reminders.some(
        (item) =>
          item.planId === task.planId &&
          item.id !== task.id &&
          item.status !== 'CANCELLED' &&
          item.scheduledAt === nextAt
      )
      if (duplicated) throw new Error('这一天已经有相同时间的提醒，请换一个时间')
      changes.push(`服药时间：${timeText(task.scheduledAt)} → ${payload.time}`)
      task.scheduledAt = nextAt
      task.postponedUntil = null
    }
  }

  if (typeof payload.dosageText === 'string') {
    const next = payload.dosageText.trim() || task.dosageText
    if (next !== task.dosageText) {
      changes.push(`用法用量：${task.dosageText} → ${next}`)
      task.dosageText = next
    }
  }

  if (!changes.length) return { ...task, changed: false, changes: [] }

  pushAudit({
    action: 'REMINDER_TASK_UPDATE',
    targetType: '用药提醒',
    targetName: `${task.medicineName}（${date} ${timeText(task.scheduledAt)}）`,
    detail: changes.join('；')
  })
  return { ...task, changed: true, changes }
}

export function demoReminderAction(id, payload = {}) {
  const task = reminders.find((item) => item.id === id)
  if (!task) throw new Error('提醒任务不存在')
  requireDemoPermission(task.profileId, 'CONFIRM_MEDICATION')
  if (task.status === 'COMPLETED') throw new Error('该提醒已确认，不能重复记录')
  if (task.status === 'CANCELLED') throw new Error('该提醒已取消')
  const action = payload.action
  const user = currentUser()
  let newTask = null

  if (action === 'POSTPONED') {
    const used = postponeCountOf(task)
    if (used >= MAX_POSTPONE_TIMES) {
      throw new Error(`该提醒已延后 ${MAX_POSTPONE_TIMES} 次，请确认服药或标记漏服`)
    }
    // 时长由用户自由指定，这里只做上下限兜底：至少 1 分钟、至多 12 小时
    const minutes = Math.min(MAX_POSTPONE_MINUTES, Math.max(1, Math.round(Number(payload.postponeMinutes) || 30)))

    /*
     * 延后不能把这一剂药推出漏服判定窗口。
     *
     * 窗口 = 这一剂药的**原定时间** + 漏服判定时长。
     *
     * 不设上限会怎样：延后是用新任务承载新时间的，窗口若从新时间重新起算，
     * 延后两次（各 12 小时）就能把一剂药推到 24 小时之后，而且永远不会被判漏服——
     * 「漏服判定时长」形同虚设，依从率还会把实际很晚的服药算成按时服用。
     *
     * 判定时长是用户偏好（只存在本机），所以由请求带上而不是服务端配置：
     * 用户本来就能在设置里任意调整它，这里不构成越权。
     */
    const missedMinutes = Number(payload.missedMinutes)
    if (Number.isFinite(missedMinutes) && missedMinutes > 0) {
      const windowMinutes = Math.min(MAX_MISSED_MINUTES, Math.max(MIN_MISSED_MINUTES, Math.round(missedMinutes)))
      const deadline = new Date(doseOriginAt(task)).getTime() + windowMinutes * 60000
      if (Date.now() + minutes * 60000 > deadline) {
        const allowed = Math.floor((deadline - Date.now()) / 60000)
        throw new Error(
          allowed < 1
            ? `已超过漏服判定窗口（${timeText(new Date(deadline))}），请确认服药或标记漏服`
            : `延后不能超过 ${timeText(new Date(deadline))}（漏服判定窗口），本剂最多还可延后 ${allowed} 分钟；需要更长延后请先调大漏服判定时长`
        )
      }
    }

    /*
     * 一剂药只能有一个待处理载体。
     *
     * 用户从「已延后」的那条再延后时，上一次延后生成的任务仍挂着 PENDING；
     * 不作废它，同一剂药就会出现两条并列的待服药任务，双份提醒、也可能写出两条记录。
     */
    lineageOf(task)
      .filter((item) => item.status === 'PENDING' && item.id !== task.id)
      .forEach((item) => {
        item.status = 'CANCELLED'
        item.postponedUntil = null
      })

    task.status = 'POSTPONED'
    task.postponedUntil = new Date(Date.now() + minutes * 60000).toISOString()
    newTask = {
      ...task,
      id: nextId('rt'),
      scheduledAt: task.postponedUntil,
      status: 'PENDING',
      postponedUntil: null,
      sourceTaskId: task.id
    }
    reminders.push(newTask)
  } else if (action === 'TAKEN' || action === 'PARTIAL') {
    task.status = 'COMPLETED'
  } else if (action === 'MISSED' || action === 'SKIPPED') {
    task.status = action
  } else {
    throw new Error('不支持的服药操作')
  }

  const record = {
    id: nextId('mr'),
    reminderTaskId: task.id,
    profileId: task.profileId,
    medicineName: task.medicineName,
    action,
    actorName: user.displayName,
    actorRole: (user.roles || ['USER'])[0],
    actualAt: nowIso(),
    note: payload.note || null
  }
  medicationRecords.push(record)
  return { task: { ...task }, record, newTask: newTask ? { ...newTask } : null }
}

/**
 * 取消延后：把这一剂药恢复到原定时间，并作废延后产生的任务。
 *
 * 取消的是**尚未到来的安排**，不是已经发生的事，所以：
 * - 不写服药记录——那张表的语义是「追加式事实记录」（action 只有
 *   TAKEN/MISSED/SKIPPED/POSTPONED/PARTIAL），而这里什么都没发生；
 * - 留痕写审计日志，回答"谁在什么时候把延后撤回了"；
 * - 撤回的那次延后不占延后次数（见 postponeCountOf）。
 *
 * 时间上的边界：只有延后目标时间还没到才允许取消。目标时间一到，
 * 取消就等于把这一剂直接变成一笔过期欠账，正确做法是重新安排时间。
 * 因为延后本身被限制在漏服判定窗口内（目标 ≤ 原定时间 + 判定时长），
 * 所以"目标还没到"天然蕴含"窗口还没关"；这里再按判定时长复核一次，
 * 防的是用户在延后之后把判定时长调小、窗口因此收缩的情况。
 */
export function demoCancelPostpone(taskId, payload = {}) {
  const task = reminders.find((item) => item.id === taskId)
  if (!task) throw new Error('提醒任务不存在')
  requireDemoPermission(task.profileId, 'CONFIRM_MEDICATION')

  const info = cancelPostponeInfoOf(task)
  if (!info.targetAt) throw new Error('这一剂没有被延后过，无需取消')
  if (!info.allowed) throw new Error(info.reason)

  const lineage = lineageOf(task)
  const root = lineage[0]
  if (root.status !== 'POSTPONED') throw new Error('这一剂的原始任务不是延后状态，无法恢复')

  const missedMinutes = Number(payload.missedMinutes)
  if (Number.isFinite(missedMinutes) && missedMinutes > 0) {
    const windowMinutes = Math.min(MAX_MISSED_MINUTES, Math.max(MIN_MISSED_MINUTES, Math.round(missedMinutes)))
    const deadline = new Date(root.scheduledAt).getTime() + windowMinutes * 60000
    if (Date.now() > deadline) {
      throw new Error(
        `已超过漏服判定窗口（${timeText(new Date(deadline))}），取消延后会变成一剂过期欠账，请重新安排时间或标记漏服`
      )
    }
  }

  // 延后链上的任务全部作废：它们的时间已经不再代表这一剂药。
  // 不物理删除——保留下来才能解释"这一剂的时间为什么变过"。
  const dropped = []
  lineage.slice(1).forEach((item) => {
    if (item.status === 'CANCELLED') return
    dropped.push(timeText(item.scheduledAt))
    item.status = 'CANCELLED'
    item.postponedUntil = null
  })

  root.status = 'PENDING'
  root.postponedUntil = null

  pushAudit({
    action: 'REMINDER_POSTPONE_CANCEL',
    targetType: '用药提醒',
    targetName: `${root.medicineName}（${localDay(root.scheduledAt)} ${timeText(root.scheduledAt)}）`,
    detail: `取消延后，恢复到原定时间 ${timeText(root.scheduledAt)}${
      dropped.length ? `；作废 ${dropped.join('、')} 的延后任务` : ''
    }`
  })

  return {
    task: { ...root },
    revertedTo: root.scheduledAt,
    cancelledTasks: dropped
  }
}

export function demoListRecords(params = {}) {
  const profileId = resolveProfileId(params.profileId)
  if (!profileId) return []
  requireDemoPermission(profileId, 'VIEW_MEDICATION_RECORDS')
  return medicationRecords
    .filter((record) => record.profileId === profileId)
    .sort((a, b) => new Date(b.actualAt) - new Date(a.actualAt))
    .map((record) => ({ ...record, profileName: profiles.find((p) => p.id === record.profileId)?.displayName || '-' }))
}

/* --------------------------------- 医嘱 ---------------------------------- */

const withPrescriptionSummary = (item) => {
  const current = item.versions.find((version) => version.versionNumber === item.currentVersionNumber) || item.versions[item.versions.length - 1] || null
  return { ...item, currentVersion: current }
}

/* ------------------------------ 家庭与照护 ------------------------------- */

export function demoListFamilyRelations(params = {}) {
  const user = currentUser()
  const visible = accessibleProfiles(user).map((profile) => profile.id)
  return familyRelations
    .filter((relation) => {
      const profile = profiles.find((item) => item.id === relation.profileId)
      return relation.relatedUserId === user.id || profile?.ownerUserId === user.id || profile?.primaryContactUserId === user.id
    })
    .filter((relation) => (params.profileId ? relation.profileId === params.profileId : visible.includes(relation.profileId) || relation.relatedUserId === user.id))
    .map((relation) => ({ ...relation, profileName: profiles.find((p) => p.id === relation.profileId)?.displayName || '-' }))
}

/**
 * 我在一条邀请里的身份：INVITER / INVITEE / null。
 *
 * 规则与后端 FamilyService.identityOf 逐字对应（这也是它唯一的理由）：
 * 两边都只看账号 id。邀请人填的称呼只是个标签，
 * 未认领的邀请（inviteeUserId 为空）不属于任何人——只能凭码认领。
 */
function invitationRole(invitation, user) {
  if (invitation.inviterUserId === user.id) return 'INVITER'
  return invitation.inviteeUserId === user.id ? 'INVITEE' : null
}

export function demoListFamilyInvitations(params = {}) {
  const user = currentUser()
  return familyInvitations
    .filter((invitation) => !params.status || invitation.status === params.status)
    .filter((invitation) => !params.profileId || invitation.profileId === params.profileId)
    .filter((invitation) => invitation.inviterUserId === user.id || invitation.inviteeUserId === user.id)
    .map((invitation) => ({ ...invitation, myRole: invitationRole(invitation, user) }))
}

export function demoCreateInvitation(payload = {}) {
  const user = currentUser()
  const profile = requireProfile(payload.profileId)
  if (profile.ownerUserId !== user.id && profile.primaryContactUserId !== user.id) {
    throw new Error('只有档案本人或主要联系人可以发起家庭邀请')
  }
  const invitation = {
    id: nextId('fi'),
    inviterUserId: user.id,
    inviteeUserId: null,
    inviterName: user.displayName,
    inviteeName: payload.inviteeName || '待接收方确认',
    profileId: profile.id,
    profileName: profile.displayName,
    proposedRelation: payload.proposedRelation || 'RELATIVE',
    invitationCode: `FAM-DEMO-${Math.random().toString(36).slice(2, 6).toUpperCase()}`,
    status: 'PENDING',
    expiresAt: at(23, 59, 7),
    createdAt: nowIso()
  }
  familyInvitations.push(invitation)
  // 刚创建的一定是"我发起的"：此时只有发起人这一个视角
  return { ...invitation, myRole: 'INVITER' }
}

/**
 * 凭邀请码认领：把 inviteeUserId 填成当前账号，状态仍是 PENDING。
 *
 * 与后端 FamilyService.claimInvitation 一一对应，包括那句关键判断：
 * 认领≠同意。输码只解决"这条邀请发给谁"，接不接受留给被邀请人。
 */
export function demoClaimInvitation(payload = {}) {
  const code = String(payload.code || '').trim().toUpperCase()
  if (!code) throw new Error('请输入邀请码')
  const invitation = familyInvitations.find((item) => String(item.invitationCode).toUpperCase() === code)
  if (!invitation) throw new Error('邀请码无效')
  if (invitation.status !== 'PENDING') throw new Error('该邀请已处理')
  if (new Date(invitation.expiresAt).getTime() < Date.now()) {
    throw new Error('该邀请已过期，请让档案本人重新发起')
  }
  const user = currentUser()
  if (invitation.inviterUserId === user.id) throw new Error('不能认领自己发起的邀请')
  if (invitation.inviteeUserId && invitation.inviteeUserId !== user.id) {
    throw new Error('该邀请已被其他账号认领')
  }
  invitation.inviteeUserId = user.id
  return { ...invitation, myRole: 'INVITEE' }
}

export function demoRespondInvitation(id, payload = {}) {
  const invitation = familyInvitations.find((item) => item.id === id)
  if (!invitation) throw new Error('邀请不存在')
  if (invitation.status !== 'PENDING') throw new Error('该邀请已处理')
  const user = currentUser()
  // 接不接受是被邀请人的事：发起人只有撤销权，没有替对方应答的能力（后端同样拒绝）
  if (invitationRole(invitation, user) !== 'INVITEE') {
    throw new Error('这条邀请不是发给你的')
  }
  // 无论接受还是拒绝，都把邀请落到具体账号上——后端 markInvitationResponded 也是这么写的
  invitation.inviteeUserId = user.id
  if (payload.decision === 'REJECTED') {
    invitation.status = 'REJECTED'
    return { ...invitation, myRole: 'INVITEE' }
  }
  invitation.status = 'ACCEPTED'
  invitation.acceptedAt = nowIso()
  familyRelations.push({
    id: nextId('fr'),
    profileId: invitation.profileId,
    relatedUserId: user.id,
    relatedUserName: user.displayName,
    relationType: invitation.proposedRelation,
    status: 'ACTIVE',
    confirmedAt: nowIso(),
    authorizations: ['VIEW_PROFILE', 'VIEW_REMINDERS']
  })
  return { ...invitation, myRole: 'INVITEE' }
}

/**
 * 撤销邀请：只有发起人能收回自己发出的邀请。
 *
 * 不把 inviteeUserId 一起清掉：撤销不等于"被拒绝"，
 * 留下它为空恰恰说明"这条邀请从来没有落到任何账号上"，与接受那条路径区分得开。
 */
export function demoRevokeInvitation(id) {
  const invitation = familyInvitations.find((item) => item.id === id)
  if (!invitation) throw new Error('邀请不存在')
  if (invitation.status !== 'PENDING') throw new Error('该邀请已处理，无法撤销')
  const user = currentUser()
  if (invitationRole(invitation, user) !== 'INVITER') {
    throw new Error('只有邀请人可以撤销这条邀请')
  }
  invitation.status = 'REVOKED'
  return { ...invitation, myRole: 'INVITER' }
}

export function demoUpdateAuthorizations(relationId, payload = {}) {
  const relation = familyRelations.find((item) => item.id === relationId)
  if (!relation) throw new Error('家庭关系不存在')
  const user = currentUser()
  const profile = requireProfile(relation.profileId)
  if (profile.ownerUserId !== user.id && profile.primaryContactUserId !== user.id) {
    throw new Error('只有档案本人或主要联系人可以调整照护授权')
  }
  relation.authorizations = [...(payload.authorizations || [])]
  return { ...relation }
}

export function demoRevokeRelation(relationId) {
  const relation = familyRelations.find((item) => item.id === relationId)
  if (!relation) throw new Error('家庭关系不存在')
  const user = currentUser()
  const profile = profiles.find((item) => item.id === relation.profileId)
  if (relation.relatedUserId !== user.id && profile?.ownerUserId !== user.id && profile?.primaryContactUserId !== user.id) {
    throw new Error('你没有解除该照护关系的权限')
  }
  relation.status = 'REVOKED'
  relation.authorizations = []
  return { ...relation }
}

/* ------------------------------ 医患与医生资质 ----------------------------- */

export function demoGetDoctorProfile() {
  const doctor = currentDoctor()
  if (!doctor) return { status: 'NOT_SUBMITTED', applyRole: 'DOCTOR', institutions: [], realName: '', department: '', title: '' }
  const result = { ...doctor }
  /*
   * 与后端一致：只有已有结论的申请才带审核意见。
   * 待审状态即使库里还留着上一次驳回的流水，也不能把旧意见贴到新申请上。
   */
  if (result.status !== 'PENDING') {
    const latest = doctorReviews
      .filter((item) => item.doctorId === doctor.id && ['APPROVED', 'REJECTED'].includes(item.status))
      .sort((a, b) => new Date(b.reviewedAt || 0) - new Date(a.reviewedAt || 0))[0]
    if (latest?.comment) result.reviewComment = latest.comment
  }
  return result
}

export function demoApplyDoctor(payload = {}) {
  const user = currentUser()
  if (!payload.realName || !payload.department || !payload.title || !payload.credentialNumber) {
    throw new Error('请完整填写执业信息')
  }
  const applyRole = DOCTOR_APPLY_ROLE_VALUES.includes(payload.applyRole) ? payload.applyRole : 'DOCTOR'
  const existing = doctorProfiles.find((doctor) => doctor.userId === user.id)
  const currentRole = existing?.applyRole || 'DOCTOR'

  /*
   * 医生与医生用户两种身份互斥。
   *
   * 只有「已被驳回」才放开：那时这一份申请已经结束，可以重新选方向。
   * 审核中或已通过时不放行——否则同一个人会同时挂着"开医嘱"和"审医嘱"
   * 两条申请，而这两件事按设计不能由同一个人做，
   * 管理员也会拿到两条互相矛盾的待办。
   *
   * 这条判断放在演示服务层而不是只写在页面上：页面锁住了身份选择，
   * 但任何直接调用这个写接口的路径都必须得到同样的结论。
   */
  if (existing && (existing.status === 'PENDING' || existing.status === 'APPROVED')) {
    if (currentRole !== applyRole) {
      throw new Error(
        existing.status === 'APPROVED'
          ? `你已是${DOCTOR_APPLY_ROLE_LABELS[currentRole]}，不能再申请${DOCTOR_APPLY_ROLE_LABELS[applyRole]}身份`
          : `${DOCTOR_APPLY_ROLE_LABELS[currentRole]}申请正在审核中，驳回前不能申请${DOCTOR_APPLY_ROLE_LABELS[applyRole]}身份`
      )
    }
    if (existing.status === 'APPROVED') throw new Error('资质已通过审核，无需重复提交')
  }

  const masked = `****${String(payload.credentialNumber).slice(-4)}`
  let doctor = existing
  if (doctor) {
    Object.assign(doctor, {
      realName: payload.realName,
      department: payload.department,
      title: payload.title,
      // 完整证号只给管理端列表用，申请页与档案页读的仍是掩码
      credentialNumber: String(payload.credentialNumber).trim(),
      credentialNumberMasked: masked,
      applyRole,
      status: 'PENDING'
    })
  } else {
    doctor = {
      id: nextId('d'),
      userId: user.id,
      realName: payload.realName,
      department: payload.department,
      title: payload.title,
      credentialNumber: String(payload.credentialNumber).trim(),
      credentialNumberMasked: masked,
      applyRole,
      status: 'PENDING',
      validFrom: null,
      validTo: null,
      institutions: []
    }
    doctorProfiles.push(doctor)
  }
  /*
   * 同一账号只保留一条待审记录：重复提交是"更新资料"，不是又开了一份申请。
   * 与后端一致——后端也只有 doctor_profiles 一行，管理页按人出现一次。
   */
  for (let i = doctorReviews.length - 1; i >= 0; i -= 1) {
    const review = doctorReviews[i]
    if (review.doctorId === doctor.id && review.status === 'PENDING') doctorReviews.splice(i, 1)
  }
  doctorReviews.push({
    id: nextId('dr'),
    // 带上 doctorId：只按姓名回查会认错人，尤其重名或改过姓名时
    doctorId: doctor.id,
    applicantName: payload.realName,
    institutionName: payload.institutionName || '待补充机构',
    department: payload.department,
    title: payload.title,
    credentialNumber: String(payload.credentialNumber).trim(),
    credentialNumberMasked: masked,
    applyRole,
    status: 'PENDING',
    submittedAt: nowIso()
  })
  return { ...doctor }
}

export function demoListPatientRelations(params = {}) {
  const doctor = currentDoctor()
  if (!doctor) throw new Error('当前账号不是医生账号')
  return patientDoctorRelations
    .filter((relation) => relation.doctorId === doctor.id)
    .filter((relation) => !params.status || relation.status === params.status)
    .map((relation) => ({ ...relation }))
}

export function demoConfirmPatientRelation(id, payload = {}) {
  const relation = patientDoctorRelations.find((item) => item.id === id)
  if (!relation || relation.doctorId !== currentDoctor()?.id) throw new Error('医患关系申请不存在或无权处理')
  if (relation.status !== 'PENDING') throw new Error('该申请已处理')
  if (payload.decision === 'REJECTED') {
    relation.status = 'REJECTED'
    return { ...relation }
  }
  relation.status = 'ACTIVE'
  relation.confirmedAt = nowIso()
  return { ...relation }
}

export function demoCreatePatientRequest(payload = {}) {
  const user = currentUser()
  const profile = requireProfile(payload.profileId)
  const doctor = doctorProfiles.find((item) => item.id === payload.doctorId)
  if (!doctor) throw new Error('请选择医生')
  if (patientDoctorRelations.some((item) => item.profileId === profile.id && item.doctorId === doctor.id && item.status !== 'REJECTED')) {
    throw new Error('该档案与此医生已存在关系或待确认申请')
  }
  const relation = {
    id: nextId('pdr'),
    profileId: profile.id,
    profileName: profile.displayName,
    doctorId: doctor.id,
    doctorName: `${doctor.realName}医生`,
    applicantName: user.displayName,
    relationType: 'PATIENT_REQUEST',
    status: 'PENDING',
    requestedAt: nowIso(),
    confirmedAt: null
  }
  patientDoctorRelations.push(relation)
  return relation
}

export function demoListDoctors() {
  return doctorProfiles.filter((doctor) => doctor.status === 'APPROVED').map((doctor) => ({
    id: doctor.id,
    name: `${doctor.realName}医生`,
    department: doctor.department,
    title: doctor.title,
    institutionName: doctor.institutions[0]?.institutionName || '待补充机构'
  }))
}

/* -------------------------------- 受控问答 -------------------------------- */

/**
 * 触犯安全边界的问题统一拒答：诊断、剂量调整、停药换药、处方建议。
 *
 * 与后端 AiSafetyRules 保持同一套规则：动作词直接拒答；
 * "剂量/用量/吃什么药"这类话题词只有和求调整的语气同现才拒答——
 * "计划里明天吃什么药"是在查本系统自己的资料，不该被挡在门外。
 */
const REFUSAL_KEYWORDS = [
  '加量', '减量', '加大', '加倍', '减半', '多吃', '少吃', '多服', '少服',
  '停药', '换药', '改药', '换一种', '开药', '替代',
  '该不该', '能不能吃', '能不能停', '能吃吗', '可以吃吗',
  '推荐', '建议', '严重吗', '怎么办', '治疗'
]
const AMBIGUOUS_KEYWORDS = ['剂量', '用量', '吃什么药', '吃多少', '诊断', '处方', '可以吃']
const ADVICE_MARKERS = ['调整', '调大', '调小', '增减', '增加', '减少', '改成', '换成', '要不要', '能不能', '可以吗', '行吗', '合适', '严重', '怎么治', '需要']

const mustRefuse = (question) => {
  if (REFUSAL_KEYWORDS.some((keyword) => question.includes(keyword))) return true
  const touchesSensitiveTopic = AMBIGUOUS_KEYWORDS.some((keyword) => question.includes(keyword))
  return touchesSensitiveTopic && ADVICE_MARKERS.some((keyword) => question.includes(keyword))
}

/** 逐日安排最多列多少条：说给模型听的上下文也要有上限，否则会把医嘱挤出去 */
const UPCOMING_MAX_LINES = 30

const TASK_STATUS_TEXT = {
  PENDING: '待服用',
  COMPLETED: '已服用',
  MISSED: '漏服',
  SKIPPED: '已跳过',
  POSTPONED: '已延后',
  CANCELLED: '已取消'
}

/** 今天/明天/后天各给一个词：只印日期串，模型仍可能把"明天"当成"今天" */
const dayLabel = (dateText) => {
  const offset = dayOffsetOf(dateText)
  if (offset === 0) return '（今天）'
  if (offset === 1) return '（明天）'
  if (offset === 2) return '（后天）'
  return ''
}

export const REFUSAL_TEXT = '该问题涉及诊断、用药调整或处方建议，超出本系统的授权范围。本系统只传达已审核的医嘱与用药提醒，具体用药问题请咨询开具医嘱的医生。'

/*
 * 演示图片仓库：id → 本地预览地址。
 * 真实后端把图片存进 ai_images 表、经 /ai/images/{id} 带鉴权读取；
 * 演示模式没有后端，直接复用上传时浏览器里的 objectURL，刷新即失效（与内存演示数据一致）。
 */
const aiDemoImages = new Map()

export function demoUploadAiImage(file, previewUrl) {
  if (!file) throw new Error('请选择要上传的图片')
  if (file.size > 6 * 1024 * 1024) throw new Error('图片不能超过 6MB，请压缩后重试')
  const id = nextId('aimg')
  aiDemoImages.set(id, previewUrl || URL.createObjectURL(file))
  return { id }
}

export function demoAsk(payload = {}) {
  let question = (payload.question || '').trim()
  const imageId = payload.imageId || null
  // 只带图不说话：与后端 AiConversationService 的默认问法保持一致
  if (!question && imageId) question = '请解读这张图片中与用药相关的信息，并结合我的授权资料说明。'
  if (!question) throw new Error('请输入要询问的内容')
  const user = currentUser()
  const profileId = resolveProfileId(payload.profileId)
  if (!profileId) throw new Error('你还没有可用的用药档案，请先创建档案再提问')
  const profile = requireProfile(profileId)
  requireDemoPermission(profileId, 'VIEW_PROFILE')
  requireDemoPermission(profileId, 'VIEW_REMINDERS')

  /*
   * 只有客户端明确没给对话 id 时才新建——即"本次会话的第一句提问"，或"用户刚点了新建对话"。
   *
   * 给了 id 却找不到（多半是演示数据在刷新后重置了）时，不再静默另开一段：
   * 那样用户看到的是话题无缘无故被切换，还查不出原因。
   * 这里明确报错，由用户决定是否新建对话；行为与真后端
   * AiConversationService.resolveConversation 保持一致。
   */
  let conversation = null
  if (payload.conversationId) {
    conversation = aiConversations.find((item) => item.id === payload.conversationId && item.requesterId === user.id && item.profileId === profile.id)
    if (!conversation) throw new Error('当前对话已不可用，请点击「新建对话」后重新提问')
  } else {
    conversation = {
      id: nextId('conv'),
      requesterId: user.id,
      profileId: profile.id,
      profileName: profile.displayName,
      provider: 'EXTERNAL_API',
      status: 'ACTIVE',
      createdAt: nowIso(),
      messages: []
    }
    aiConversations.push(conversation)
  }
  conversation.messages.push({
    id: nextId('am'),
    role: 'USER',
    content: question,
    imageId: imageId,
    imageDataUrl: imageId ? (aiDemoImages.get(imageId) || '') : null,
    createdAt: nowIso()
  })

  if (mustRefuse(question)) {
    const message = {
      id: nextId('am'),
      role: 'ASSISTANT',
      content: REFUSAL_TEXT,
      refusalReason: 'OUT_OF_SCOPE',
      createdAt: nowIso(),
      citations: []
    }
    conversation.messages.push(message)
    return { conversationId: conversation.id, messageId: message.id, answer: message.content, refusal: true, refusalReason: 'OUT_OF_SCOPE', citations: [], suggestion: null }
  }

  const activePrescriptions = prescriptions.filter((item) => item.profileId === profile.id && ['ACTIVE', 'APPROVED'].includes(item.status))

  // 被计划调整取消的任务不算"该吃什么"的一部分，已删除计划残留的任务同理
  const profileTasks = reminders.filter(
    (task) => task.profileId === profile.id && task.status !== 'CANCELLED' && !deletedPlans.get(task.planId)
  )

  /*
   * 计划块。逐日实例只覆盖已经生成的那几天，所以"明天吃什么、怎么吃"必须靠计划本身的
   * 起止日期、每日时间点与单次剂量回答——与后端 appendPlans 一一对应。
   */
  const plansOf = [...new Set(profileTasks.map((task) => task.planId).filter(Boolean))]
    .map((planId) => {
      const group = profileTasks.filter((task) => task.planId === planId)
      if (!group.length) return null
      const dates = group.map((task) => localDay(task.scheduledAt)).sort()
      const template = group[0]
      return {
        medicineName: template.medicineName,
        dosageText: template.dosageText,
        frequencyText: template.frequencyText,
        times: [...new Set(group.map((task) => timeText(task.scheduledAt)))].sort(),
        startDate: template.startDate || dates[0],
        durationDays: template.durationDays || 0,
        intervalDays: template.intervalDays || 1,
        sourceLabel: template.sourceLabel
      }
    })
    .filter(Boolean)

  const UPCOMING_DAYS = 7
  const upcoming = profileTasks
    .filter((task) => {
      const offset = dayOffsetOf(localDay(task.scheduledAt))
      return offset >= 0 && offset < UPCOMING_DAYS
    })
    .sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))

  const lines = []
  if (plansOf.length) {
    lines.push(`「${profile.displayName}」正在执行的用药计划 ${plansOf.length} 条：`)
    plansOf.forEach((plan) => {
      const parts = [plan.medicineName]
      if (plan.dosageText) parts.push(plan.dosageText)
      if (plan.frequencyText) parts.push(plan.frequencyText)
      if (plan.times.length) parts.push(`每日时间点 ${plan.times.join('/')}`)
      parts.push(plan.durationDays > 0 ? `${plan.startDate} 起共 ${plan.durationDays} 天` : `${plan.startDate} 起（长期）`)
      if (plan.intervalDays > 1) parts.push(`每 ${plan.intervalDays} 天服一次`)
      lines.push(`· ${parts.join('，')}（来源：${plan.sourceLabel}）`)
    })
  } else {
    lines.push(`当前档案「${profile.displayName}」没有正在执行的用药计划。`)
  }
  lines.push('')
  if (upcoming.length) {
    const kept = upcoming.slice(0, UPCOMING_MAX_LINES)
    lines.push(`近 ${UPCOMING_DAYS} 天（含今天）已生成的用药安排 ${kept.length} 条：`)
    kept.forEach((task) => {
      const date = localDay(task.scheduledAt)
      lines.push(`· ${date}${dayLabel(date)} ${timeText(task.scheduledAt)} ${task.medicineName}（${task.dosageText}）状态：${TASK_STATUS_TEXT[task.status] || task.status}`)
    })
    if (upcoming.length > kept.length) lines.push('（其余日期按上面列出的用药计划执行）')
  } else {
    lines.push(`近 ${UPCOMING_DAYS} 天（含今天）没有已生成的用药安排。`)
  }
  if (activePrescriptions.length) {
    lines.push('')
    lines.push('相关的已审核医嘱：')
    activePrescriptions.forEach((item) => {
      const version = item.versions.find((v) => v.versionNumber === item.currentVersionNumber)
      lines.push(`· ${version.medicineName}：${version.dosageText}，${version.frequencyText}（${item.doctorName} · ${item.institutionName}）`)
    })
  }
  if (imageId) {
    lines.push('')
    lines.push('关于你发送的图片：演示模式不会真的调用视觉模型，图片已随提问一起保存、仅你本人可见；真实环境将由配置的视觉模型读取药盒、处方上的文字，并结合上述授权资料作答。')
  }
  lines.push('')
  lines.push('以上内容仅为已授权信息的转述，不构成诊断或用药建议。')

  const citations = activePrescriptions.slice(0, 2).map((item) => {
    const version = item.versions.find((v) => v.versionNumber === item.currentVersionNumber)
    return {
      id: nextId('ac'),
      sourceType: 'PRESCRIPTION',
      sourceTitle: `医嘱 ${item.id}（${item.doctorName}）`,
      sourceVersion: `v${version.versionNumber}`,
      reviewerName: item.reviews[0]?.reviewerName || null,
      excerpt: `${version.dosageText}，${version.frequencyText}`
    }
  })

  const matchedMedicine = medicines.find((medicine) => question.includes(medicine.displayName) || question.includes(medicine.genericName))
  let suggestion = null
  if (matchedMedicine && question.includes('提醒')) {
    suggestion = {
      id: nextId('sug'),
      profileId: profile.id,
      medicineId: matchedMedicine.id,
      medicineName: matchedMedicine.displayName,
      dosageText: '',
      frequencyText: '每日 1 次',
      times: ['08:00'],
      requiresProof: matchedMedicine.isSpecial,
      notice: matchedMedicine.isSpecial
        ? '该药品为特殊管理药品，需先有有效医嘱与证明复核，不能仅由问答创建提醒。'
        : '该提醒需要你在表单中确认后才会创建，模型不会直接写入数据。'
    }
  }

  const message = {
    id: nextId('am'),
    role: 'ASSISTANT',
    content: lines.join('\n'),
    refusalReason: null,
    createdAt: nowIso(),
    citations
  }
  conversation.messages.push(message)
  return { conversationId: conversation.id, messageId: message.id, answer: message.content, refusal: false, refusalReason: null, citations, suggestion }
}

export function demoApplySuggestion(id, payload = {}) {
  // 设计约束：模型不直接写库，用户确认后进入普通提醒表单，由表单提交接口落库。
  return { suggestionId: id, applied: true, redirect: '/reminders/new', prefill: payload.prefill || null }
}

export function demoListConversations() {
  const user = currentUser()
  return aiConversations
    .filter((conversation) => conversation.requesterId === user.id)
    .sort((a, b) => {
      // 与后端一致：置顶在前，组内按置顶时间/创建时间倒序
      if (Boolean(a.pinnedAt) !== Boolean(b.pinnedAt)) return a.pinnedAt ? -1 : 1
      const left = new Date(a.pinnedAt || a.createdAt)
      const right = new Date(b.pinnedAt || b.createdAt)
      return right - left
    })
    .map((conversation) => {
      // 与后端一致：改过名用自定义名称，否则取本次对话里的第一条用户提问
      const firstQuestion = conversation.messages.find((message) => message.role === 'USER')
      return {
        id: conversation.id,
        profileId: conversation.profileId,
        profileName: conversation.profileName,
        status: conversation.status,
        createdAt: conversation.createdAt,
        messageCount: conversation.messages.length,
        title: conversation.title || (firstQuestion ? firstQuestion.content.slice(0, 40) : ''),
        pinned: Boolean(conversation.pinnedAt)
      }
    })
}

/** 编辑对话名称；只允许改本人名下的对话 */
export function demoRenameConversation(id, title) {
  const user = currentUser()
  const conversation = aiConversations.find((item) => item.id === id && item.requesterId === user.id)
  if (!conversation) throw new Error('对话不存在或无权修改')
  conversation.title = String(title || '').trim().slice(0, 60)
  return { id, title: conversation.title }
}

/** 置顶 / 取消置顶 */
export function demoPinConversation(id, pinned) {
  const user = currentUser()
  const conversation = aiConversations.find((item) => item.id === id && item.requesterId === user.id)
  if (!conversation) throw new Error('对话不存在或无权修改')
  conversation.pinnedAt = pinned ? nowIso() : null
  return { id, pinned: Boolean(pinned) }
}

/** 批量删除本人对话，返回真实删掉的 id；不属于本人的 id 静默忽略 */
export function demoDeleteConversations(ids = []) {
  const user = currentUser()
  const targets = new Set(ids)
  const deletedIds = []
  for (let index = aiConversations.length - 1; index >= 0; index -= 1) {
    const conversation = aiConversations[index]
    if (conversation.requesterId === user.id && targets.has(conversation.id)) {
      deletedIds.push(conversation.id)
      aiConversations.splice(index, 1)
    }
  }
  return { deleted: deletedIds.length, deletedIds }
}

export function demoGetConversation(id) {
  const user = currentUser()
  const conversation = aiConversations.find((item) => item.id === id && item.requesterId === user.id)
  if (!conversation) throw new Error('对话不存在或无权查看')
  return { ...conversation, messages: conversation.messages.map((message) => ({ ...message })) }
}

/* -------------------------------- 管理后台 -------------------------------- */

export function demoListDoctorReviews(params = {}) {
  return doctorReviews
    .filter((item) => !params.status || item.status === params.status)
    .sort((a, b) => new Date(b.submittedAt) - new Date(a.submittedAt))
    .map((item) => {
      const copy = { ...item }
      // 与后端一致：待审申请不带历史审核意见，驳回后重新提交也不会被旧结论标记
      if (copy.status === 'PENDING') {
        delete copy.comment
        delete copy.reviewedAt
      }
      return copy
    })
}

export function demoReviewDoctor(id, payload = {}) {
  const review = doctorReviews.find((item) => item.id === id)
  if (!review) throw new Error('资质申请不存在')
  if (review.status !== 'PENDING') throw new Error('该申请已处理')
  const approved = payload.decision !== 'REJECTED'
  review.status = approved ? 'APPROVED' : 'REJECTED'
  review.comment = payload.comment || null
  review.reviewedAt = nowIso()
  review.validFrom = approved ? new Date().toISOString().slice(0, 10) : null
  review.validTo = approved ? at(23, 59, 365).slice(0, 10) : null
  // 优先按 doctorId 定位：姓名会重、也可能在两次申请之间改过
  const doctor = review.doctorId
    ? doctorProfiles.find((item) => item.id === review.doctorId)
    : doctorProfiles.find((item) => item.realName === review.applicantName)
  if (doctor) {
    doctor.status = approved ? 'APPROVED' : 'REJECTED'
    // 身份以这条申请上记录的为准，避免同一账号的多条申请把方向弄混
    if (review.applyRole) doctor.applyRole = review.applyRole
    if (approved) grantDoctorRole(doctor.userId, doctor.applyRole || 'DOCTOR')
  }
  pushAudit({
    action: approved ? 'DOCTOR_REVIEW_APPROVE' : 'DOCTOR_REVIEW_REJECT',
    targetType: '医生资质',
    targetName: `${review.applicantName} · ${review.institutionName}`,
    result: approved ? 'SUCCESS' : 'REJECTED',
    detail: payload.comment || (approved ? '同意资质申请' : '驳回资质申请')
  })
  return { ...review }
}

export function demoCreateInstitution(payload = {}) {
  if (!payload.name || !payload.institutionCode) throw new Error('请填写机构名称与机构编码')
  if (institutions.some((item) => item.institutionCode === payload.institutionCode)) throw new Error('机构编码已存在')
  const institution = {
    id: nextId('i'),
    name: payload.name,
    institutionCode: payload.institutionCode,
    status: 'ACTIVE',
    createdAt: nowIso()
  }
  institutions.push(institution)
  pushAudit({
    action: 'INSTITUTION_CREATE',
    targetType: '医疗机构',
    targetName: institution.name,
    detail: `机构编码 ${institution.institutionCode}，状态启用`
  })
  return institution
}

export function demoListInstitutions() {
  return institutions.map((item) => ({ ...item }))
}

/* -------------------------------- 用户清单 -------------------------------- */

/** 客户端只保留普通用户与管理员；历史医生角色统一按普通用户展示。 */
const demoRoleLabel = (roles = []) => {
  if (roles.includes('ADMIN')) return '管理员'
  return '普通用户'
}

export function demoListUsers() {
  return demoAccounts.map((account) => ({
    id: account.id,
    username: account.username,
    displayName: account.displayName,
    status: account.status || 'ACTIVE',
    roles: [...account.roles],
    roleLabel: demoRoleLabel(account.roles),
    mustChangePassword: Boolean(account.mustChangePassword),
    pendingResetRequest: Boolean(account.resetRequested),
    // 演示数据里没有注册时间，留空由页面显示成「—」；
    // 现编一个时间反而会让人以为那是真的注册日期
    createdAt: account.createdAt || null
  }))
}

/**
 * 演示模式下的重置密码。
 *
 * 这里直接给出明文，是因为演示环境本来就没有"把密码安全地转告给用户"的通道；
 * 真后端同样只在这一次响应里返回，区别是那边存的是 BCrypt 哈希。
 */
/**
 * 演示模式下的"忘记密码"申请。
 *
 * 无论账号是否存在都静默返回，和真后端保持同一个口径：
 * 这个入口不需要登录，能区分"存在/不存在"就等于把账号清单公开了。
 * 演示环境没有管理员在等，所以它只会在内存里留一个标记，供演示管理页展示。
 */
export function demoRequestPasswordReset(payload = {}) {
  const username = String(payload.username || '').trim().toLowerCase()
  const account = demoAccounts.find((item) => item.username.toLowerCase() === username)
  if (account && (account.status || 'ACTIVE') === 'ACTIVE') account.resetRequested = true
  return null
}

export function demoDismissResetRequest(id) {
  const account = demoAccounts.find((item) => item.id === id)
  if (!account) throw new Error('用户不存在')
  if (!account.resetRequested) throw new Error('这条申请已被处理或不存在')
  account.resetRequested = false
  pushAudit({
    action: 'PASSWORD_RESET_DISMISSED',
    targetType: '重置申请',
    targetName: `${account.username} · ${account.displayName}`,
    detail: '管理员忽略了这条密码重置申请'
  })
  return null
}

export function demoResetUserPassword(id) {
  const account = demoAccounts.find((item) => item.id === id)
  if (!account) throw new Error('用户不存在')
  if (account.id === (currentUser() || {}).id) throw new Error('不能重置自己的密码，请到「个人资料」里修改')

  // 与后端 AdminService.INITIAL_PASSWORD 保持同一个常量：演示模式也不能换一套规则，
  // 否则演示里重置完能登进去、真环境里登不进去（或反过来），排查起来最费时间
  account.password = '11112222'
  account.mustChangePassword = true
  // 申请已满足，和真后端一样把待处理标记关掉
  account.resetRequested = false
  pushAudit({
    action: 'USER_PASSWORD_RESET',
    targetType: '用户账号',
    targetName: `${account.username} · ${account.displayName}`,
    detail: '已重置为初始密码，用户下次登录须先修改'
  })

  return {
    userId: account.id,
    username: account.username,
    displayName: account.displayName,
    initialPassword: account.password
  }
}

export function demoListSpecialRequests(params = {}) {
  return specialMedicineRequests
    .filter((item) => !params.status || item.status === params.status)
    .sort((a, b) => new Date(b.createdAt) - new Date(a.createdAt))
    .map((item) => ({ ...item }))
}

export function demoReviewSpecialRequest(id, payload = {}) {
  const user = currentUser()
  const request = specialMedicineRequests.find((item) => item.id === id)
  if (!request) throw new Error('证明申请不存在')
  if (request.status !== 'PENDING') throw new Error('该申请已复核')
  const approved = payload.decision !== 'REJECTED'
  request.status = approved ? 'APPROVED' : 'REJECTED'
  request.reviewerName = user.displayName
  request.reviewComment = payload.comment || null
  request.reviewedAt = nowIso()

  if (!approved) {
    pushAudit({
      action: 'SPECIAL_PROOF_REVIEW',
      targetType: '特殊药品证明',
      targetName: `${request.medicineName} · ${request.profileName}`,
      result: 'REJECTED',
      detail: payload.comment || '驳回证明申请'
    })
    return { ...request }
  }

  // 复核通过后，才根据已审核的特殊药品医嘱生成正式提醒
  const prescription = prescriptions.find((item) => item.id === request.prescriptionId)
  const version = prescription?.versions.find((item) => item.versionNumber === prescription.currentVersionNumber)
  if (prescription && version) {
    prescription.status = 'ACTIVE'
    prescription.effectiveFrom = nowIso()

    /*
     * 医嘱提醒同样要查重复计划，但**不阻断**。
     * 这是医生已经复核通过的医嘱，系统去挡它就变成"系统拦医嘱"；
     * 但冲突是真实存在的（患者自己已经建过同一个药的 OTC 提醒），
     * 所以转成告警交给医生/管理员处理——静默生成才是最危险的。
     */
    const orderConflict = findPlanConflict({
      profileId: prescription.profileId,
      medicineId: version.medicineId,
      firstOffset: 0,
      lastOffset: 0
    })
    if (orderConflict) {
      alarms.push({
        id: nextId('al'),
        alarmType: 'MEDICINE_PLAN_DUPLICATED',
        alarmTypeLabel: '同一药品存在重复用药计划',
        riskLevel: 'HIGH',
        triggerUserName: currentUser().displayName,
        targetProfileName: profiles.find((item) => item.id === prescription.profileId)?.displayName || '-',
        targetMedicineName: version.medicineName,
        requestSummary: `复核通过生成医嘱提醒时，该档案已有同一药品的生效计划（${orderConflict.first} 至 ${orderConflict.last}）`,
        status: 'PENDING',
        restrictionActive: false,
        triggeredAt: nowIso(),
        actions: []
      })
    }

    reminders.push({
      id: nextId('rt'),
      planId: nextId('pl'),
      profileId: prescription.profileId,
      medicineId: version.medicineId,
      medicineName: version.medicineName,
      dosageText: version.dosageText,
      frequencyText: version.frequencyText,
      sourceType: 'SPECIAL_PROOF',
      sourceLabel: `证明申请 ${request.id} 复核通过`,
      scheduledAt: at(21, 0),
      status: 'PENDING',
      postponedUntil: null
    })
  }
  pushAudit({
    action: 'SPECIAL_PROOF_REVIEW',
    targetType: '特殊药品证明',
    targetName: `${request.medicineName} · ${request.profileName}`,
    detail: payload.comment || '证明索引与医嘱一致，同意并生成正式提醒'
  })
  return { ...request }
}

const ALARM_STATUS_BY_ACTION = {
  START_PROCESSING: 'PROCESSING',
  CLOSE: 'CLOSED',
  MARK_FALSE_POSITIVE: 'FALSE_POSITIVE',
  ESCALATE: 'ESCALATED',
  KEEP_RESTRICTED: 'PROCESSING',
  LIFT_RESTRICTION: null
}

export function demoListAlarms(params = {}) {
  return alarms
    .filter((item) => !params.status || item.status === params.status)
    .filter((item) => !params.riskLevel || item.riskLevel === params.riskLevel)
    .sort((a, b) => new Date(b.triggeredAt) - new Date(a.triggeredAt))
    .map((item) => ({ ...item, actions: item.actions.map((action) => ({ ...action })) }))
}

export function demoAlarmAction(id, payload = {}) {
  const user = currentUser()
  const alarm = alarms.find((item) => item.id === id)
  if (!alarm) throw new Error('告警不存在')
  const action = payload.action
  if (!(action in ALARM_STATUS_BY_ACTION)) throw new Error('不支持的告警处置动作')
  if (!payload.resultNote) throw new Error('请填写处置说明，供审计留痕')
  if (alarm.status === 'CLOSED' && action !== 'ESCALATE') throw new Error('已关闭的告警不能重复处置')

  const nextStatus = ALARM_STATUS_BY_ACTION[action]
  if (nextStatus) alarm.status = nextStatus
  if (action === 'ESCALATE' || action === 'KEEP_RESTRICTED') alarm.restrictionActive = true
  if (action === 'CLOSE' || action === 'MARK_FALSE_POSITIVE' || action === 'LIFT_RESTRICTION') alarm.restrictionActive = false

  alarm.actions.push({
    id: nextId('aa'),
    action,
    operatorName: user.displayName,
    resultNote: payload.resultNote,
    createdAt: nowIso()
  })
  pushAudit({
    action: 'ALARM_ACTION',
    targetType: '安全告警',
    targetName: `${alarm.id} · ${alarm.alarmTypeLabel || alarm.alarmType}`,
    detail: `${alarmActionLabels[action] || action}：${payload.resultNote}`
  })
  return { ...alarm, actions: alarm.actions.map((item) => ({ ...item })) }
}

/* -------------------------------- 审计日志 -------------------------------- */

/**
 * 管理类写操作统一留痕：谁、什么时候、对谁、做了什么、结果如何。
 * 后端实现时应由服务层在同一个事务里写入，前端这里的实现只保证演示链路完整。
 */
function pushAudit({ action, targetType, targetName, result = 'SUCCESS', detail = '' }) {
  const user = currentUser()
  auditLogs.push({
    id: nextId('au'),
    operatorName: user.displayName,
    operatorRole: (user.roles || []).join('、') || 'USER',
    action,
    targetType,
    targetName,
    result,
    detail,
    requestId: `req-demo-${String(auditLogs.length + 1).padStart(4, '0')}`,
    ip: '10.0.0.***',
    createdAt: nowIso()
  })
}

export function demoListAuditLogs(params = {}) {
  const keyword = String(params.keyword || '').trim()
  const page = Math.max(1, Number(params.page) || 1)
  const pageSize = Math.max(1, Number(params.pageSize) || 10)

  const filtered = auditLogs
    .filter((item) => !params.action || item.action === params.action)
    .filter((item) => !params.result || item.result === params.result)
    .filter((item) => !params.operatorRole || String(item.operatorRole).includes(params.operatorRole))
    .filter(
      (item) =>
        !keyword ||
        [item.operatorName, item.targetName, item.detail, item.requestId].some((text) =>
          String(text || '').includes(keyword)
        )
    )
    .sort((a, b) => new Date(b.createdAt) - new Date(a.createdAt))

  const start = (page - 1) * pageSize
  return {
    total: filtered.length,
    page,
    pageSize,
    items: filtered.slice(start, start + pageSize).map((item) => ({ ...item }))
  }
}
