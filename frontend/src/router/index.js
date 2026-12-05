import { createRouter, createWebHistory } from 'vue-router'
import { showToast } from 'vant'
import { useAuthStore } from '../stores/auth'

/**
 * 管理后台路由统一标记：独立桌面布局 + 管理员角色。
 * roles 与后端 SecurityConfig 里 /api/v1/admin/** 的 hasRole('ADMIN') 一一对应，
 * 前端守卫负责体验，后端才是真正的边界。
 *
 * 本系统用户端只有微信小程序，Web 端仅保留管理后台：
 * 只有 /admin/login 与 /admin/** 是真实页面，其余入口均为旧书签重定向。
 */
const adminMeta = (title, subtitle) => ({
  requiresAuth: true,
  roles: ['ADMIN'],
  layout: 'admin',
  adminTitle: title,
  adminSubtitle: subtitle
})

const routes = [
  { path: '/admin/login', name: 'admin-login', component: () => import('../views/admin/AdminLoginView.vue'), meta: { guestOnly: true, bare: true } },

  { path: '/admin', name: 'admin', component: () => import('../views/admin/AdminHomeView.vue'), meta: adminMeta('概览', '待处置告警、账号与审计记录的整体情况') },
  { path: '/admin/alarms', name: 'admin-alarms', component: () => import('../views/admin/AlarmListView.vue'), meta: adminMeta('安全告警处置', '越权、冒用与异常绑定告警，高风险未处置前不解除限制') },
  { path: '/admin/users', name: 'admin-users', component: () => import('../views/admin/AdminUserListView.vue'), meta: adminMeta('用户管理', '查看用户列表，点击账号查看详情') },
  { path: '/admin/users/new-test', name: 'admin-user-create', component: () => import('../views/admin/AdminTestUserCreateView.vue'), meta: adminMeta('新增测试用户', '设置测试账号与登录密码') },
  { path: '/admin/users/:id', name: 'admin-user-detail', component: () => import('../views/admin/AdminUserDetailView.vue'), meta: adminMeta('用户详情', '查看账号资料，管理封禁、解封与注销') },
  { path: '/admin/audit-logs', name: 'admin-audit-logs', component: () => import('../views/admin/AdminAuditLogListView.vue'), meta: adminMeta('审计日志', '写操作、登录与管理处置的留痕查询') },

  /* 以下旧地址均指向小程序或后台首页，避免历史书签直接 404。 */
  { path: '/login', redirect: '/admin/login' },
  { path: '/register', redirect: '/admin/login' },
  { path: '/plans/import', redirect: '/admin/login' },
  { path: '/prescriptions', redirect: '/admin/login' },
  { path: '/prescriptions/:id', redirect: '/admin/login' },
  { path: '/doctor/apply', redirect: '/admin/login' },
  { path: '/doctor/profile', redirect: '/admin/login' },
  { path: '/doctor/workspace', redirect: '/admin/login' },
  { path: '/admin/doctor-reviews', redirect: '/admin' },
  { path: '/admin/special-medicine', redirect: '/admin' },
  { path: '/admin/institutions', redirect: '/admin' },

  { path: '/:pathMatch(.*)*', redirect: '/admin/login' }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    return { top: 0 }
  }
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()

  if (to.path === '/admin/login' && auth.loggedIn) {
    try {
      await auth.ensureUser()
    } catch (error) {
      return true
    }
    return '/admin'
  }

  if (to.meta.requiresAuth && !auth.loggedIn) {
    return { path: '/admin/login', query: to.fullPath === '/admin' ? {} : { redirect: to.fullPath } }
  }

  if (to.meta.requiresAuth) {
    try {
      await auth.ensureUser()
    } catch (error) {
      return true
    }
  }

  const required = to.meta.roles
  if (required && required.length) {
    const roles = auth.roles
    if (!roles.some((role) => required.includes(role))) {
      showToast({ message: '当前账号无权访问该页面', position: 'bottom' })
      return '/admin/login'
    }
  }

  return true
})

export default router
