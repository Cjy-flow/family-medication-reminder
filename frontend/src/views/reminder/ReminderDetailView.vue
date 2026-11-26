<script setup>
import PlanOrigin from '../../components/PlanOrigin.vue'
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import StatusTag from '../../components/StatusTag.vue'
import EmptyState from '../../components/EmptyState.vue'
import PostponeSheet from '../../components/PostponeSheet.vue'
import {
  cancelReminderPostpone,
  listMedicationRecords,
  updateReminderTask
} from '../../api/reminders'
import { useAuthStore } from '../../stores/auth'
import { useReminderStore } from '../../stores/reminder'
import { confirmAndRecordMedication } from '../../utils/confirmMedicationAction'
import {
  formatDate,
  formatDateTime,
  formatDuration,
  formatTime,
  intervalLabel,
  recordActionLabels
} from '../../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const reminderStore = useReminderStore()

const records = ref([])
const submitting = ref(false)
const cancelling = ref(false)
const postponeSheet = ref(null)

/**
 * 计划级调整统一在「调整计划」页完成。
 *
 * 详情页只保留「仅调整这一条」：它作用的是当天这一剂，不属于计划模块。
 * 周期、每日时间点、药品、删除都会改变整个计划，入口和编辑界面必须落在计划页，
 * 否则同一件事会有两套表单，规则迟早漂开。
 */
const goPlanSection = (focus) => {
  if (!task.value?.planId) return
  router.push({ name: 'reminder-plans', query: { plan: task.value.planId, focus } })
}

/** 「仅调整这一条」的表单：只作用于当前任务 */
const showTaskEdit = ref(false)
const showTaskTime = ref(false)
const savingTask = ref(false)
const taskTimeValue = ref(['08', '00'])
const taskForm = ref({ time: '08:00', dosageText: '' })

const task = computed(() => reminderStore.items.find((item) => item.id === route.params.id) || null)
const canOperate = computed(() => ['PENDING', 'POSTPONED'].includes(task.value?.status))

/** 还能延后几次，由服务端随列表返回，前端只负责展示 */
const postponeRemaining = computed(() => task.value?.postponeRemaining ?? 2)

/* ------------------------------ 延后与撤销 ------------------------------ */

/**
 * 这一剂当前被延后到的时间；为 null 表示没有处于延后状态，界面不必显示相关内容。
 * 注意它取自**剂次**而不是当前这条任务：
 * 「已延后」的那条和延后后的新任务是同一剂药，都要能看到同一个延后目标。
 */
const postponeTargetAt = computed(() => task.value?.postponeTargetAt || null)

/** 这一剂的原定时间（剂次谱系根），取消延后就是回到这里 */
const doseOriginAt = computed(() => task.value?.doseOriginAt || task.value?.scheduledAt || null)

/** 能不能取消延后、不能时为什么，都由服务端判定，前端只负责展示 */
const canCancelPostpone = computed(() => Boolean(task.value?.cancelPostponeAllowed))
const cancelPostponeReason = computed(() => task.value?.cancelPostponeReason || '')

const confirmCancelPostpone = async () => {
  if (submitting.value || cancelling.value || !task.value) return
  cancelling.value = true
  try {
    await showConfirmDialog({
      title: '取消延后',
      message: `这一剂将恢复到原定时间 ${formatTime(doseOriginAt.value)}，延后生成的任务会作废。确认继续？`
    })
  } catch (error) {
    cancelling.value = false
    return
  }
  cancelling.value = true
  try {
    const result = await cancelReminderPostpone(task.value.id)
    showSuccessToast(`已取消延后，恢复到 ${formatTime(result.revertedTo)}`)
    await reminderStore.load(true)
    await loadRecords()
    // 从"延后后的新任务"点进来取消时，这条本身已被作废，停在上面对用户没有意义
    if (result?.task?.id && result.task.id !== route.params.id) router.replace(`/reminders/${result.task.id}`)
  } catch (error) {
    // 请求层已统一提示
  } finally {
    cancelling.value = false
  }
}

/** 该计划下所有尚未确认的任务（跨天）。计划可能已经生成未来若干天的任务。 */
const planPendingTasks = computed(() =>
  reminderStore.items
    .filter((item) => item.planId && item.planId === task.value?.planId && item.status === 'PENDING')
    .sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
)

/**
 * 只有自行添加的 OTC 提醒能改计划。
 * 来自历史医嘱导入或证明记录的提醒不能在原计划上改版——前端不提供绕过入口。
 * 没有任何待确认任务时计划页也无从调整，所以不给入口。
 */
const isOwnOtcPlan = computed(() => ['SELF_OTC', 'GUARDIAN_OTC'].includes(task.value?.sourceType))
const canEditPlan = computed(() => isOwnOtcPlan.value && planPendingTasks.value.length > 0)
/** 只有尚未确认的这一条才能单独调整：已经处理过的是既成事实 */
const canEditTask = computed(() => isOwnOtcPlan.value && task.value?.status === 'PENDING')
/** 两种调整入口共用一个卡片，任一可用即显示 */
const showPlanCard = computed(() => canEditTask.value || canEditPlan.value)

const load = async () => {
  try {
    await reminderStore.load(true)
    await loadRecords()
  } catch (error) {
    // 忽略
  }
}

const loadRecords = async () => {
  const list = await listMedicationRecords({ profileId: auth.profileId })
  records.value = (list || []).filter((record) => record.reminderTaskId === route.params.id)
}

onMounted(load)

const act = async (action, payload = {}) => {
  if (submitting.value || cancelling.value || !task.value || !canOperate.value) return
  const currentTask = task.value
  const data = { action, ...payload }
  submitting.value = true
  try {
    const outcome = await confirmAndRecordMedication(currentTask, data,
      () => reminderStore.act(currentTask.id, data),
      { stillCurrent: () => task.value?.id === currentTask.id && canOperate.value })
    if (!outcome.confirmed) return
    const result = outcome.result
    await loadRecords()
    showSuccessToast(
      action === 'POSTPONED'
        ? `已延后 ${formatDuration(payload.postponeMinutes || 30)}，并生成新的提醒任务`
        : '已记录服药情况'
    )
    // 延后会生成新任务来承载这一剂药。停在原任务上会看到它已变成「已延后」，
    // 但页面仍在展示旧条目，容易被误当成"没延后成功"而重复操作，所以直接跳到新的那一条。
    if (action === 'POSTPONED' && result?.newTask?.id) {
      router.replace(`/reminders/${result.newTask.id}`)
    }
  } catch (error) {
    // 已提示
  } finally {
    submitting.value = false
  }
}

/** 延后时长由 PostponeSheet 选择后回传；次数上限由服务端校验 */
const onPostpone = (minutes) => act('POSTPONED', { postponeMinutes: minutes })

/* ---------------------- 仅调整当天这一条提醒 ---------------------- */

const taskDateLabel = computed(() => (task.value ? formatDate(task.value.scheduledAt) : '-'))

/** 所选时间是不是今天已经过去了，用于提交前给出提示 */
const taskTimePassed = computed(() => {
  if (!task.value) return false
  const [hour, minute] = taskForm.value.time.split(':').map(Number)
  const candidate = new Date(task.value.scheduledAt)
  candidate.setHours(hour, minute, 0, 0)
  return candidate.getTime() <= Date.now()
})

const openTaskSheet = () => {
  const item = task.value
  const current = formatTime(item.scheduledAt)
  taskForm.value = { time: current, dosageText: item.dosageText || '' }
  taskTimeValue.value = current.split(':')
  showTaskEdit.value = true
}

const onTaskTimeConfirm = ({ selectedValues }) => {
  taskForm.value.time = selectedValues.join(':')
  showTaskTime.value = false
}

const submitTaskEdit = async () => {
  savingTask.value = true
  try {
    const result = await updateReminderTask(task.value.id, { ...taskForm.value })
    showTaskEdit.value = false
    showSuccessToast(result?.changed === false ? '内容没有变化' : '已调整这一条提醒')
    await reminderStore.load(true)
    await loadRecords()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    savingTask.value = false
  }
}

/** 周期的长度与间隔都由服务端随任务下发，前端不自己数（拿不到过去日期的任务） */
const planDurationDays = computed(() => task.value?.planDurationDays || null)
const planIntervalDays = computed(() => task.value?.planIntervalDays || 1)

/**
 * 所属计划是否已被删除。
 * 删除是软删除，已服用/已跳过/已延后的记录会留下——它们是当天的既成事实，
 * 但这一条不再属于任何在用的计划，界面必须说清楚，别让用户以为改改还能用。
 */
const planDeleted = computed(() => Boolean(task.value?.planDeletedAt))
</script>

<template>
  <div class="page page--plain">
    <AppNav title="提醒详情" />

    <div class="content">
      <template v-if="task">
        <div class="hero hero--tight">
          <p>{{ task.medicineName }}</p>
          <h1>{{ formatTime(task.scheduledAt) }}</h1>
          <small>{{ task.frequencyText }} · 计划时间 {{ formatDateTime(task.scheduledAt) }}</small>
        </div>

        <div class="card card--lift">
          <div class="row-between mb-12">
            <span class="strong">当前状态</span>
            <span>
              <span v-if="planDeleted" class="plan-flag">计划已删除</span>
              <StatusTag :status="task.status" />
            </span>
          </div>
          <div class="kv"><span class="kv-label">用药档案</span><span class="kv-value">{{ task.profileName || '-' }}</span></div>
          <div class="kv"><span class="kv-label">用法用量</span><span class="kv-value">{{ task.dosageText }}</span></div>
          <div class="kv"><span class="kv-label">来源</span><span class="kv-value">{{ task.sourceLabel }}</span></div>
          <div class="kv">
            <span class="kv-label">延后至</span>
            <span class="kv-value">{{ postponeTargetAt ? formatDateTime(postponeTargetAt) : '未延后' }}</span>
          </div>
          <p class="muted small mt-12" style="margin-bottom: 0;">来源信息用于追溯：剂量与频次只来自你核对录入的医嘱原文或自行填写的 OTC 说明。</p>
        </div>

        <PlanOrigin :plan-id="task.planId" />
        <div v-if="canOperate" class="section-title">记录服药情况</div>
        <div v-if="canOperate" class="card card--flat">
          <div class="row-wrap">
            <van-button size="small" type="success" :loading="submitting" :disabled="cancelling" @click="act('TAKEN')">已服用</van-button>
            <van-button size="small" plain :disabled="submitting || cancelling" @click="act('PARTIAL')">部分服用</van-button>
            <van-button size="small" plain :disabled="submitting || cancelling" @click="postponeSheet.open()">延后</van-button>
            <van-button v-if="canCancelPostpone" size="small" plain :loading="cancelling" :disabled="submitting" @click="confirmCancelPostpone">
              取消延后
            </van-button>
            <van-button size="small" plain :disabled="submitting || cancelling" @click="act('SKIPPED')">跳过</van-button>
            <van-button size="small" plain type="danger" :disabled="submitting || cancelling" @click="act('MISSED')">标记漏服</van-button>
          </div>

          <!--
            处于延后状态时把"延后到什么时候、还能不能撤销"讲清楚。
            不能撤销时也要说明原因，否则用户面对一个少了按钮的界面只会以为是漏做。
          -->
          <div
            v-if="postponeTargetAt"
            class="notice"
            :class="canCancelPostpone ? 'notice--plain' : 'notice--warn'"
            style="margin-top: 12px;"
          >
            <van-icon :name="canCancelPostpone ? 'info-o' : 'warning-o'" />
            <span v-if="canCancelPostpone">
              这一剂已延后到 {{ formatTime(postponeTargetAt) }}，原定 {{ formatTime(doseOriginAt) }}。
              延后时间还没到，可以取消延后恢复原定时间，也可以继续延后。
            </span>
            <span v-else>{{ cancelPostponeReason }}</span>
          </div>

          <p class="muted small mt-12" style="margin-bottom: 0;">
            确认后不可修改：记录只会追加，不会覆盖历史事实。
            延后只把这一剂在漏服判定窗口内往后挪，不会把它变成漏服；
            {{ postponeRemaining > 0 ? `还可延后 ${postponeRemaining} 次。` : '延后次数已用完，请确认服药或标记漏服。' }}
          </p>
        </div>

        <div v-else class="stack mt-16">
          <div class="notice notice--plain">
            <van-icon name="info-o" />
            <span>该提醒已完成处理，不能重复确认。如需再次提醒，可延后生成新任务或新建提醒。</span>
          </div>
        </div>

        <!--
          计划编辑与"当前这一条"的状态无关：计划每天重复，用户点进来的可能是
          首日已跳过、或已处理的那一条，但计划本身仍然可以调整（只影响尚未确认的任务）。
        -->
        <!--
          已删除计划的记录：既成事实保留下来（当天确实发生过），但它不再属于任何在用的计划，
          所以不给任何计划级入口，只说明它是历史。
        -->
        <p v-if="planDeleted" class="muted small" style="margin: 12px 16px 0;">
          所属的用药计划已删除，这一条只是当天的历史记录，不能再调整。需要继续服药请新建提醒。
        </p>
        <div v-else-if="showPlanCard" class="card card--lift" style="margin-top: 16px;">
          <div class="card-title"><span>调整提醒</span></div>
          <div class="row-wrap">
            <van-button v-if="canEditTask" size="small" plain icon="clock-o" @click="openTaskSheet">
              仅调整这一条
            </van-button>
            <van-button v-if="canEditPlan" size="small" plain icon="calendar-o" @click="goPlanSection('cycle')">
              调整用药周期
            </van-button>
            <van-button v-if="canEditPlan" size="small" plain icon="edit" @click="goPlanSection('times')">
              修改服药时间与用法用量
            </van-button>
            <van-button v-if="canEditPlan" size="small" plain icon="medel-o" @click="goPlanSection('medicine')">
              修改药品
            </van-button>
            <van-button v-if="canEditPlan" size="small" plain type="danger" @click="goPlanSection('delete')">
              删除计划
            </van-button>
          </div>
          <div class="muted small" style="margin: 8px 0 0; line-height: 1.7;">
            <p v-if="canEditTask" style="margin: 0;">
              <b>仅调整这一条</b>：只改 {{ taskDateLabel }} 的这条提醒，计划内其余天数不受影响。
            </p>
            <p v-if="canEditPlan" style="margin: 4px 0 0;">
              <b>调整用药周期</b>：当前共 {{ planDurationDays }} 天 · {{ intervalLabel(planIntervalDays) }}服药。
              周期长度或服药间隔填错了都在这里改，不必删了重建。
            </p>
            <p v-if="canEditPlan" style="margin: 4px 0 0;">
              <b>修改服药时间与用法用量</b>：改每天的时间点与用法用量，会应用到计划内每一天，影响尚未确认的 {{ planPendingTasks.length }} 条提醒。
            </p>
            <p v-if="canEditPlan" style="margin: 4px 0 0;">
              <b>修改药品</b>：药名选错了在这里更正；<b>删除计划</b>会作废尚未确认的提醒。
            </p>
            <p v-if="canEditPlan" style="margin: 4px 0 0;">
              以上计划级调整会打开「调整计划」页，并自动选中本计划、定位到对应操作。
            </p>
            <p style="margin: 4px 0 0;">
              这些调整都不会改写已经记录过的服药事实：历史服药记录保留当时的药名。
            </p>
          </div>
        </div>
        <p v-else-if="!isOwnOtcPlan" class="muted small" style="margin: 12px 16px 0;">
          该计划来自历史医嘱导入记录，不能在原计划上修改；如需调整，请按新的医嘱在「计划录入助手」重新录入。
        </p>
        <p v-else class="muted small" style="margin: 12px 16px 0;">
          该提醒已处理，不能再调整；如需再次提醒请新建一条。
        </p>

        <div class="section-title">服药记录</div>
        <div class="card card--flat" style="padding: 0;">
          <template v-if="records.length">
            <div v-for="record in records" :key="record.id" class="list-cell">
              <div class="icon"><van-icon name="records" /></div>
              <div class="body">
                <h4>{{ recordActionLabels[record.action] || record.action }}</h4>
                <p>{{ record.actorName }} · {{ record.actorRole }}</p>
                <p class="small">{{ formatDateTime(record.actualAt) }}</p>
              </div>
            </div>
          </template>
          <EmptyState v-else title="暂无服药记录" description="确认服药后会自动生成记录" icon="records" />
        </div>
      </template>

      <EmptyState v-else title="提醒不存在或无权查看" description="请返回提醒列表重新选择" icon="warning-o" />
    </div>

    <div v-if="task" class="stack mt-16 mb-12">
      <van-button block plain round @click="router.push('/reminders')">返回提醒列表</van-button>
    </div>

    <PostponeSheet ref="postponeSheet" :task="task" :remaining="postponeRemaining" @select="onPostpone" />

    <van-popup v-model:show="showTaskEdit" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>仅调整这一条</span></div>
        <van-cell-group inset>
          <van-field :model-value="task?.medicineName" label="药品" readonly />
          <van-field :model-value="taskDateLabel" label="日期" readonly />
          <van-field
            :model-value="taskForm.time"
            label="服药时间"
            readonly
            is-link
            @click="showTaskTime = true"
          />
          <van-field v-model="taskForm.dosageText" label="用法用量" placeholder="例如：1 片，饭后服" />
        </van-cell-group>

        <p v-if="taskTimePassed" class="muted small" style="margin: 10px 0 0;">
          所选时间今天已经过了，保存后这条会立刻显示为「已到点」。
        </p>

        <div class="notice notice--warn mt-12">
          <van-icon name="warning-o" />
          <span>只影响这一条提醒，计划内其他天的安排不变。已确认或已产生服药记录的提醒是既成事实，不可改写；要改药品请到「调整计划」页的「更换药品」。</span>
        </div>

        <div class="row mt-16">
          <van-button block round plain @click="showTaskEdit = false">取消</van-button>
          <van-button block round type="primary" :loading="savingTask" @click="submitTaskEdit">保存</van-button>
        </div>
      </div>
    </van-popup>

    <van-popup v-model:show="showTaskTime" position="bottom" round>
      <van-time-picker
        v-model="taskTimeValue"
        title="选择服药时间"
        @confirm="onTaskTimeConfirm"
        @cancel="showTaskTime = false"
      />
    </van-popup>
  </div>
</template>
