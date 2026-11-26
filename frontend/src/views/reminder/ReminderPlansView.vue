<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import MedicinePicker from '../../components/MedicinePicker.vue'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import { deleteReminderPlan, updateReminderPlan, updateReminderPlanCycle, updateReminderPlanMedicine } from '../../api/reminders'
import { buildReminderPlans, reminderPlanDraft } from '../../utils/reminderPlans'
import { MAX_INTERVAL_DAYS, doseDayCount, intervalLabel } from '../../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const profiles = useProfileStore()
const reminders = useReminderStore()
const loading = ref(true)
const failed = ref(false)
const busy = ref(false)
const selectedId = ref('')
const showMedicine = ref(false)
const medicinePlanId = ref('')
const plans = computed(() => buildReminderPlans(reminders.items, auth.profileId))
const selected = computed(() => plans.value.find(plan => plan.id === selectedId.value) || null)
const form = reactive(reminderPlanDraft(null))
const baseline = ref('')
const dirty = computed(() => baseline.value && JSON.stringify(form) !== baseline.value)
let loadVersion = 0
let alive = true

/* -------- 从提醒详情跳进来：选中对应计划，并定位到要调整的模块 -------- */

/**
 * 详情页的四个计划级入口不再各自弹表单，而是带 plan/focus 跳到这里：
 * focus 属于白名单，避免 URL 里塞进任意值导致"滚到不存在的位置"。
 */
const PLAN_SECTIONS = ['times', 'cycle', 'medicine', 'delete']
const requestedPlanId = computed(() => String(route.query.plan || ''))
const focusSection = computed(() =>
  PLAN_SECTIONS.includes(String(route.query.focus)) ? String(route.query.focus) : ''
)
const missingPlan = ref('')
const highlight = ref('')
let highlightTimer = null
/**
 * 深链只在进入页面时生效一次。
 * 否则保存后触发的 load() 会再次读到 URL 里的 plan，把用户刚切换到的计划又换回去。
 */
const deepLinkPending = ref(true)

const resetForm = () => {
  Object.assign(form, reminderPlanDraft(selected.value))
  baseline.value = JSON.stringify(form)
}
watch(selectedId, resetForm, { flush: 'sync' })
watch(() => auth.profileId, () => {
  selectedId.value = ''
  showMedicine.value = false
  load()
})
onUnmounted(() => { alive = false; loadVersion++; clearTimeout(highlightTimer) })

async function load() {
  const version = ++loadVersion
  loading.value = true
  failed.value = false
  try {
    await profiles.ensure()
    await reminders.load(true)
    if (!alive || version !== loadVersion) return
    // 从详情页带过来的计划优先：用户点的就是那一份，不能因为排序把它换成"计划 1"
    const requested = deepLinkPending.value ? requestedPlanId.value : ''
    deepLinkPending.value = false
    if (requested && plans.value.some(plan => plan.id === requested)) {
      selectedId.value = requested
      missingPlan.value = ''
    } else if (requested) {
      // 计划可能已结束、已删除，或所有任务都已确认——提示后回退到第一份可调整计划
      missingPlan.value = requested
      if (!plans.value.some(plan => plan.id === selectedId.value)) selectedId.value = plans.value[0]?.id || ''
    } else if (!plans.value.some(plan => plan.id === selectedId.value)) {
      selectedId.value = plans.value[0]?.id || ''
    }
    resetForm()
  } catch (error) {
    if (alive && version === loadVersion) failed.value = true
  } finally {
    if (alive && version === loadVersion) {
      loading.value = false
      // 必须等 loading 关掉再滚：目标模块在 skeleton 期间还不存在
      await nextTick()
      scrollToFocus()
    }
  }
}
onMounted(load)

/** 定位到详情页点进来的那个模块，短暂高亮，避免用户还要自己找 */
const scrollToFocus = async () => {
  if (!focusSection.value || !selected.value || loading.value || missingPlan.value) return
  await nextTick()
  const target = document.getElementById(`plan-section-${focusSection.value}`)
  if (!target) return
  // 顶部导航是吸顶的，scrollIntoView 会把目标顶到它后面，
  // 所以手动减去导航栏高度，让模块标题正好露在导航栏下方。
  const nav = document.querySelector('.plans-page .van-nav-bar')
  const offset = (nav?.offsetHeight || 0) + 8
  window.scrollTo({ top: Math.max(0, window.scrollY + target.getBoundingClientRect().top - offset), behavior: 'smooth' })
  highlight.value = focusSection.value
  clearTimeout(highlightTimer)
  highlightTimer = setTimeout(() => { highlight.value = '' }, 2400)
}

watch(() => [route.query.plan, route.query.focus], async () => {
  const requested = requestedPlanId.value
  if (!requested) { missingPlan.value = ''; return }
  if (loading.value) return
  if (plans.value.some(plan => plan.id === requested)) {
    selectedId.value = requested
    missingPlan.value = ''
    deepLinkPending.value = false
    await scrollToFocus()
  } else {
    deepLinkPending.value = false
    missingPlan.value = requested
  }
})

const confirmDiscard = async () => {
  if (!dirty.value) return true
  try {
    await showConfirmDialog({ title: '放弃未保存的调整？', message: '切换后，当前计划尚未保存的编辑会被清除。', confirmButtonText: '放弃修改' })
    return true
  } catch { return false }
}
const beforePlanChange = async () => !busy.value && await confirmDiscard()

const periodText = computed(() => {
  const plan = selected.value
  if (!plan?.startDate) return '未设置开始日期'
  if (!plan.durationDays) return `${plan.startDate} 起 · 长期计划 · ${intervalLabel(plan.intervalDays)}`
  const end = new Date(`${plan.startDate}T12:00:00`)
  end.setDate(end.getDate() + plan.durationDays - 1)
  const date = `${end.getFullYear()}-${String(end.getMonth() + 1).padStart(2, '0')}-${String(end.getDate()).padStart(2, '0')}`
  return `${plan.startDate} 至 ${date} · 共 ${plan.durationDays} 天 · ${intervalLabel(plan.intervalDays)}`
})

/**
 * 周期改动在保存前就要看得见：只给两个数字输入框的话，
 * 「共几天、到哪天、几个服药日」全靠用户自己算，改错只能保存后才发现。
 */
const cyclePreview = computed(() => {
  const plan = selected.value
  const durationDays = Number(form.durationDays)
  const intervalDays = Number(form.intervalDays)
  if (!plan?.startDate) return ''
  if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 365) return ''
  if (!Number.isInteger(intervalDays) || intervalDays < 1 || intervalDays > MAX_INTERVAL_DAYS) return ''
  const start = new Date(`${plan.startDate}T12:00:00`)
  const end = new Date(start)
  end.setDate(end.getDate() + durationDays - 1)
  const text = (date) => `${date.getMonth() + 1} 月 ${date.getDate()} 日`
  return `${text(start)} 起共 ${durationDays} 天，至 ${text(end)}；${intervalLabel(intervalDays)}服药，共 ${doseDayCount(durationDays, intervalDays)} 个服药日`
})

/** 说清这次调整会补出还是取消提醒，而不是让用户点保存后再猜发生了什么 */
const cycleImpact = computed(() => {
  const plan = selected.value
  if (!plan) return ''
  const durationDays = Number(form.durationDays)
  const intervalDays = Number(form.intervalDays)
  const parts = []
  if (plan.durationDays && Number.isInteger(durationDays) && durationDays !== plan.durationDays) {
    parts.push(durationDays > plan.durationDays
      ? `周期延长 ${durationDays - plan.durationDays} 天`
      : `周期缩短 ${plan.durationDays - durationDays} 天`)
  }
  const oldInterval = Math.max(1, Math.round(Number(plan.intervalDays) || 1))
  if (Number.isInteger(intervalDays) && intervalDays !== oldInterval) {
    parts.push(`服药间隔由「${intervalLabel(oldInterval)}」改为「${intervalLabel(intervalDays)}」，服药日${intervalDays > oldInterval ? '减少' : '增加'}`)
  }
  if (!parts.length) return '周期与服药间隔都没有变化。'
  return `${parts.join('；')}；待服药提醒会按新周期补出或取消，已确认、漏服或跳过的记录会保留。`
})

// 操作开始时固定计划编号，异步确认及刷新不能将操作移到另一个标签。
const run = async (operation, successText, preserve = '') => {
  if (busy.value || loading.value || !selected.value?.editable) return
  const plan = { ...selected.value }
  const draft = { ...form, times: [...form.times] }
  const profileId = auth.profileId
  const token = auth.token
  const current = () => alive && auth.token === token && auth.profileId === profileId && selectedId.value === plan.id
  busy.value = true
  try {
    const result = await operation(plan, current)
    if (result === false || !current()) return
    showSuccessToast(result?.changed === false ? '内容没有变化' : successText)
    await load()
    if (current() && preserve === 'cycle') {
      form.durationDays = draft.durationDays
      form.intervalDays = draft.intervalDays
    } else if (current() && preserve === 'times') {
      form.times = draft.times
      form.dosageText = draft.dosageText
    }
  } catch (error) {
    // 请求层统一提示，保留当前编辑便于修正。
  } finally {
    if (alive) busy.value = false
  }
}

const saveTimes = () => {
  const times = [...form.times]
  if (!times.length || times.some(time => !/^\d{2}:\d{2}$/.test(time)) || new Set(times).size !== times.length) {
    showToast('请设置完整且不重复的服药时间')
    return
  }
  const dosageText = form.dosageText.trim()
  run(plan => updateReminderPlan(plan.id, { times, dosageText }), '服药时间与说明已更新', 'cycle')
}
const saveCycle = () => {
  const durationDays = Number(form.durationDays)
  const intervalDays = Number(form.intervalDays)
  if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 365 || !Number.isInteger(intervalDays) || intervalDays < 1 || intervalDays > MAX_INTERVAL_DAYS) {
    showToast(`持续天数须为 1～365，服药间隔须为 1～${MAX_INTERVAL_DAYS} 天`)
    return
  }
  run(plan => updateReminderPlanCycle(plan.id, { durationDays, intervalDays }), '用药周期已更新', 'times')
}
const addTime = () => {
  if (busy.value || form.times.length >= 4) return
  form.times.push(['08:00', '12:00', '18:00', '21:00'].find(time => !form.times.includes(time)) || '08:00')
}
const openMedicine = async () => {
  if (busy.value || !selected.value?.editable || !await confirmDiscard()) return
  resetForm()
  medicinePlanId.value = selectedId.value
  showMedicine.value = true
}
const changeMedicine = medicine => {
  if (selectedId.value !== medicinePlanId.value) return
  run(async (plan, current) => {
    try {
      await showConfirmDialog({ title: '确认更换药品', message: `仅将当前计划「${plan.medicineName}」更换为「${medicine.displayName}」，其他计划和历史服药记录保留。` })
    } catch { return false }
    if (!current()) return false
    return updateReminderPlanMedicine(plan.id, { medicineId: medicine.id })
  }, '当前计划药品已更新')
}
const removePlan = () => run(async (plan, current) => {
  try {
    await showConfirmDialog({
      title: '删除当前计划',
      message: `仅删除「${plan.medicineName}」这份计划，作废其尚未确认的 ${plan.pendingCount} 剂提醒。历史记录及其他计划保留。`,
      confirmButtonText: '确认删除',
      confirmButtonColor: '#ee0a24'
    })
  } catch { return false }
  if (!current()) return false
  return deleteReminderPlan(plan.id)
}, '当前计划已删除')
</script>

<template>
  <div class="page page--plain plans-page">
    <AppNav title="调整计划" />
    <div class="content">
      <div class="plans-intro">
        <h2>{{ profiles.current?.displayName || '当前档案' }}的用药计划</h2>
        <p class="muted small">通过标签选择计划。每次调整只作用于当前选中的计划。</p>
      </div>
      <van-skeleton v-if="loading" title :row="6" class="plans-loading" />
      <div v-else-if="failed" class="stack">
        <EmptyState title="计划加载失败" description="请重试加载当前档案的计划" />
        <van-button block round @click="load">重新加载</van-button>
      </div>
      <template v-else-if="plans.length">
        <div v-if="missingPlan" class="notice notice--warn mb-12">
          <van-icon name="warning-o" />
          <span>这条提醒所属的计划已结束、已被删除或已不在当前档案下，无法再调整；下面展示的是当前档案其他可调整的计划。</span>
        </div>
        <van-tabs v-model:active="selectedId" :before-change="beforePlanChange" :ellipsis="false" class="plan-tabs">
          <van-tab v-for="(plan, index) in plans" :key="plan.id" :name="plan.id" :title="`计划 ${index + 1} · ${plan.medicineName}`" :disabled="busy" />
        </van-tabs>
        <template v-if="selected">
          <section class="card">
            <div class="card-title"><span>{{ selected.medicineName }}</span><span class="chip chip--plain">{{ selected.editable ? 'OTC 计划' : '历史导入计划' }}</span></div>
            <p class="muted small">{{ periodText }}</p>
            <p class="muted small">{{ selected.sourceLabel }} · 待处理 {{ selected.pendingCount }} 剂</p>
            <p class="small">计划服药时间：{{ selected.times.join('、') || '暂无时间安排' }}</p>
          </section>
          <div v-if="!selected.editable" class="stack">
            <div class="notice notice--warn"><van-icon name="info-o" /><span>此计划来自历史医嘱或证明记录，不能在原计划上修改；如需调整，请按新的医嘱重新录入计划。</span></div>
          </div>
          <template v-else>
            <section id="plan-section-times" class="card" :class="{ 'section-focus': highlight === 'times' }">
              <div class="card-title"><span>服药时间与用法用量</span></div>
              <p class="muted small" style="margin: 0 0 8px;">
                会应用到计划内每一天，影响尚未确认的 {{ selected.pendingCount }} 剂提醒；已确认或已产生服药记录的事实不会被修改。
              </p>
              <van-field v-model="form.dosageText" label="用法用量" placeholder="例如：一次一片，饭后服" :disabled="busy" />
              <div v-for="(_, index) in form.times" :key="index" class="plan-time-row">
                <label :for="`plan-time-${index}`">服药时间 {{ index + 1 }}</label>
                <input :id="`plan-time-${index}`" v-model="form.times[index]" type="time" :disabled="busy" />
                <van-button size="mini" plain :disabled="busy || form.times.length <= 1" @click="form.times.splice(index, 1)">移除</van-button>
              </div>
              <van-button size="small" plain type="primary" icon="plus" :disabled="busy || form.times.length >= 4" @click="addTime">添加服药时间</van-button>
              <van-button block round type="primary" class="mt-16" :loading="busy" @click="saveTimes">保存时间与用法用量</van-button>
            </section>
            <section id="plan-section-cycle" class="card" :class="{ 'section-focus': highlight === 'cycle' }">
              <div class="card-title"><span>用药周期</span></div>
              <van-field :model-value="selected.startDate || '未设置'" label="开始日期" readonly />
              <van-field v-model="form.durationDays" type="digit" label="持续天数" placeholder="1～365 天；长期计划可设置结束周期" :disabled="busy" />
              <van-field v-model="form.intervalDays" type="digit" label="服药间隔" placeholder="1 为每天，2 为隔日" :disabled="busy" />
              <p v-if="cyclePreview" class="small" style="margin: 8px 0 0;">{{ cyclePreview }}</p>
              <p class="muted small" style="margin: 6px 0 0;">{{ cycleImpact }}</p>
              <van-button block round type="primary" class="mt-16" :loading="busy" @click="saveCycle">保存用药周期</van-button>
            </section>
            <section class="card">
              <div class="card-title"><span>当前计划操作</span></div>
              <div id="plan-section-medicine" :class="{ 'section-focus': highlight === 'medicine' }">
                <van-cell title="更换药品" :value="selected.medicineName" is-link :clickable="!busy" @click="openMedicine" />
              </div>
              <p class="muted small" style="margin: 4px 0 0;">药名选错了在这里更正；历史服药记录保留当时的药名。</p>
              <div id="plan-section-delete" :class="{ 'section-focus': highlight === 'delete' }">
                <van-button block round plain type="danger" class="mt-16" :disabled="busy" @click="removePlan">删除当前计划</van-button>
              </div>
              <p class="muted small" style="margin: 4px 0 0;">
                删除会作废尚未确认的 {{ selected.pendingCount }} 剂提醒；已记录的服药事实保留，并标注为「计划已删除」。
              </p>
            </section>
          </template>
        </template>
      </template>
      <div v-else class="stack">
        <EmptyState title="暂无可调整的计划" description="当前档案还没有当前或后续的用药安排" icon="notes-o" />
        <van-button block round type="primary" @click="router.push('/reminders/new')">添加 OTC 用药提醒</van-button>
      </div>
    </div>
    <MedicinePicker v-model:show="showMedicine" title="更换当前计划的药品" :selected-id="selected?.medicineId || ''" @select="changeMedicine" />
  </div>
</template>

<style scoped>
/* 只固定顶部导航栏，标题与计划标签仍随页面滚动 */
.plans-page :deep(.van-nav-bar) { position: sticky; top: 0; z-index: 30; }
.plans-intro { padding: 16px 16px 8px; }
.plans-intro h2 { margin: 0 0 8px; font-size: 20px; }
.plans-intro p { margin: 0; line-height: 1.7; }
.plans-loading { padding: 20px 16px; }
.plan-tabs { margin: 8px 0 16px; }
.plan-time-row { display: flex; align-items: center; gap: 8px; padding: 12px 0; border-bottom: 1px solid var(--line, #eef1f6); }
.plan-time-row label { flex: 1; font-size: 14px; }
.plan-time-row input { min-width: 0; width: 108px; padding: 8px; border: 1px solid #dce3ec; border-radius: 8px; background: #fff; color: #182638; font: inherit; }
.card > .muted { line-height: 1.7; }
/* 从详情页跳进来时，目标模块闪一下高亮，用户不需要再自己找 */
#plan-section-medicine, #plan-section-delete { border-radius: 12px; }
.section-focus { box-shadow: 0 0 0 2px #2d7ff9; transition: box-shadow 0.2s ease; }
</style>
