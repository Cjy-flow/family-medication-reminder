import { defineStore } from 'pinia'
import * as authApi from '../api/auth'
import { clearAiConversationId, clearSession, getToken, setToken } from '../utils/session'
import { forgetAccount, rememberAccount } from '../utils/recentAccounts'
import { demoRuntime } from '../mock/runtime'

let pendingUserRequest = null
let pendingUserToken = ''

export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: getToken(),
    user: null,
    loading: false
  }),
  getters: {
    loggedIn: (state) => Boolean(state.token),
    roles: (state) => state.user?.roles || [],
    displayName: (state) => state.user?.displayName || state.user?.username || '用户',
    isAdmin: (state) => (state.user?.roles || []).includes('ADMIN')
  },
  actions: {
    applySession(result, submittedUsername = '') {
      this.token = result.accessToken || ''
      setToken(this.token)
      this.user = {
        id: result.userId,
        username: result.username || submittedUsername || '',
        displayName: result.displayName,
        roles: result.roles || [],
        avatar: result.avatar || '',
        gender: result.gender || 'UNSPECIFIED',
        mustChangePassword: Boolean(result.mustChangePassword)
      }
      demoRuntime.session.user = this.user
    },
    async signIn(payload) {
      const result = await authApi.login(payload)
      this.applySession(result, payload?.username)
      clearAiConversationId(this.user?.id)
      rememberAccount(payload?.username)
      return result
    },
    async loadUser() {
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
    forgetUsername(username) {
      forgetAccount(username)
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
      clearSession()
      demoRuntime.session.user = null
    }
  }
})
