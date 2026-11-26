<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import { createTestUser } from '../../api/admin'

const router = useRouter()
const form = reactive({ username: '', displayName: '', password: '', confirmPassword: '' })
const submitting = ref(false)
const validPassword = (value) => value.length >= 8 && new TextEncoder().encode(value).length <= 72
const submit = async () => {
  if (submitting.value) return
  submitting.value = true
  try {
    const created = await createTestUser({ username: form.username.trim(), displayName: form.displayName.trim(), password: form.password })
    form.password = ''
    form.confirmPassword = ''
    showSuccessToast('测试用户已创建')
    router.replace({ name: 'admin-user-detail', params: { id: created.id } })
  } catch (error) {
    // 请求层显示真实错误，保留表单便于修改。
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div>
    <div class="admin-toolbar"><router-link to="/admin/users" class="admin-back-link"><van-icon name="arrow-left" /> 返回用户列表</router-link></div>
    <div class="notice notice--plain mb-12"><van-icon name="info-o" /><span>测试账号使用普通用户权限，数据按账号隔离。设置的密码可直接登录，之后可在用户详情中修改。</span></div>
    <van-form class="admin-card" @submit="submit">
      <van-field v-model="form.username" label="用户名" placeholder="4至64位字母、数字或下划线" maxlength="64" autocomplete="off" :rules="[{ required: true, message: '请输入用户名' }, { pattern: /^[A-Za-z0-9_]{4,64}$/, message: '用户名格式不正确' }]" />
      <van-field v-model="form.displayName" label="昵称" placeholder="测试用户昵称" maxlength="100" :rules="[{ validator: value => Boolean(value.trim()), message: '请输入昵称' }]" />
      <van-field v-model="form.password" label="登录密码" type="password" placeholder="至少8位，不超过72字节" autocomplete="new-password" :rules="[{ validator: validPassword, message: '密码至少8位且不超过72字节' }]" />
      <van-field v-model="form.confirmPassword" label="确认密码" type="password" placeholder="再次输入密码" autocomplete="new-password" :rules="[{ validator: value => value === form.password && Boolean(value), message: '两次密码不一致' }]" />
      <div style="padding: 16px;"><van-button block round type="primary" native-type="submit" :loading="submitting" :disabled="submitting">创建测试用户</van-button></div>
    </van-form>
  </div>
</template>
