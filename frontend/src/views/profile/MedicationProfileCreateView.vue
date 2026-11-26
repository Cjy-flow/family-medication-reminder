<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import { createMedicationProfile } from '../../api/profiles'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()

const loading = ref(false)
const showDate = ref(false)
const showTypeSheet = ref(false)
const dateValue = ref(['1990', '01', '01'])
const form = ref({
  profileType: 'SELF',
  displayName: '',
  birthDate: '',
  emergencyContactName: '',
  emergencyContactPhoneMasked: '',
  creationReason: ''
})

const typeOptions = [
  { key: 'SELF', label: '本人型', description: '账号本人使用的用药档案' },
  { key: 'DEPENDENT', label: '被照护型', description: '为家人或老人建立的照护档案' },
  { key: 'MIXED', label: '混合型', description: '本人与被照护者共用的档案' }
]

const currentType = () => typeOptions.find((item) => item.key === form.value.profileType) || typeOptions[0]

const onTypeSelect = (option) => {
  form.value.profileType = option.key
  showTypeSheet.value = false
}

const onDateConfirm = ({ selectedValues }) => {
  form.value.birthDate = selectedValues.join('-')
  showDate.value = false
}

const submit = async () => {
  if (loading.value) return
  if (!form.value.displayName.trim()) {
    showToast('请填写档案名称')
    return
  }
  if (!form.value.creationReason.trim()) {
    showToast('请填写创建原因')
    return
  }
  loading.value = true
  try {
    const profile = await createMedicationProfile({ ...form.value })
    await profileStore.ensure(true)
    if (profile?.id) await auth.switchProfile(profile.id)
    showSuccessToast('档案已创建')
    router.replace('/profiles')
  } catch (error) {
    // 已提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="page page--plain page--footer">
    <AppNav title="新建用药档案" />
    <div class="content">
      <div class="stack mt-12">
        <div class="notice notice--warn">
          <van-icon name="warning-o" />
          <span>档案只用于区分用药计划与提醒归属，请勿填写真实身份证号、完整手机号等敏感信息。</span>
        </div>

        <van-cell-group inset title="档案信息">
          <van-field
            :model-value="currentType().label"
            label="档案类型"
            readonly
            is-link
            @click="showTypeSheet = true"
          />
          <van-field v-model="form.displayName" label="档案名称" placeholder="例如：本人或家人的称呼" />
          <van-field
            :model-value="form.birthDate"
            label="出生日期"
            placeholder="用于提醒时的年龄提示，可留空"
            readonly
            is-link
            @click="showDate = true"
          />
        </van-cell-group>

        <van-cell-group inset title="紧急联系人（可选）">
          <van-field v-model="form.emergencyContactName" label="姓名" placeholder="紧急联系人称呼" />
          <van-field v-model="form.emergencyContactPhoneMasked" label="联系方式" placeholder="建议填写掩码形式，如 138****0000" />
        </van-cell-group>

        <van-cell-group inset title="审计信息">
          <van-field
            v-model="form.creationReason"
            type="textarea"
            rows="2"
            maxlength="300"
            show-word-limit
            label="创建原因"
            placeholder="例如：为家中老人代建档案，用于提醒服药"
          />
        </van-cell-group>

        <div class="notice notice--plain">
          <van-icon name="info-o" />
          <span>创建原因会写入审计日志；被照护型档案需要家属确认邀请并授予照护权限后才可代为操作。</span>
        </div>
      </div>
    </div>

    <div class="footer-bar">
      <div class="inner">
        <van-button round type="primary" :loading="loading" @click="submit">创建档案</van-button>
      </div>
    </div>

    <van-action-sheet
      v-model:show="showTypeSheet"
      :actions="typeOptions.map((item) => ({ name: item.label, subname: item.description, key: item.key }))"
      cancel-text="取消"
      close-on-click-action
      @select="onTypeSelect"
    />

    <van-popup v-model:show="showDate" position="bottom" round>
      <van-date-picker
        v-model="dateValue"
        title="选择出生日期"
        :min-date="new Date(1900, 0, 1)"
        :max-date="new Date()"
        @confirm="onDateConfirm"
        @cancel="showDate = false"
      />
    </van-popup>
  </div>
</template>
