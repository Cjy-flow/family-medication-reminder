<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { showConfirmDialog, showSuccessToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import MedicinePicker from '../../components/MedicinePicker.vue'
import ProfileSwitcher from '../../components/ProfileSwitcher.vue'
import ReminderPeriodSheet from '../../components/ReminderPeriodSheet.vue'
import ReminderPlanSheet from '../../components/ReminderPlanSheet.vue'
import StatusTag from '../../components/StatusTag.vue'
import { deleteReminderPlan, getReminderCalendar, updateReminderPlanMedicine } from '../../api/reminders'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { formatTime, intervalLabel } from '../../utils/format'

/**
 * 服药日历。
 *
 * 回答的是"我的服药周期怎么样"：哪几天按时吃了、哪几天漏了、哪天被跳过，
 * 以及一个月的整体依从情况。逐日汇总由服务端返回，页面只负责渲染，
 * 避免把整月明细拉到前端再自己算——那样接口一换前端就得跟着改。
 */
const auth = useAuthStore()
const profileStore = useProfileStore()

const WEEKDAY_LABELS = ['日', '一', '二', '三', '四', '五', '六']

const asMonth = (date) => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}`

/** 今天的本地日期。不用 toISOString().slice(0,10)——那是 UTC 日期，在 UTC+8 会差一天 */
const localToday = () => {
  const now = new Date()
  return `${asMonth(now)}-${String(now.getDate()).padStart(2, '0')}`
}

const switcher = ref(null)
const loading = ref(true)
const month = ref(asMonth(new Date()))
const data = ref(null)
const selectedDate = ref('')

const today = localToday()
const monthLabel = computed(() => {
  const [year, monthNumber] = month.value.split('-').map(Number)
  return `${year} 年 ${monthNumber} 月`
})
/**
 * 翻页范围由服务端返回的记录范围决定。
 * 之前写死成"不能超过当前月"，导致「持续天数」延伸到未来月份的计划根本翻不过去——
 * 那些任务在日历上完全看不到。
 */
const range = computed(() => data.value?.range || null)
const canGoPrev = computed(() => Boolean(range.value) && month.value > range.value.firstMonth)
const canGoNext = computed(() => Boolean(range.value) && month.value < range.value.lastMonth)

const monthText = (value) => {
  const [year, monthNumber] = value.split('-').map(Number)
  return `${year} 年 ${monthNumber} 月`
}

/** 把"为什么有的月份翻不过去"说清楚，避免被当成页面坏了 */
const rangeText = computed(() => {
  const current = range.value
  if (!current) return '该档案还没有任何提醒记录'
  return current.firstMonth === current.lastMonth
    ? `提醒记录范围：${monthText(current.firstMonth)}`
    : `提醒记录范围：${monthText(current.firstMonth)} — ${monthText(current.lastMonth)}`
})

/** 空白天数用来把 1 号对齐到正确的星期列 */
const cells = computed(() => {
  const [year, monthNumber] = month.value.split('-').map(Number)
  const leading = new Date(year, monthNumber - 1, 1).getDay()
  const dayCount = new Date(year, monthNumber, 0).getDate()
  const byDayNumber = new Map((data.value?.days || []).map((item) => [item.dayNumber, item]))

  const result = []
  for (let index = 0; index < leading; index += 1) result.push({ key: `blank-${index}`, blank: true })
  for (let dayNumber = 1; dayNumber <= dayCount; dayNumber += 1) {
    result.push({ key: `day-${dayNumber}`, blank: false, dayNumber, day: byDayNumber.get(dayNumber) || null })
  }
  return result
})

const selectedDay = computed(() => data.value?.days.find((item) => item.date === selectedDate.value) || null)
const selectedDayLabel = computed(() => {
  if (!selectedDate.value) return ''
  const date = new Date(`${selectedDate.value}T12:00:00`)
  const base = `${date.getMonth() + 1} 月 ${date.getDate()} 日 · 周${WEEKDAY_LABELS[date.getDay()]}`
  return selectedDate.value === today ? `${base}（今天）` : base
})
const summary = computed(() => data.value?.summary || null)

/* ------------------------------ 某一天的用药内容 ------------------------------ */

/**
 * 点日期弹出这一天的用药明细。
 *
 * 以前点日期只是选中，明细固定渲染在日历下方很远的位置，要滚动才看得到；
 * 点没有安排的日期更是完全没有反馈——看着像页面没反应。
 * 现在点哪个日期就弹出哪一天，空白日期也给出"这天没有安排"的明确答复。
 */
const showDay = ref(false)

const openDay = (cell) => {
  if (cell.blank) return
  // 用月份 + 格子的日号拼日期：没有安排的日期 cell.day 为 null，不能靠它取日期
  selectedDate.value = `${month.value}-${String(cell.dayNumber).padStart(2, '0')}`
  showDay.value = true
}

/* -------------------------------- 用药周期 -------------------------------- */

/**
 * 计划级的周期也在这里给出来并支持就地调整。
 *
 * 日历是最容易看出"周期不对"的地方——一眼就能看到覆盖到哪一天，
 * 所以修正入口就放在看得见问题的地方，不必退回提醒列表逐条翻找。
 * 是否可调整由服务端判定（canEdit / blockReason），前端不自作判断。
 */
const showPeriod = ref(false)
/** 当前正在管理的计划：四个动作（改时间 / 调周期 / 改药品 / 删除）都作用于它 */
const actionPlan = ref(null)
const showActions = ref(false)
const showTimes = ref(false)
const showMedicine = ref(false)
const deleting = ref(false)

const PLAN_ACTIONS = [
  { key: 'times', name: '修改服药时间', subname: '改每天几点吃，应用到计划内每一天' },
  { key: 'cycle', name: '调整用药周期', subname: '改一共吃多久、隔几天吃一次' },
  { key: 'medicine', name: '修改药品', subname: '药名选错了在这里更正' },
  { key: 'delete', name: '删除计划', subname: '作废尚未确认的提醒；已记录的事实保留', color: '#ef4444' }
]

/**
 * 周期文案把起止与服药间隔都写出来：用户在日历上关心的正是"覆盖到哪一天、隔几天吃一次"。
 * 只写「共 35 天」看不出是每天还是隔日——那正是剂数差一倍的地方。
 */
const periodTextOf = (plan) => {
  if (!plan.startDate || !plan.durationDays) return '周期未知'
  const start = new Date(`${plan.startDate}T12:00:00`)
  const end = new Date(start)
  end.setDate(end.getDate() + plan.durationDays - 1)
  return `${start.getMonth() + 1} 月 ${start.getDate()} 日 起 · 共 ${plan.durationDays} 天（至 ${end.getMonth() + 1} 月 ${end.getDate()} 日）· ${intervalLabel(plan.intervalDays)}服药`
}

const planList = computed(() =>
  (data.value?.plans || []).map((plan) => ({
    ...plan,
    periodText: periodTextOf(plan),
    // 已删除的计划是历史：说清它已经删了，而不是丢一句"不能再修改"让人以为是权限问题
    hintText: plan.deleted
      ? `计划已删除，以下只是它留下的记录 · ${plan.sourceLabel}`
      : !plan.canEdit
        ? plan.blockReason
        : plan.pendingCount
          ? `计划内待服 ${plan.pendingCount} 次 · ${plan.sourceLabel}`
          : `计划内已无待服药提醒（历史记录仍保留）· ${plan.sourceLabel}`
  }))
)

/* --------------------------- 在日历上只看某条计划 --------------------------- */

/**
 * 当前只看哪条计划（空串表示"全部"）。
 *
 * 日历上最先要回答的是"这条药的周期怎么样"，但多份计划并行时所有标记混在一起，
 * 单条计划的情况反而看不出来——尤其想知道"糖皮质激素那 5 天覆盖到哪天"的时候。
 * 选中后其余标记淡化而不是隐藏：隐藏会让人以为"其他计划消失了"。
 */
const selectedPlanId = ref('')

const isPlanSelected = (planId) => selectedPlanId.value === planId
const isMarkActive = (mark) => !selectedPlanId.value || mark.planId === selectedPlanId.value

const togglePlan = (plan) => {
  selectedPlanId.value = selectedPlanId.value === plan.planId ? '' : plan.planId
}

const planColorOf = (planId) => planList.value.find((plan) => plan.planId === planId)?.color || '#c8d2e0'

const selectedPlanName = computed(() => {
  if (!selectedPlanId.value) return ''
  return planList.value.find((plan) => plan.planId === selectedPlanId.value)?.medicineName || ''
})

/**
 * 选中计划后，当日明细也只看这条计划——否则日历上只看一条、下面列表却是全部，
 * 两边说的不是一回事。计数只做加减，状态仍由服务端判定。
 */
const selectedDayItems = computed(() => {
  const items = selectedDay.value?.items || []
  return selectedPlanId.value ? items.filter((item) => item.planId === selectedPlanId.value) : items
})

const selectedDayCounts = computed(() => {
  const items = selectedDayItems.value
  const countOf = (status) => items.filter((item) => item.status === status).length
  const skipped = countOf('SKIPPED')
  return {
    // 应服不含"跳过"：那些时间点本来就不需要服用
    expected: items.length - skipped,
    taken: countOf('COMPLETED'),
    missed: countOf('MISSED'),
    skipped,
    pending: countOf('PENDING') + countOf('POSTPONED')
  }
})

const openActions = (plan) => {
  actionPlan.value = plan
  showActions.value = true
}

const onActionSelect = (action) => {
  // action-sheet 的 close-on-click-action 会先把菜单关掉，这里只负责打开对应的表单
  if (action.key === 'times') showTimes.value = true
  else if (action.key === 'cycle') showPeriod.value = true
  else if (action.key === 'medicine') showMedicine.value = true
  else if (action.key === 'delete') confirmDeletePlan()
}

/** 计划变了可能跨到新的月份，范围和日历都要重新拉 */
const onPlanChanged = () => load()

const confirmDeletePlan = async () => {
  const plan = actionPlan.value
  if (!plan) return
  try {
    await showConfirmDialog({
      title: '删除用药计划',
      message: `「${plan.medicineName}」计划内尚未确认的提醒会被作废（共 ${plan.pendingCount} 次）。已经记录的服药事实会保留，并标注为「计划已删除」，不会被删除。`
    })
  } catch (error) {
    return
  }
  deleting.value = true
  try {
    const result = await deleteReminderPlan(plan.planId)
    showSuccessToast(result?.cancelled ? `已删除计划，作废 ${result.cancelled} 条待服药提醒` : '计划已删除')
    await load()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    deleting.value = false
  }
}

/**
 * 改药品：只把选中的药品交给服务端，是否允许改、能否用这个药都由服务端判定——
 * 前端自己判断权限或过滤特殊药品，就等于多出一条绕过管控的入口。
 */
const onMedicineSelect = async (medicine) => {
  const plan = actionPlan.value
  if (!plan) return
  try {
    const result = await updateReminderPlanMedicine(plan.planId, { medicineId: medicine.id })
    showSuccessToast(result?.changed === false ? '药品没有变化' : `药品已更正为「${result.medicineName}」`)
    await load()
  } catch (error) {
    // 请求层已统一提示
  }
}

function shiftMonth(delta) {
  const [year, monthNumber] = month.value.split('-').map(Number)
  const target = new Date(year, monthNumber - 1 + delta, 1)
  month.value = asMonth(target)
}

/** 默认选中今天；今天没有数据就退回本月最后一条有数据的日子 */
function pickDefaultDay() {
  const days = data.value?.days || []
  if (!days.length) {
    selectedDate.value = ''
    return
  }
  const matched = days.find((item) => item.date === today)
  selectedDate.value = (matched || days[days.length - 1]).date
}

async function load({ adjustMonth = false } = {}) {
  loading.value = true
  try {
    await profileStore.ensure()
    const result = await getReminderCalendar({ profileId: auth.profileId, month: month.value })
    data.value = result
    // 首次进入时，若当前月不在记录范围内（例如记录都在上个月），直接跳到有数据的最后一个月，
    // 否则用户看到的是一个空月份，还得自己找数据在哪
    if (adjustMonth && result.range && (month.value < result.range.firstMonth || month.value > result.range.lastMonth)) {
      month.value = result.range.lastMonth
      return
    }
    // 选中的计划可能不覆盖新月份。不清理的话日历会变成一片空白，
    // 看起来像"这个月没有记录"，而不是"被筛选条件排除了"。
    if (selectedPlanId.value && !result.plans.some((plan) => plan.planId === selectedPlanId.value)) {
      selectedPlanId.value = ''
    }
    pickDefaultDay()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    loading.value = false
  }
}

onMounted(() => load({ adjustMonth: true }))
watch(month, () => load())
// 切换用药档案后日历要跟着换人
watch(() => auth.profileId, load)
</script>

<template>
  <div class="page page--plain">
    <AppNav title="服药日历" />

    <div class="content">
      <div class="stack mt-12">
        <div class="notice notice--plain">
          <van-icon name="info-o" />
          <span>日历按天汇总该档案的服药情况：已确认的剂次来自不可覆盖的服药记录，过去日期上超过判定时长仍未确认的按漏服统计；跳过的时间点不计入依从率。</span>
        </div>

        <div class="card card--lift">
          <div class="row-between">
            <div class="grow">
              <p class="muted small" style="margin: 0 0 2px;">当前用药档案</p>
              <p class="strong" style="margin: 0;">{{ profileStore.current?.displayName || '未选择档案' }}</p>
            </div>
            <van-button size="small" plain type="primary" @click="switcher.open()">切换档案</van-button>
          </div>
        </div>

        <van-skeleton v-if="loading" title :row="6" style="padding: 16px;" />

        <template v-else>
          <div class="cal-head">
            <van-icon
              name="arrow-left"
              class="cal-nav"
              :class="{ 'cal-nav--disabled': !canGoPrev }"
              @click="canGoPrev && shiftMonth(-1)"
            />
            <span class="cal-month">{{ monthLabel }}</span>
            <van-icon
              name="arrow"
              class="cal-nav"
              :class="{ 'cal-nav--disabled': !canGoNext }"
              @click="canGoNext && shiftMonth(1)"
            />
          </div>
          <p class="muted small center" style="margin: 0 0 10px;">{{ rangeText }}</p>

          <div class="card card--flat" style="padding: 12px;">
            <div class="cal-week">
              <span v-for="label in WEEKDAY_LABELS" :key="label">{{ label }}</span>
            </div>
            <div class="cal-grid">
              <div
                v-for="cell in cells"
                :key="cell.key"
                class="cal-cell"
                :class="{
                  'cal-cell--blank': cell.blank,
                  'is-today': !cell.blank && cell.day?.date === today,
                  'is-selected': !cell.blank && cell.day?.date === selectedDate
                }"
                @click="openDay(cell)"
              >
                <template v-if="!cell.blank">
                  <span class="cal-cell-day">{{ cell.dayNumber }}</span>
                  <!--
                    每个用药计划一个标记（不是每一剂一个）：环色=哪条计划，芯色=该计划当天的汇总状态。
                    按"每剂一点"画的话，三份计划并行时格子里要挤 6 个点，谁是谁完全看不出来。
                  -->
                  <span v-if="cell.day" class="cal-dots">
                    <i
                      v-for="mark in cell.day.planMarks"
                      :key="mark.planId"
                      class="cal-dot cal-dot--plan"
                      :class="[`cal-dot--${mark.status}`, { 'cal-dot--dim': !isMarkActive(mark) }]"
                      :style="{ borderColor: mark.color }"
                      :title="`${mark.doses} 次${mark.taken ? ` · 已服 ${mark.taken}` : ''}`"
                    />
                  </span>
                </template>
              </div>
            </div>

            <!-- 图例分两行：环色对应计划，芯色对应状态，两个信息各有一条对照 -->
            <div v-if="planList.length" class="cal-legend">
              <span class="cal-legend-label">计划</span>
              <span
                v-for="plan in planList"
                :key="plan.planId"
                class="cal-legend-item"
                :class="{ 'is-dim': !isPlanSelected(plan.planId) }"
                @click="togglePlan(plan)"
              >
                <i class="cal-dot cal-dot--plan cal-dot--hollow" :style="{ borderColor: plan.color }" />
                {{ plan.medicineName }}
              </span>
            </div>
            <div class="cal-legend cal-legend--plain cal-legend--status">
              <span class="cal-legend-label">状态</span>
              <span><i class="cal-dot cal-dot--COMPLETED" />已服用</span>
              <span><i class="cal-dot cal-dot--MISSED" />漏服</span>
              <span><i class="cal-dot cal-dot--SKIPPED" />跳过</span>
              <span><i class="cal-dot cal-dot--PENDING" />待服药</span>
              <span v-if="selectedPlanId" class="link" @click="selectedPlanId = ''">显示全部计划</span>
            </div>
          </div>

          <template v-if="planList.length">
            <div class="section-title">本月涉及的用药计划</div>
            <p class="muted small" style="margin: -4px 0 8px; line-height: 1.7;">
              <template v-if="selectedPlanId">
                日历上正在只看「{{ selectedPlanName }}」，其余计划的标记已淡化。
                <span class="link" @click="selectedPlanId = ''">显示全部计划</span>
              </template>
              <template v-else>点一下下面任意一条计划，日历上只保留它的标记。</template>
            </p>
            <div class="card card--flat" style="padding: 0;">
              <div
                v-for="plan in planList"
                :key="plan.planId"
                class="list-cell list-cell--pick"
                :class="{ 'is-active': isPlanSelected(plan.planId) }"
                @click="togglePlan(plan)"
              >
                <div class="body">
                  <h4>
                    <i class="plan-color-dot" :style="{ background: plan.color }" />{{ plan.medicineName }}
                  </h4>
                  <p>{{ plan.periodText }}</p>
                  <p class="small">{{ plan.hintText }}</p>
                </div>
                <van-button v-if="plan.canEdit" size="mini" plain type="primary" @click.stop="openActions(plan)">
                  管理
                </van-button>
              </div>
            </div>
          </template>

          <template v-if="summary && summary.activeDays">
            <div class="section-title">本月情况</div>
            <div class="cal-stats">
              <div class="cal-stat cal-stat--brand">
                <strong>{{ summary.rate === null ? '—' : `${summary.rate}%` }}</strong>
                <span>依从率（已服 ÷ 已服+漏服）</span>
              </div>
              <div class="cal-stat cal-stat--ok">
                <strong>{{ summary.taken }} 次</strong>
                <span>已服用</span>
              </div>
              <div class="cal-stat cal-stat--danger">
                <strong>{{ summary.missed }} 次</strong>
                <span>漏服</span>
              </div>
              <div class="cal-stat">
                <strong>{{ summary.skipped }} 次</strong>
                <span>跳过（不计入依从率）</span>
              </div>
              <div class="cal-stat">
                <strong>{{ summary.expected }} 次</strong>
                <span>应服次数</span>
              </div>
              <div class="cal-stat">
                <strong>{{ summary.activeDays }} 天</strong>
                <span>有记录的服药天数</span>
              </div>
            </div>

            <div class="notice notice--plain">
              <van-icon name="info-o" />
              <span>点日历上任意一天，可查看那天的用药内容与确认情况。</span>
            </div>
          </template>

          <EmptyState
            v-else
            title="本月暂无服药记录"
            description="创建用药提醒并确认服药后，这里会按月展示服药周期"
            icon="calendar-o"
          />
        </template>
      </div>
    </div>

    <van-action-sheet
      v-model:show="showActions"
      :actions="PLAN_ACTIONS"
      cancel-text="取消"
      close-on-click-action
      :title="actionPlan ? `管理「${actionPlan.medicineName}」` : '管理计划'"
      @select="onActionSelect"
    />

    <ReminderPlanSheet
      v-model:show="showTimes"
      :plan-id="actionPlan?.planId || ''"
      :medicine-name="actionPlan?.medicineName || ''"
      :times="actionPlan?.times || []"
      :dosage-text="actionPlan?.dosageText || ''"
      @saved="onPlanChanged"
    />

    <ReminderPeriodSheet
      v-model:show="showPeriod"
      :plan-id="actionPlan?.planId || ''"
      :medicine-name="actionPlan?.medicineName || ''"
      :start-date="actionPlan?.startDate || ''"
      :duration-days="actionPlan?.durationDays || null"
      :interval-days="actionPlan?.intervalDays || 1"
      @saved="onPlanChanged"
    />

    <MedicinePicker
      v-model:show="showMedicine"
      title="修改药品"
      :selected-id="actionPlan?.medicineId || ''"
      @select="onMedicineSelect"
    />

    <!--
      某一天的用药内容。
      以前这段明细固定渲染在日历下方，要滚动才看得到；点空白日期更是没有任何反馈。
      改成点日期就弹出这一天的内容，没有安排的日期也给出明确答复，而不是什么都不显示。
    -->
    <van-popup v-model:show="showDay" position="bottom" round :style="{ maxHeight: '78%' }">
      <div class="day-sheet-head">
        <span class="day-sheet-title">{{ selectedDayLabel }}</span>
        <span class="link" @click="showDay = false">关闭</span>
      </div>

      <div class="day-sheet-body">
        <p v-if="selectedPlanName" class="muted small" style="margin: 0 0 8px;">
          只看「{{ selectedPlanName }}」·
          <span class="link" @click="selectedPlanId = ''">显示全部计划</span>
        </p>

        <div v-if="selectedDay" class="day-sheet-summary">
          <span><b>{{ selectedDayCounts.expected }}</b>应服</span>
          <span :class="{ 'is-ok': selectedDayCounts.taken }"><b>{{ selectedDayCounts.taken }}</b>已服</span>
          <span :class="{ 'is-danger': selectedDayCounts.missed }"><b>{{ selectedDayCounts.missed }}</b>漏服</span>
          <span><b>{{ selectedDayCounts.skipped }}</b>跳过</span>
          <span v-if="selectedDayCounts.pending" class="is-brand"><b>{{ selectedDayCounts.pending }}</b>待服</span>
        </div>

        <!-- 点条目进这条提醒的详情页：确认、延后都在那里，弹层里只作答"这天要吃什么" -->
        <div v-if="selectedDayItems.length" class="day-sheet-list">
          <RouterLink v-for="item in selectedDayItems" :key="item.id" :to="`/reminders/${item.id}`" class="list-cell">
            <div class="icon reminder-time">{{ formatTime(item.scheduledAt) }}</div>
            <div class="body">
              <h4>
                <i class="plan-color-dot" :style="{ background: planColorOf(item.planId) }" />{{ item.medicineName }}
              </h4>
              <p>{{ item.dosageText }}</p>
            </div>
            <StatusTag :status="item.status" />
          </RouterLink>
        </div>

        <EmptyState
          v-else
          icon="clock-o"
          title="这一天没有要服的药"
          :description="
            selectedPlanName
              ? `「${selectedPlanName}」在这一天没有用药安排。`
              : '这一天不在任何用药计划的周期内。'
          "
        />
      </div>
    </van-popup>

    <ProfileSwitcher ref="switcher" />
  </div>
</template>
