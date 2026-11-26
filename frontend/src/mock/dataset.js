/**
 * 演示数据集（全部为虚构数据，不含任何真实病历、证件或联系方式）。
 * 仅在后端服务未连接或接口尚未实现时作为页面的兜底展示数据。
 */
import { reactive } from 'vue'

let counter = 0
export const nextId = (prefix) => `${prefix}-${Date.now().toString(36)}-${(counter += 1)}`

/** 生成本地时区的 ISO 字符串：dayOffset 相对今天，hour/minute 为当天时间 */
export function at(hour, minute = 0, dayOffset = 0) {
  const date = new Date()
  date.setDate(date.getDate() + dayOffset)
  date.setHours(hour, minute, 0, 0)
  return date.toISOString()
}

export const day = (dayOffset = 0) => at(12, 0, dayOffset).slice(0, 10)

export const demoAccounts = reactive([
  { id: 'u-patient', username: 'demo', password: 'demo1234', displayName: '林小雨（演示）', roles: ['USER'] },
  { id: 'u-guardian', username: 'guardian', password: 'guardian1234', displayName: '王阿姨（演示）', roles: ['USER'] },
  { id: 'u-admin', username: 'admin', password: 'admin1234', displayName: '系统管理员（演示）', roles: ['ADMIN'] }
])

export const institutions = reactive([
  { id: 'i-1', name: '演示市第一社区医院', institutionCode: 'DEMO-INST-001', status: 'ACTIVE', createdAt: at(9, 0, -30) },
  { id: 'i-2', name: '演示市第二社区医院', institutionCode: 'DEMO-INST-002', status: 'ACTIVE', createdAt: at(10, 5, -6) }
])

export const profiles = reactive([
  {
    id: 'p-self',
    profileType: 'SELF',
    displayName: '林小雨（演示）',
    birthDate: '1995-04-12',
    ownerUserId: 'u-patient',
    emergencyContactName: '王阿姨（演示）',
    emergencyContactPhoneMasked: '138****0000',
    creationReason: '本人用药档案',
    status: 'ACTIVE'
  },
  {
    id: 'p-elder',
    profileType: 'DEPENDENT',
    displayName: '林爷爷（演示）',
    birthDate: '1948-09-02',
    ownerUserId: null,
    primaryContactUserId: 'u-patient',
    emergencyContactName: '林小雨（演示）',
    emergencyContactPhoneMasked: '139****0000',
    creationReason: '家人代为照护的用药档案',
    status: 'ACTIVE'
  },
  {
    id: 'p-3',
    profileType: 'DEPENDENT',
    displayName: '陈奶奶（演示）',
    birthDate: '1942-01-18',
    ownerUserId: null,
    primaryContactUserId: 'u-guardian',
    emergencyContactName: '王阿姨（演示）',
    emergencyContactPhoneMasked: '137****0000',
    creationReason: '长期照护用药档案',
    status: 'ACTIVE'
  },
  {
    id: 'p-4',
    profileType: 'SELF',
    displayName: '吴叔（演示）',
    birthDate: '1968-06-30',
    ownerUserId: null,
    emergencyContactName: '-',
    emergencyContactPhoneMasked: '-',
    creationReason: '家庭共享的用药档案',
    status: 'ACTIVE'
  }
])

export const familyRelations = reactive([
  {
    id: 'fr-1',
    profileId: 'p-elder',
    relatedUserId: 'u-guardian',
    relatedUserName: '王阿姨（演示）',
    relationType: 'CAREGIVER',
    status: 'ACTIVE',
    confirmedAt: at(10, 0, -20),
    authorizations: ['VIEW_PROFILE', 'VIEW_REMINDERS', 'ADD_OTC_REMINDER', 'CONFIRM_MEDICATION', 'VIEW_MEDICATION_RECORDS']
  },
  {
    id: 'fr-2',
    profileId: 'p-self',
    relatedUserId: 'u-guardian',
    relatedUserName: '王阿姨（演示）',
    relationType: 'PARENT',
    status: 'ACTIVE',
    confirmedAt: at(10, 0, -30),
    authorizations: ['VIEW_PROFILE', 'VIEW_REMINDERS']
  }
])

export const familyInvitations = reactive([
  {
    id: 'fi-1',
    // 与后端一致：发起人落到具体账号 id；被邀请人接受之前为空，只留一个称呼
    inviterUserId: 'u-patient',
    inviteeUserId: null,
    inviterName: '林小雨（演示）',
    inviteeName: '王阿姨（演示）',
    profileId: 'p-elder',
    profileName: '林爷爷（演示）',
    proposedRelation: 'CAREGIVER',
    invitationCode: 'FAM-DEMO-0919',
    status: 'PENDING',
    expiresAt: at(23, 59, 3),
    createdAt: at(9, 30, -1)
  }
])

export const medicines = reactive([
  {
    id: 'm-1',
    displayName: '对乙酰氨基酚片',
    genericName: '对乙酰氨基酚',
    categoryType: 'OTC',
    categoryName: '非处方药',
    categoryVersion: 3,
    status: 'PUBLISHED',
    isSpecial: false,
    leaflet: {
      title: '对乙酰氨基酚片说明书（演示摘要）',
      versionLabel: 'v2026-01',
      reviewerName: '李文医生用户（演示）',
      publishedAt: at(9, 0, -60),
      content: '本品为解热镇痛类非处方药。用于缓解轻至中度疼痛与发热。演示摘要仅用于教学，禁止据此用药。'
    }
  },
  {
    id: 'm-2',
    displayName: '布洛芬缓释胶囊',
    genericName: '布洛芬',
    categoryType: 'OTC',
    categoryName: '非处方药',
    categoryVersion: 2,
    status: 'PUBLISHED',
    isSpecial: false,
    leaflet: {
      title: '布洛芬缓释胶囊说明书（演示摘要）',
      versionLabel: 'v2026-01',
      reviewerName: '李文医生用户（演示）',
      publishedAt: at(9, 0, -55),
      content: '本品为缓解轻至中度疼痛的非处方药。演示摘要仅用于教学演示。'
    }
  },
  {
    id: 'm-3',
    displayName: '维生素 C 咀嚼片',
    genericName: '维生素C',
    categoryType: 'OTC',
    categoryName: '非处方药',
    categoryVersion: 1,
    status: 'PUBLISHED',
    isSpecial: false,
    leaflet: {
      title: '维生素 C 咀嚼片说明书（演示摘要）',
      versionLabel: 'v2026-02',
      reviewerName: '李文医生用户（演示）',
      publishedAt: at(9, 0, -40),
      content: '本品为维生素类非处方药。演示摘要仅用于教学演示。'
    }
  },
  {
    id: 'm-4',
    displayName: '盐酸二甲双胍片',
    genericName: '盐酸二甲双胍',
    categoryType: 'PRESCRIPTION',
    categoryName: '处方药',
    categoryVersion: 4,
    status: 'PUBLISHED',
    isSpecial: false,
    leaflet: {
      title: '盐酸二甲双胍片说明书（演示摘要）',
      versionLabel: 'v2026-01',
      reviewerName: '李文医生用户（演示）',
      publishedAt: at(9, 0, -70),
      content: '本品为处方药，必须在医生开具的医嘱范围内使用。本系统只传达已审核医嘱，不提供用药建议。'
    }
  },
  {
    id: 'm-5',
    displayName: '苯磺酸氨氯地平片',
    genericName: '苯磺酸氨氯地平',
    categoryType: 'PRESCRIPTION',
    categoryName: '处方药',
    categoryVersion: 2,
    status: 'PUBLISHED',
    isSpecial: false,
    leaflet: {
      title: '苯磺酸氨氯地平片说明书（演示摘要）',
      versionLabel: 'v2026-01',
      reviewerName: '李文医生用户（演示）',
      publishedAt: at(9, 0, -68),
      content: '本品为处方药，剂量与频次以医生医嘱为准，本系统不提供剂量调整建议。'
    }
  },
  {
    id: 'm-6',
    displayName: '复方镇静片（演示虚构药品）',
    genericName: '复方镇静片（虚构）',
    categoryType: 'SPECIAL',
    categoryName: '特殊管理药品',
    categoryVersion: 1,
    status: 'PUBLISHED',
    isSpecial: true,
    specialBasis: '校内教学演示使用的虚构特殊药品分类，不代表任何真实监管目录。',
    leaflet: {
      title: '复方镇静片说明书（演示摘要）',
      versionLabel: 'v2026-03',
      reviewerName: '李文医生用户（演示）',
      publishedAt: at(9, 0, -20),
      content: '本品在演示数据中被标记为特殊管理药品：必须存在有效医嘱并通过证明复核，才可由系统生成用药提醒。'
    }
  }
])

export const prescriptions = reactive([
  {
    id: 'rx-1',
    profileId: 'p-self',
    profileName: '林小雨（演示）',
    doctorId: 'd-1',
    doctorName: '张明医生（演示）',
    institutionId: 'i-1',
    institutionName: '演示市第一社区医院',
    status: 'ACTIVE',
    currentVersionNumber: 1,
    effectiveFrom: at(8, 0, -10),
    effectiveTo: at(23, 59, 20),
    createdAt: at(9, 10, -12),
    versions: [
      {
        id: 'rxv-1',
        versionNumber: 1,
        medicineId: 'm-4',
        medicineName: '盐酸二甲双胍片',
        dosageText: '每次 0.5g（1 片）',
        frequencyText: '每日 2 次，早晚餐后',
        durationDays: 30,
        notes: '演示医嘱：请按已审核医嘱执行，系统不提供剂量调整建议。',
        createdBy: 'u-doctor',
        createdAt: at(9, 10, -12)
      }
    ],
    reviews: [
      { id: 'rxr-1', decision: 'APPROVED', reviewerName: '李文医生用户（演示）', opinion: '演示审核通过', reviewedAt: at(10, 0, -11) }
    ]
  },
  {
    id: 'rx-2',
    profileId: 'p-3',
    profileName: '陈奶奶（演示）',
    doctorId: 'd-1',
    doctorName: '张明医生（演示）',
    institutionId: 'i-1',
    institutionName: '演示市第一社区医院',
    status: 'PENDING_REVIEW',
    currentVersionNumber: 1,
    effectiveFrom: null,
    effectiveTo: null,
    createdAt: at(15, 20, -2),
    versions: [
      {
        id: 'rxv-2',
        versionNumber: 1,
        medicineId: 'm-5',
        medicineName: '苯磺酸氨氯地平片',
        dosageText: '每次 5mg（1 片）',
        frequencyText: '每日 1 次，早餐后',
        durationDays: null,
        notes: '演示医嘱草稿，等待医生用户独立审核。',
        createdBy: 'u-doctor',
        createdAt: at(15, 20, -2)
      }
    ],
    reviews: []
  },
  {
    id: 'rx-3',
    profileId: 'p-elder',
    profileName: '林爷爷（演示）',
    doctorId: 'd-1',
    doctorName: '张明医生（演示）',
    institutionId: 'i-1',
    institutionName: '演示市第一社区医院',
    status: 'PENDING_EFFECTIVE',
    currentVersionNumber: 1,
    effectiveFrom: null,
    effectiveTo: null,
    createdAt: at(11, 0, -2),
    versions: [
      {
        id: 'rxv-3',
        versionNumber: 1,
        medicineId: 'm-6',
        medicineName: '复方镇静片（演示虚构药品）',
        dosageText: '按已审核医嘱执行（演示值）',
        frequencyText: '每日 1 次，睡前',
        durationDays: 14,
        notes: '特殊管理药品：需监护人提交证明并通过管理员复核后，系统才生成正式提醒。',
        createdBy: 'u-doctor',
        createdAt: at(11, 0, -2)
      }
    ],
    reviews: [
      { id: 'rxr-2', decision: 'APPROVED', reviewerName: '李文医生用户（演示）', opinion: '演示审核通过，等待证明复核', reviewedAt: at(12, 0, -2) }
    ]
  }
])

export const reminders = reactive([
  {
    id: 'rt-1',
    planId: 'pl-1',
    profileId: 'p-self',
    medicineId: 'm-4',
    medicineName: '盐酸二甲双胍片',
    dosageText: '每次 0.5g（1 片）',
    frequencyText: '每日 2 次，早晚餐后',
    sourceType: 'DOCTOR_PRESCRIPTION',
    sourceLabel: '医生医嘱 rx-1',
    scheduledAt: at(8, 0),
    status: 'COMPLETED',
    postponedUntil: null
  },
  {
    id: 'rt-2',
    planId: 'pl-1',
    profileId: 'p-self',
    medicineId: 'm-4',
    medicineName: '盐酸二甲双胍片',
    dosageText: '每次 0.5g（1 片）',
    frequencyText: '每日 2 次，早晚餐后',
    sourceType: 'DOCTOR_PRESCRIPTION',
    sourceLabel: '医生医嘱 rx-1',
    scheduledAt: at(19, 0),
    status: 'PENDING',
    postponedUntil: null
  },
  {
    id: 'rt-3',
    planId: 'pl-2',
    profileId: 'p-self',
    medicineId: 'm-3',
    medicineName: '维生素 C 咀嚼片',
    dosageText: '每次 1 片',
    frequencyText: '每日 1 次',
    sourceType: 'SELF_OTC',
    sourceLabel: '本人添加的 OTC 提醒',
    scheduledAt: at(12, 30),
    status: 'PENDING',
    postponedUntil: null
  },
  {
    id: 'rt-4',
    planId: 'pl-3',
    profileId: 'p-elder',
    medicineId: 'm-1',
    medicineName: '对乙酰氨基酚片',
    dosageText: '每次 1 片',
    frequencyText: '每日 3 次',
    sourceType: 'GUARDIAN_OTC',
    sourceLabel: '监护人王阿姨（演示）添加的 OTC 提醒',
    scheduledAt: at(9, 0),
    status: 'MISSED',
    postponedUntil: null
  },
  {
    id: 'rt-5',
    planId: 'pl-3',
    profileId: 'p-elder',
    medicineId: 'm-1',
    medicineName: '对乙酰氨基酚片',
    dosageText: '每次 1 片',
    frequencyText: '每日 3 次',
    sourceType: 'GUARDIAN_OTC',
    sourceLabel: '监护人王阿姨（演示）添加的 OTC 提醒',
    scheduledAt: at(21, 0),
    status: 'PENDING',
    postponedUntil: null
  },
  {
    id: 'rt-6',
    planId: 'pl-1',
    profileId: 'p-self',
    medicineId: 'm-4',
    medicineName: '盐酸二甲双胍片',
    dosageText: '每次 0.5g（1 片）',
    frequencyText: '每日 2 次，早晚餐后',
    sourceType: 'DOCTOR_PRESCRIPTION',
    sourceLabel: '医生医嘱 rx-1',
    scheduledAt: at(8, 0, -1),
    status: 'COMPLETED',
    postponedUntil: null
  }
])

export const medicationRecords = reactive([
  {
    id: 'mr-1',
    reminderTaskId: 'rt-6',
    profileId: 'p-self',
    medicineName: '盐酸二甲双胍片',
    action: 'TAKEN',
    actorName: '林小雨（演示）',
    actorRole: 'USER',
    actualAt: at(8, 3, -1),
    note: null
  },
  {
    id: 'mr-2',
    reminderTaskId: 'rt-1',
    profileId: 'p-self',
    medicineName: '盐酸二甲双胍片',
    action: 'TAKEN',
    actorName: '林小雨（演示）',
    actorRole: 'USER',
    actualAt: at(8, 5),
    note: null
  },
  {
    id: 'mr-3',
    reminderTaskId: 'rt-4',
    profileId: 'p-elder',
    medicineName: '对乙酰氨基酚片',
    action: 'MISSED',
    actorName: '系统调度（演示）',
    actorRole: 'SYSTEM',
    actualAt: at(10, 0),
    note: '超过计划时间未确认，系统记录漏服'
  }
])

/* ------------------------------ 历史演示数据 ------------------------------ */

/**
 * 回填过去三周的每日提醒任务与对应服药记录。
 *
 * 为什么需要：提醒任务只在"创建当天"生成，所以除了今天，其他日期在数据里是空的，
 * 服药日历就没有内容可展示。这里按现有计划把每一天补出来，让日历能看到真实的服药周期。
 *
 * 两点刻意的取舍：
 * 1. 用固定的取模规则而不是 Math.random()——设计基线要求使用固定虚构数据，
 *    随机数会导致每次刷新看到的日历都不一样，无法演示也无法复核。
 * 2. 只补历史、不补未来——未来任务会进入"待办提醒"列表，改变提醒页现有行为，
 *    而日历展示历史足以回答"我的服药周期怎么样"。
 *
 * 这些历史任务不会出现在提醒页：demoListReminders 只返回今天及以后的任务。
 */
const HISTORY_DAYS = 21

/** 取本地日期（scheduledAt 是 UTC ISO 串，直接 slice 会得到 UTC 日期，在 UTC+8 会错位） */
export const localDay = (value) => {
  const date = new Date(value)
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
}

/** 在计划时间上加若干分钟作为实际服药时间 */
const atWithDelay = (hour, minute, dayOffset, delay) => {
  const total = hour * 60 + minute + delay
  return at(Math.floor((total / 60) % 24), total % 60, dayOffset)
}

function backfillHistory() {
  const actorByProfile = new Map()
  profiles.forEach((profile) => {
    const accountId = profile.ownerUserId || profile.primaryContactUserId
    const account = demoAccounts.find((item) => item.id === accountId)
    actorByProfile.set(profile.id, {
      name: account?.displayName || '演示用户',
      role: (account?.roles || ['USER'])[0]
    })
  })

  // 用"今天已有的任务"反推每个计划的每日时间点
  const today = day(0)
  const planSlots = new Map()
  reminders
    .filter((task) => localDay(task.scheduledAt) === today)
    .forEach((task) => {
      if (!planSlots.has(task.planId)) planSlots.set(task.planId, [])
      planSlots.get(task.planId).push(task)
    })

  // 已存在的 计划+日期+时间 组合，避免与手写数据（如昨天那条）重复
  const taken = new Set(
    reminders.map((task) => {
      const date = new Date(task.scheduledAt)
      return `${task.planId}|${localDay(task.scheduledAt)}|${date.getHours()}:${date.getMinutes()}`
    })
  )

  let planIndex = 0
  planSlots.forEach((slots) => {
    planIndex += 1
    const ordered = [...slots].sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
    const actor = actorByProfile.get(ordered[0].profileId) || { name: '演示用户', role: 'USER' }

    for (let offset = -1; offset >= -HISTORY_DAYS; offset -= 1) {
      ordered.forEach((slot, slotIndex) => {
        const scheduled = new Date(slot.scheduledAt)
        const hour = scheduled.getHours()
        const minute = scheduled.getMinutes()
        const key = `${slot.planId}|${day(offset)}|${hour}:${minute}`
        if (taken.has(key)) return
        taken.add(key)

        // 固定规则决定这次是按时服用、漏服还是跳过：约 80% / 14% / 6%
        const roll = (planIndex * 31 + Math.abs(offset) * 17 + slotIndex * 7) % 100
        const status = roll < 6 ? 'SKIPPED' : roll < 20 ? 'MISSED' : 'COMPLETED'
        const taskId = `rt-h${planIndex}-${Math.abs(offset)}-${slotIndex + 1}`

        reminders.push({
          id: taskId,
          planId: slot.planId,
          profileId: slot.profileId,
          medicineId: slot.medicineId,
          medicineName: slot.medicineName,
          dosageText: slot.dosageText,
          frequencyText: slot.frequencyText,
          sourceType: slot.sourceType,
          sourceLabel: slot.sourceLabel,
          scheduledAt: at(hour, minute, offset),
          status,
          postponedUntil: null
        })

        const delay = 3 + (roll % 9)
        medicationRecords.push({
          id: `mr-h${planIndex}-${Math.abs(offset)}-${slotIndex + 1}`,
          reminderTaskId: taskId,
          profileId: slot.profileId,
          medicineName: slot.medicineName,
          action: status === 'COMPLETED' ? 'TAKEN' : status,
          actorName: actor.name,
          actorRole: actor.role,
          actualAt: atWithDelay(hour, minute, offset, delay),
          note:
            status === 'COMPLETED'
              ? null
              : status === 'MISSED'
                ? '超过计划时间未确认，系统代为记录漏服'
                : '当日该时间点不适用，记为跳过（不计入漏服）'
        })
      })
    }
  })
}

backfillHistory()

export const doctorProfiles = reactive([
  {
    id: 'd-1',
    userId: 'u-doctor',
    realName: '张明（演示）',
    department: '全科医学科',
    title: '主治医师',
    credentialNumberMasked: '1101****2345',
    // 申请时选定的身份：资质通过后也不会再变，除非申请被驳回后重新提交
    applyRole: 'DOCTOR',
    status: 'APPROVED',
    validFrom: day(-180),
    validTo: day(180),
    institutions: [
      { id: 'db-1', institutionId: 'i-1', institutionName: '演示市第一社区医院', isPrimary: true, status: 'APPROVED' }
    ]
  },
  {
    id: 'd-2',
    userId: 'u-review',
    realName: '李文（演示）',
    department: '临床药学',
    title: '副主任医师',
    credentialNumberMasked: '1102****6789',
    applyRole: 'DOCTOR',
    status: 'APPROVED',
    validFrom: day(-200),
    validTo: day(160),
    institutions: [
      { id: 'db-2', institutionId: 'i-1', institutionName: '演示市第一社区医院', isPrimary: true, status: 'APPROVED' }
    ]
  }
])

export const doctorReviews = reactive([
  {
    id: 'dr-1',
    applicantName: '赵晓（演示）',
    institutionName: '演示市第二社区医院',
    department: '儿科',
    title: '住院医师',
    credentialNumberMasked: '1103****1122',
    applyRole: 'DOCTOR',
    status: 'PENDING',
    submittedAt: at(11, 20, -2)
  },
  {
    id: 'dr-2',
    applicantName: '周航（演示）',
    institutionName: '演示市第一社区医院',
    department: '内科',
    title: '医师',
    credentialNumberMasked: '1104****3344',
    applyRole: 'DOCTOR',
    status: 'PENDING',
    submittedAt: at(16, 40, -1)
  }
])

export const patientDoctorRelations = reactive([
  {
    id: 'pdr-1',
    profileId: 'p-elder',
    profileName: '林爷爷（演示）',
    doctorId: 'd-1',
    doctorName: '张明医生（演示）',
    applicantName: '林小雨（演示）',
    relationType: 'PATIENT_REQUEST',
    status: 'ACTIVE',
    requestedAt: at(14, 30, -6),
    confirmedAt: at(9, 0, -5)
  },
  {
    id: 'pdr-2',
    profileId: 'p-3',
    profileName: '陈奶奶（演示）',
    doctorId: 'd-1',
    doctorName: '张明医生（演示）',
    applicantName: '王阿姨（演示）',
    relationType: 'AUTH_CODE',
    status: 'ACTIVE',
    requestedAt: at(10, 0, -12),
    confirmedAt: at(10, 20, -12)
  },
  {
    id: 'pdr-3',
    profileId: 'p-4',
    profileName: '吴叔（演示）',
    doctorId: 'd-1',
    doctorName: '张明医生（演示）',
    applicantName: '吴叔（演示）',
    relationType: 'PATIENT_REQUEST',
    status: 'PENDING',
    requestedAt: at(9, 15, -1),
    confirmedAt: null
  }
])

export const specialMedicineRequests = reactive([
  {
    id: 'smr-1',
    profileId: 'p-elder',
    profileName: '林爷爷（演示）',
    applicantName: '王阿姨（演示）',
    prescriptionId: 'rx-3',
    medicineName: '复方镇静片（演示虚构药品）',
    proofFileKey: 'proof/demo-****-01.pdf',
    proofFileHash: 'DEMO-HASH-****',
    statedInstitutionName: '演示市第一社区医院',
    statedDoctorName: '张明（演示）',
    statedEffectiveTo: at(23, 59, 15),
    status: 'PENDING',
    reviewerName: null,
    reviewComment: null,
    reviewedAt: null,
    createdAt: at(17, 5, -1)
  }
])

export const alarms = reactive([
  {
    id: 'al-1',
    alarmType: 'UNAUTHORIZED_WRITE_ATTEMPT',
    alarmTypeLabel: '越权写入尝试',
    riskLevel: 'HIGH',
    triggerUserName: '未知账号（演示）',
    targetProfileName: '林爷爷（演示）',
    targetMedicineName: null,
    requestSummary: '尝试在无照护授权的情况下写入用药提醒',
    status: 'PENDING',
    restrictionActive: true,
    triggeredAt: at(7, 40),
    actions: []
  },
  {
    id: 'al-2',
    alarmType: 'SPECIAL_MEDICINE_PROOF_INCOMPLETE',
    alarmTypeLabel: '特殊药品证明信息不完整',
    riskLevel: 'MEDIUM',
    triggerUserName: '王阿姨（演示）',
    targetProfileName: '林爷爷（演示）',
    targetMedicineName: '复方镇静片（演示虚构药品）',
    requestSummary: '证明索引与医嘱机构信息存在不一致项',
    status: 'PROCESSING',
    restrictionActive: false,
    triggeredAt: at(17, 10, -1),
    actions: [
      { id: 'aa-1', action: 'START_PROCESSING', operatorName: '系统管理员（演示）', resultNote: '已开始核对证明与医嘱信息', createdAt: at(17, 30, -1) }
    ]
  },
  {
    id: 'al-3',
    alarmType: 'SPECIAL_MEDICINE_SELF_INPUT_BLOCKED',
    alarmTypeLabel: '普通用户输入特殊药品被阻止',
    riskLevel: 'LOW',
    triggerUserName: '林小雨（演示）',
    targetProfileName: '林小雨（演示）',
    targetMedicineName: '复方镇静片（演示虚构药品）',
    requestSummary: '普通用户尝试添加特殊药品提醒，前端即时提示并阻止提交',
    status: 'CLOSED',
    restrictionActive: false,
    triggeredAt: at(11, 5, -3),
    actions: [
      { id: 'aa-2', action: 'CLOSE', operatorName: '系统管理员（演示）', resultNote: '已确认为用户误操作并完成提示', createdAt: at(12, 0, -3) }
    ]
  }
])

export const aiConversations = reactive([
  {
    id: 'conv-1',
    requesterId: 'u-patient',
    profileId: 'p-self',
    profileName: '林小雨（演示）',
    provider: 'EXTERNAL_API',
    status: 'ACTIVE',
    createdAt: at(12, 40),
    messages: [
      { id: 'am-1', role: 'USER', content: '我今天有哪些药需要吃？', createdAt: at(12, 40) },
      {
        id: 'am-2',
        role: 'ASSISTANT',
        content: '根据你当前档案中已审核的医嘱与提醒，今天有 3 条用药提醒：08:00 与 19:00 为盐酸二甲双胍片（每次 0.5g，每日 2 次），12:30 为你自行添加的维生素 C 咀嚼片提醒。以上信息只做提醒传达，不构成用药建议。',
        refusalReason: null,
        createdAt: at(12, 41),
        citations: [
          { id: 'ac-1', sourceType: 'PRESCRIPTION', sourceTitle: '医嘱 rx-1（张明医生·演示）', sourceVersion: 'v1', reviewerName: '李文医生用户（演示）', excerpt: '每次 0.5g（1 片），每日 2 次，早晚餐后' },
          { id: 'ac-2', sourceType: 'LEAFLET', sourceTitle: '盐酸二甲双胍片说明书（演示摘要）', sourceVersion: 'v2026-01', reviewerName: '李文医生用户（演示）', excerpt: '本品为处方药，必须在医生开具的医嘱范围内使用' }
        ]
      }
    ]
  }
])

export const alarmActionsCatalog = ['START_PROCESSING', 'CLOSE', 'MARK_FALSE_POSITIVE', 'ESCALATE', 'KEEP_RESTRICTED', 'LIFT_RESTRICTION']
export const alarmActionLabels = {
  START_PROCESSING: '开始处理',
  CLOSE: '关闭告警',
  MARK_FALSE_POSITIVE: '标记误报',
  ESCALATE: '升级处理',
  KEEP_RESTRICTED: '保持限制',
  LIFT_RESTRICTION: '解除限制'
}

/* -------------------------------- 审计日志 -------------------------------- */

/**
 * 审计动作字典。
 * MEDICINE_CATEGORY_UPDATE 为设计文档要求但尚未实现的动作（药品分类版本维护页未做），
 * 这里先保留字典项，等该模块落地后即可直接使用，不需要再改前端文案。
 */
export const auditActionLabels = {
  LOGIN: '登录',
  LOGOUT: '退出登录',
  PROFILE_UPDATE: '修改用药档案',
  REMINDER_PLAN_UPDATE: '修改提醒计划',
  REMINDER_PERIOD_UPDATE: '调整用药周期',
  REMINDER_PLAN_MEDICINE_UPDATE: '修改提醒药品',
  REMINDER_PLAN_DELETE: '删除用药计划',
  REMINDER_POSTPONE_CANCEL: '取消延后',
  REMINDER_TASK_UPDATE: '调整单条提醒',
  DOCTOR_REVIEW_APPROVE: '通过医生资质',
  DOCTOR_REVIEW_REJECT: '驳回医生资质',
  SPECIAL_PROOF_REVIEW: '复核特殊药品证明',
  ALARM_ACTION: '处置安全告警',
  INSTITUTION_CREATE: '新增医疗机构',
  USER_PASSWORD_RESET: '重置用户密码',
  ADMIN_USER_CLOSE: '管理员注销账号',
  TEST_USER_CREATE: '创建测试用户',
  TEST_USER_PASSWORD_SET: '设置测试密码',
  PASSWORD_RESET_DISMISSED: '忽略重置申请',
  MEDICINE_CATEGORY_UPDATE: '维护药品分类',
  AI_ASK: '调用受控问答',
  PERMISSION_DENIED: '越权访问被拒绝'
}

export const auditResultLabels = {
  SUCCESS: '成功',
  REJECTED: '已驳回',
  DENIED: '被拒绝',
  FAILED: '失败'
}

/**
 * 审计日志（虚构数据）。
 * 只记录"谁、什么时候、对谁、做了什么、结果如何"，
 * 不记录任何真实证件影像、病历正文或完整联系方式。
 * 对应后端接口 GET /admin/audit-logs 尚未实现，页面走这里的兜底数据。
 */
export const auditLogs = reactive([
  {
    id: 'au-1',
    operatorName: '系统管理员（演示）',
    operatorRole: 'ADMIN',
    action: 'TEST_USER_CREATE',
    targetType: '账号',
    targetName: 'demo_test（演示）',
    result: 'SUCCESS',
    detail: '创建测试账号，用于学期功能验收',
    requestId: 'req-demo-0001',
    ip: '10.0.0.***',
    createdAt: at(9, 42, -6)
  },
  {
    id: 'au-2',
    operatorName: '系统管理员（演示）',
    operatorRole: 'ADMIN',
    action: 'USER_PASSWORD_RESET',
    targetType: '账号',
    targetName: 'demo（演示）',
    result: 'SUCCESS',
    detail: '按用户申请重置为初始密码，首次登录需改密',
    requestId: 'req-demo-0002',
    ip: '10.0.0.***',
    createdAt: at(10, 5, -6)
  },
  {
    id: 'au-3',
    operatorName: '普通用户（演示）',
    operatorRole: 'USER',
    action: 'PERMISSION_DENIED',
    targetType: '管理后台',
    targetName: '/admin/users',
    result: 'DENIED',
    detail: '非管理员账号请求管理员接口，已由后端 403 拦截',
    requestId: 'req-demo-0003',
    ip: '10.0.0.***',
    createdAt: at(14, 12, -5)
  },
  {
    id: 'au-4',
    operatorName: '系统管理员（演示）',
    operatorRole: 'ADMIN',
    action: 'ALARM_ACTION',
    targetType: '安全告警',
    targetName: 'al-3 · 普通用户输入特殊药品被阻止',
    result: 'SUCCESS',
    detail: '已确认为用户误操作并完成提示',
    requestId: 'req-demo-0004',
    ip: '10.0.0.***',
    createdAt: at(12, 0, -3)
  },
  {
    id: 'au-5',
    operatorName: '王阿姨（演示）',
    operatorRole: 'USER',
    action: 'LOGIN',
    targetType: '账号',
    targetName: 'guardian',
    result: 'SUCCESS',
    detail: '密码校验通过，签发 JWT',
    requestId: 'req-demo-0005',
    ip: '10.0.0.***',
    createdAt: at(16, 55, -1)
  },
  {
    id: 'au-6',
    operatorName: '系统管理员（演示）',
    operatorRole: 'ADMIN',
    action: 'ALARM_ACTION',
    targetType: '安全告警',
    targetName: 'al-2 · 特殊药品证明信息不完整',
    result: 'SUCCESS',
    detail: '已开始核对证明与医嘱信息',
    requestId: 'req-demo-0006',
    ip: '10.0.0.***',
    createdAt: at(17, 30, -1)
  },
  {
    id: 'au-7',
    operatorName: '林小雨（演示）',
    operatorRole: 'USER',
    action: 'AI_ASK',
    targetType: '受控问答',
    targetName: '我可以把药量加大一倍吗？',
    result: 'DENIED',
    detail: '命中安全边界（剂量调整），直接拒答且未调用模型',
    requestId: 'req-demo-0007',
    ip: '10.0.0.***',
    createdAt: at(11, 20, -1)
  },
  {
    id: 'au-8',
    operatorName: '系统管理员（演示）',
    operatorRole: 'ADMIN',
    action: 'LOGOUT',
    targetType: '账号',
    targetName: 'admin',
    result: 'SUCCESS',
    detail: '退出登录，令牌失效（后端令牌撤销表在第二阶段启用）',
    requestId: 'req-demo-0008',
    ip: '10.0.0.***',
    createdAt: at(18, 5, -2)
  }
])
