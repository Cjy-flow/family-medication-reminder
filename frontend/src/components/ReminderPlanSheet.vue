<script setup>
import { ref, watch } from 'vue'
import { showSuccessToast, showToast } from 'vant'
import { updateReminderPlan } from '../api/reminders'

/**
 * 修改提醒计划：改每个服药日的时间点与单次说明。
 *
 * 与 ReminderPeriodSheet 的分工——
 * - 这个改「每天几点吃」（时间点）；
 * - 那个改「多久吃一次、一共吃多久」（周期与间隔）。
 * 详情页与服药日历共用，免得两处各维护一套时间点编辑、规则慢慢漂开。
 *
 * 只影响尚未确认的提醒；已确认或已产生服药记录的是既成事实，一律不动。
 */
const props = defineProps({
  show: { type: Boolean, default: false },
  planId: { type: String, default: '' },
  medicineName: { type: String, default: '' },
  /** 计划当前的服药时间点，由父组件按计划内任务推导后传入 */
  times: { type: Array, default: () => [] },
  dosageText: { type: String, default: '' }
})
const emit = defineEmits(['update:show', 'saved'])

/** 与新建提醒保持一致：次数由服药时间数量决定，最多 4 次 */
const DEFAULT_TIMES = ['08:00', '12:00', '18:00', '21:00']
const MAX_DOSES = DEFAULT_TIMES.length

const saving = ref(false)
const showTime = ref(false)
const editingIndex = ref(0)
const timeValue = ref(['08', '00'])
const form = ref({ dosageText: '', times: [] })

/** 每次打开都按所选计划重置，避免沿用上一个计划的时间点 */
watch(
  () => [props.show, props.planId],
  () => {
    if (!props.show) return
    form.value = {
      dosageText: props.dosageText || '',
      times: props.times.length ? [...props.times] : [DEFAULT_TIMES[0]]
    }
  },
  { immediate: true }
)

const close = () => emit('update:show', false)

const openTime = (index) => {
  editingIndex.value = index
  timeValue.value = String(form.value.times[index] || '08:00').split(':')
  showTime.value = true
}

const onTimeConfirm = ({ selectedValues }) => {
  form.value.times[editingIndex.value] = selectedValues.join(':')
  showTime.value = false
}

const onFrequencyChange = (value) => {
  const target = Math.min(MAX_DOSES, Math.max(1, Math.round(Number(value) || 1)))
  while (form.value.times.length < target) {
    form.value.times.push(DEFAULT_TIMES[form.value.times.length] || '20:00')
  }
  while (form.value.times.length > target) {
    form.value.times.pop()
  }
}

/**
 * 显式追加一个服药时间。
 * 新增的时间点总是排在末尾，因此原有任务按位置对上的仍是各自原来的时间，
 * 不会因为"插队"而把别人已经定好的时间挤到另一个任务上。
 */
const addTime = () => {
  if (form.value.times.length >= MAX_DOSES) {
    showToast(`最多设置 ${MAX_DOSES} 个服药时间`)
    return
  }
  form.value.times.push(DEFAULT_TIMES[form.value.times.length] || '20:00')
}

const submit = async () => {
  if (!form.value.times.length) {
    showToast('请至少设置一个服药时间')
    return
  }
  saving.value = true
  try {
    const result = await updateReminderPlan(props.planId, {
      dosageText: form.value.dosageText,
      times: form.value.times
    })
    close()
    showSuccessToast(result?.changed === false ? '内容没有变化' : '提醒计划已更新')
    emit('saved', result)
  } catch (error) {
    // 请求层已统一提示
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <van-popup :show="show" position="bottom" round @update:show="emit('update:show', $event)">
    <div style="padding: 16px;">
      <div class="card-title"><span>修改服药时间与用法用量</span></div>
      <van-cell-group inset>
        <van-field :model-value="medicineName" label="药品" readonly />
        <van-field v-model="form.dosageText" label="用法用量" placeholder="例如：1 片，饭后服" />
        <van-cell title="每日次数" label="增减次数会自动增删服药时间" center>
          <template #right-icon>
            <van-stepper
              :model-value="form.times.length"
              :min="1"
              :max="MAX_DOSES"
              integer
              @change="onFrequencyChange"
            />
          </template>
        </van-cell>
        <van-field
          v-for="(time, index) in form.times"
          :key="index"
          :model-value="time"
          :label="`服药时间 ${index + 1}`"
          readonly
          is-link
          @click="openTime(index)"
        />
        <van-cell title="添加服药时间" icon="plus" clickable @click="addTime" />
      </van-cell-group>

      <div class="notice notice--warn mt-12">
        <van-icon name="warning-o" />
        <span>
          只影响尚未确认的提醒；已确认或已产生服药记录的事实不会被修改。
          药品选错了、或整个计划不想要了，请用「修改药品」「删除计划」。
        </span>
      </div>

      <div class="row mt-16">
        <van-button block round plain @click="close">取消</van-button>
        <van-button block round type="primary" :loading="saving" @click="submit">保存</van-button>
      </div>
    </div>
  </van-popup>

  <van-popup v-model:show="showTime" position="bottom" round>
    <van-time-picker v-model="timeValue" title="选择服药时间" @confirm="onTimeConfirm" @cancel="showTime = false" />
  </van-popup>
</template>
