import { defineStore } from 'pinia'
import * as authApi from '../api/auth'
import { clearAiConversationId, clearSession, getStoredProfileId, getToken, setStoredProfileId, setToken } from '../utils/session'
import { forgetAccount, rememberAccount } from '../utils/recentAccounts'
import { demoRuntime } from '../mock/runtime'

let pendingUserRequest = null
let pendingUserToken = ''

/**
 * 服务端返回空头像时，决定本地要不要保留原来那张图。
 *
 * 演示模式下上传的头像是一张本地 data URL（后端没有这张文件），保存资料时它不会被发给后端，
 * 响应里自然也没有 avatar。这时若直接按"服务端为空"清掉，用户改个昵称就会把刚换的头像弄丢——
 * 而界面上并没有任何说明告诉他这两件事有关系。
 * 真实上传的路径不会走到这个分支：服务端一定能把地址带回来。
 */
const keepLocalAvatar = (serverAvatar, previous) => {
  if (serverAvatar) return serverAvatar
  return String(previous || '').startsWith('data:image/') ? previous : ''
}

export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: getToken(),
    user: null,
    profileId: getStoredProfileId(),
    loading: false
  }),
  getters: {
    loggedIn: (state) => Boolean(state.token),
    roles: (state) => state.user?.roles || [],
    displayName: (state) => state.user?.displayName || state.user?.username || '用户',
    isAdmin: (state) => (state.user?.roles || []).includes('ADMIN'),
    hasRole: (state) => (role) => (state.user?.roles || []).includes(role)
  },
  actions: {
    applySession(result, submittedUsername = '') {
      this.token = result.accessToken || ''
      setToken(this.token)
      this.user = {
        id: result.userId,
        /*
         * 后端未回传 username 时用登录提交的账号名兜底。
         * 这个字段不只是显示用：「当前账号是不是演示账号」的判断依赖它，
         * 缺了会让演示账号拿不到降级数据，演示到一半因 404 中断。
         */
        username: result.username || submittedUsername || '',
        displayName: result.displayName,
        roles: result.roles || [],
        // 登录响应里就带上头像与性别：否则首屏会先闪一下默认头像再跳成自定义头像
        avatar: result.avatar || '',
        gender: result.gender || 'UNSPECIFIED',
        // 管理员重置过密码的账号：登录后必须先改密，路由守卫据此拦截
        mustChangePassword: Boolean(result.mustChangePassword)
      }
      demoRuntime.session.user = this.user
      this.setProfile(result.currentProfileId || '')
    },
    async signIn(payload) {
      const result = await authApi.login(payload)
      this.applySession(result, payload?.username)
      /*
       * 重新登录一律从新对话开始：把上一段会话记住的对话 id 清掉。
       *
       * 不清的话，登录后第一句提问会带着旧 id 打过去；旧 id 可能属于上一个账号，
       * 后端按 requester_id 查不到，就会另开一段——用户看到的是"聊着聊着话题自己换了"，
       * 而且完全不知道为什么。这是"重新登录"唯一允许自动开新对话的地方（见需求）。
       */
      clearAiConversationId(this.user?.id)
      // 只在服务端确认通过之后才记住账号名。放在这里而不是登录页，
      // 是为了覆盖所有登录入口；且写的是提交值而不是响应值——
      // 后端确认过的是这个用户名，回写以它为准最不容易出错。
      rememberAccount(payload?.username)
      return result
    },
    async signUp(payload) {
      const result = await authApi.register(payload)
      this.applySession(result, payload?.username)
      // 注册成功即已登录，等同于一次重新登录，同样清掉上一段对话
      clearAiConversationId(this.user?.id)
      // 注册成功即已登录，同样记住账号名；密码在任何情况下都不落本地
      rememberAccount(payload?.username)
      return result
    },
    async loadUser() {
      // 并发调用时复用同一个请求，避免重复拉取 /me
      if (pendingUserRequest && pendingUserToken === this.token) return pendingUserRequest
      const token = this.token
      pendingUserToken = token
      pendingUserRequest = (async () => {
        try {
          const me = await authApi.getCurrentUser()
          if (token !== this.token) return null
          this.user = {
            id: me.id,
            username: me.username,
            displayName: me.displayName,
            roles: me.roles || [],
            avatar: me.avatar || '',
            gender: me.gender || 'UNSPECIFIED',
            mustChangePassword: Boolean(me.mustChangePassword)
          }
          demoRuntime.session.user = this.user
          if (me.currentProfileId && !this.profileId) this.setProfile(me.currentProfileId)
          return this.user
        } finally {
          if (pendingUserToken === token) {
            pendingUserRequest = null
            pendingUserToken = ''
          }
        }
      })()
      return pendingUserRequest
    },
    async ensureUser() {
      if (!this.token) return null
      if (this.user) return this.user
      return this.loadUser()
    },
    setProfile(profileId) {
      this.profileId = profileId || ''
      setStoredProfileId(this.profileId)
    },
    async switchProfile(profileId) {
      await authApi.switchCurrentProfile({ profileId })
      this.setProfile(profileId)
      return profileId
    },
    /**
     * 修改个人资料：把服务端返回的完整资料写回本地，界面立刻跟着变（头像、昵称）。
     */
    async updateProfile(payload) {
      const previousUsername = this.user?.username || ''
      const me = await authApi.updateProfile(payload)
      this.user = {
        ...this.user,
        id: me.id,
        username: me.username,
        displayName: me.displayName,
        roles: me.roles || this.roles,
        avatar: keepLocalAvatar(me.avatar, this.user?.avatar),
        gender: me.gender || 'UNSPECIFIED'
      }
      demoRuntime.session.user = this.user
      // 改名后要顺手换掉"记住的账号名"：切换用户列表里留着旧名字，
      // 点过去只会得到"账号不存在"，而那个列表存在的意义就是点一下能填对。
      if (previousUsername && previousUsername.toLowerCase() !== (me.username || '').toLowerCase()) {
        forgetAccount(previousUsername)
        rememberAccount(me.username)
      }
      return this.user
    },

    /**
     * 上传头像图片。
     *
     * 上传本身就是一次保存：服务端一落盘就写进了 users.avatar，
     * 不需要用户再点一次「保存资料」。返回的新地址立刻写回本地会话，
     * 「我的」页、侧边栏头像会跟着一起变。
     */
    async uploadAvatar({ formData, dataUrl }) {
      const me = await authApi.uploadAvatar(formData, dataUrl)
      this.user = { ...this.user, avatar: me.avatar || '' }
      demoRuntime.session.user = this.user
      return this.user.avatar
    },

    async updateAvatarPreset(avatar) {
      const me = await authApi.updateAvatarPreset(avatar, this.user)
      this.user = { ...this.user, avatar: me.avatar || '' }
      demoRuntime.session.user = this.user
      return this.user.avatar
    },

    /** 改密成功后所有旧令牌失效，本机同步清除会话并要求重新登录。 */
    async changePassword(payload) {
      await authApi.changePassword(payload)
      this.clearLocalSession()
    },

    async closeAccount(payload) {
      const username = this.user?.username
      await authApi.closeAccount(payload)
      forgetAccount(username)
      this.clearLocalSession()
    },

    async signOut() {
      try {
        await authApi.logout()
      } catch (error) {
        // 退出接口失败不阻塞本地会话清理
      }
      this.clearLocalSession()
    },
    clearLocalSession() {
      clearAiConversationId(this.user?.id)
      this.token = ''
      this.user = null
      this.profileId = ''
      clearSession()
      demoRuntime.session.user = null
    }
  }
})
