<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import UserAvatar from '../../components/UserAvatar.vue'
import { useAuthStore } from '../../stores/auth'
import { AVATAR_PRESETS, initialOf, isAvatarImage } from '../../utils/avatar'
import { prepareAvatar } from '../../utils/avatarUpload'

const auth = useAuthStore()

/* --------------------------------- 基本资料 --------------------------------- */

const GENDERS = [
  { name: '男', value: 'MALE' },
  { name: '女', value: 'FEMALE' },
  { name: '其他', value: 'OTHER' },
  { name: '保密', value: 'UNSPECIFIED' }
]

const genderText = (value) => GENDERS.find((item) => item.value === value)?.name || '保密'

const form = reactive({
  displayName: auth.user?.displayName || '',
  username: auth.user?.username || '',
  gender: auth.user?.gender || 'UNSPECIFIED'
})
const currentAvatar = computed(() => auth.user?.avatar || '')

/** 把表单重置成服务端当前值：进入页面、以及保存失败后都用它，避免界面和库里不一致 */
const resetForm = () => {
  form.displayName = auth.user?.displayName || ''
  form.username = auth.user?.username || ''
  form.gender = auth.user?.gender || 'UNSPECIFIED'
}

const saving = ref(false)
const uploading = ref(false)
const showAvatarPicker = ref(false)
const showGenderPicker = ref(false)

const genderActions = GENDERS.map((item) => ({ name: item.name, value: item.value }))

const trimmedName = computed(() => form.displayName.trim())
const trimmedUsername = computed(() => form.username.trim())

/** 用户名的约束与后端保持一致；前端只做即时提示，真正的判定仍在服务端 */
const USERNAME_PATTERN = /^[A-Za-z0-9_]{4,64}$/

const usernameError = computed(() => {
  if (!trimmedUsername.value) return ''
  return USERNAME_PATTERN.test(trimmedUsername.value) ? '' : '须为 4-64 位字母、数字或下划线'
})

const nameError = computed(() => (trimmedName.value ? '' : '昵称不能为空'))

const changed = computed(
  () =>
    trimmedName.value !== (auth.user?.displayName || '') ||
    trimmedUsername.value !== (auth.user?.username || '') ||
    form.gender !== (auth.user?.gender || 'UNSPECIFIED')
)

const canSave = computed(
  () => !saving.value && !uploading.value && !nameError.value && !!trimmedUsername.value && !usernameError.value && changed.value
)

const save = async () => {
  if (!canSave.value) return
  saving.value = true
  try {
    await auth.updateProfile({
      displayName: trimmedName.value,
      username: trimmedUsername.value,
      gender: form.gender
    })
    showSuccessToast('资料已保存')
  } catch (error) {
    // 失败原因已由请求层统一提示；把表单退回服务端值，避免看起来像保存成功了
    resetForm()
  } finally {
    saving.value = false
  }
}

const pickAvatar = async (key) => {
  if (saving.value || uploading.value) return
  uploading.value = true
  try {
    await auth.updateAvatarPreset(key)
    showAvatarPicker.value = false
    showSuccessToast('头像已更新')
  } catch (error) {
    // 请求失败保留已保存头像，错误由请求层统一提示。
  } finally {
    uploading.value = false
  }
}

/* --------------------------------- 上传头像 -------------------------------- */

const fileInput = ref(null)

const pickFile = () => {
  if (uploading.value || saving.value) return
  fileInput.value?.click()
}

/**
 * 选图后立刻上传：图片在选中的那一刻就已经落到服务端了，
 * 不需要用户再点一次「保存资料」才生效——两步操作对"换头像"来说多余。
 */
const onFileChange = async (event) => {
  const file = event.target.files?.[0]
  // 清空 value：不清的话连续选同一张图不会再触发 change，用户会以为点了没反应
  event.target.value = ''
  if (!file) return
  if (uploading.value || saving.value) return

  uploading.value = true
  try {
    // 先在前端压缩，再上传：原图动辄几千像素，直接传既慢又浪费磁盘
    const prepared = await prepareAvatar(file)
    await auth.uploadAvatar(prepared)
    showAvatarPicker.value = false
    showSuccessToast('头像已更新')
  } catch (error) {
    /*
     * 本地校验失败（不是图片、超过 8MB、浏览器解不了）在这里说明原因；
     * 上传失败已经由请求层统一提示过，再弹一次会变成两条一样的提示。
     */
    if (error?.friendly) showToast(error.message)
  } finally {
    uploading.value = false
  }
}

const onGenderSelect = (action) => {
  form.gender = action.value
  showGenderPicker.value = false
}

onMounted(async () => {
  // 直接把地址栏输进来时 user 还没加载，先补一次再回填表单
  try {
    await auth.ensureUser()
  } catch (error) {
    // 失败就按已缓存的显示；真没数据时表单是空的，保存按钮自然不可用
  }
  resetForm()
})
</script>

<template>
  <div class="page page--plain">
    <AppNav title="个人资料" />
    <div class="content">
      <!-- 首块不加分组标题：这一页本身就是"个人资料"，再加一层标题是重复的 -->
      <div class="settings-group">
        <van-cell title="头像" center is-link @click="showAvatarPicker = true">
          <template #right-icon>
            <UserAvatar :name="form.displayName" :avatar="currentAvatar" :size="48" />
          </template>
        </van-cell>
        <!--
          autocomplete="off"：这里是在改资料，不是登录。
          浏览器会把这两栏当成"用户名/昵称"输入框，弹出历史记录与账号建议，
          那个下拉框正好盖住下面一行，用户一边改名一边被挡住。
          name 也刻意不用 username/nickname：Chrome 会按 name 猜语义，
          只要猜中了，autocomplete=off 也会被它忽略。
        -->
        <van-field
          v-model="form.displayName"
          name="profile-display-name"
          autocomplete="off"
          label="昵称"
          placeholder="请输入昵称"
          maxlength="100"
          input-align="right"
          :error-message="form.displayName ? '' : nameError"
        />
        <van-field
          v-model="form.username"
          name="profile-username"
          autocomplete="off"
          label="用户名"
          placeholder="登录用，4-64 位"
          maxlength="64"
          input-align="right"
          :error-message="usernameError"
        />
        <van-cell title="性别" :value="genderText(form.gender)" is-link @click="showGenderPicker = true" />
      </div>

      <div class="stack mt-16">
        <p class="muted small" style="margin: 0 0 8px; line-height: 1.7;">
          用户名是登录时用的标识，改完下次登录请用新用户名；昵称只影响界面显示。
        </p>
        <van-button block round type="primary" :disabled="!canSave" :loading="saving" @click="save">
          保存资料
        </van-button>
      </div>

      <div class="settings-group-title">账号安全</div>
      <div class="settings-group">
        <van-cell title="修改密码" label="需要先验证当前密码" is-link to="/account/password" />
        <van-cell title="注销账号" label="永久删除账号及个人数据，不可恢复" is-link to="/account/close" />
      </div>
    </div>

    <van-popup v-model:show="showAvatarPicker" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>选择头像</span></div>
        <div class="avatar-grid">
          <!-- 当前用的是上传图片时，把它摆在第一位：否则面板里没有任何一项是选中的，
               用户会以为"头像丢了"，也看不出上传成功了没有 -->
          <div v-if="isAvatarImage(currentAvatar)" class="avatar-option avatar-option--image is-active" title="当前头像">
            <UserAvatar :name="form.displayName" :avatar="currentAvatar" :size="48" />
          </div>
          <button
            v-for="item in AVATAR_PRESETS"
            :key="item.key"
            type="button"
            class="avatar-option"
            :disabled="uploading || saving"
            :class="{ 'is-active': currentAvatar === item.key }"
            :style="{ background: item.background }"
            @click="pickAvatar(item.key)"
          >
            {{ item.emoji }}
          </button>
          <button
            type="button"
            class="avatar-option avatar-option--default"
            :disabled="uploading || saving"
            :class="{ 'is-active': !currentAvatar }"
            @click="pickAvatar('')"
          >
            {{ initialOf(form.displayName) }}
          </button>
        </div>
        <p class="muted small" style="margin: 12px 0 0; line-height: 1.7;">
          最后一个是「昵称首字」的默认头像。选择预置头像或默认头像后立即生效；
          上传自己的图片则立即生效。
        </p>

        <div class="avatar-upload">
          <input
            ref="fileInput"
            class="avatar-upload__input"
            type="file"
            accept="image/*"
            @change="onFileChange"
          />
          <van-button
            size="small"
            round
            plain
            type="primary"
            icon="photograph"
            :loading="uploading"
            :disabled="saving"
            @click="pickFile"
          >
            上传图片
          </van-button>
          <span class="muted small">JPG / PNG / GIF / WEBP，不超过 8MB</span>
        </div>

        <div class="row mt-16">
          <van-button block round @click="showAvatarPicker = false">关闭</van-button>
        </div>
      </div>
    </van-popup>

    <van-action-sheet
      v-model:show="showGenderPicker"
      :actions="genderActions"
      cancel-text="取消"
      close-on-click-action
      title="性别"
      @select="onGenderSelect"
    />


  </div>
</template>
