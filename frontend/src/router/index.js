import { createRouter, createWebHistory } from 'vue-router'
import { showToast } from 'vant'
import { useAuthStore } from '../stores/auth'
import { landingFor } from '../utils/landing'

/**
 * 管理后台路由统一标记：独立桌面布局 + 管理员角色。
 * roles 与后端 SecurityConfig 里 /api/v1/admin/** 的 hasRole('ADMIN') 一一对应，
 * 前端守卫负责体验，后端才是真正的边界。
 */
const adminMeta = (title, subtitle) => ({
  requiresAuth: true,
  roles: ['ADMIN'],
  layout: 'admin',
  adminTitle: title,
  adminSubtitle: subtitle
})

const routes = [
  { path: '/plan-assistant', name: 'plan-assistant', component: () => import('../views/plans/PlanAssistantView.vue'), meta: { requiresAuth: true } },
  { path: '/plans/import', name: 'plan-import', redirect: to => ({path:'/plan-assistant',query:to.query}), meta: { requiresAuth: true } },
  { path: '/plan-codes', name: 'plan-codes', component: () => import('../views/plans/PlanCodesView.vue'), meta: { requiresAuth: true } },
  { path: '/plans/invitation', name: 'plan-invitation', component: () => import('../views/plans/PlanInvitationView.vue'), meta: { requiresAuth: true } },
  { path: '/reminder-channels', name: 'reminder-channels', component: () => import('../views/plans/ReminderChannelsView.vue'), meta: { requiresAuth: true } },
  { path: '/login', name: 'login', component: () => import('../views/auth/LoginView.vue'), meta: { guestOnly: true } },
  { path: '/register', name: 'register', component: () => import('../views/auth/RegisterView.vue'), meta: { guestOnly: true } },

  { path: '/', name: 'home', component: () => import('../views/HomeView.vue'), meta: { requiresAuth: true } },
  { path: '/profile', name: 'profile', component: () => import('../views/ProfileView.vue'), meta: { requiresAuth: true } },
  { path: '/settings', name: 'settings', component: () => import('../views/SettingsView.vue'), meta: { requiresAuth: true } },
  { path: '/notifications', name: 'notifications', component: () => import('../views/NotificationListView.vue'), meta: { requiresAuth: true } },
  { path: '/account', name: 'account', component: () => import('../views/account/AccountProfileView.vue'), meta: { requiresAuth: true } },
  { path: '/account/password', name: 'account-password', component: () => import('../views/account/ChangePasswordView.vue'), meta: { requiresAuth: true } },
  { path: '/account/close', name: 'close-account', component: () => import('../views/account/CloseAccountView.vue'), meta: { requiresAuth: true } },
  /*
   * 初始密码的强制改密页。
   *
   * 独立于「个人资料 → 修改密码」的常规改密页：这条路径是登录后的第一屏，
   * 用户此时没有任何别的可做的事，需要一个能独占领满整屏、说明清楚"为什么被拦下"的页面。
   */
  { path: '/change-password', name: 'force-password-change', component: () => import('../views/auth/ForcePasswordChangeView.vue'), meta: { requiresAuth: true, bare: true } },
  { path: '/safety', name: 'safety', component: () => import('../views/SafetyView.vue') },
  /*
   * 关于页只有静态说明，不涉及任何用户数据，所以和「安全边界」一样不要求登录：
   * 未登录时想看"这系统是什么、会不会乱开药"同样合理。
   */
  { path: '/about', name: 'about', component: () => import('../views/AboutView.vue') },

  { path: '/family', name: 'family', component: () => import('../views/family/FamilyView.vue'), meta: { requiresAuth: true } },

  { path: '/profiles', name: 'medication-profiles', component: () => import('../views/profile/MedicationProfilesView.vue'), meta: { requiresAuth: true } },
  { path: '/profiles/new', name: 'medication-profile-create', component: () => import('../views/profile/MedicationProfileCreateView.vue'), meta: { requiresAuth: true } },
  { path: '/profiles/:id', name: 'medication-profile-detail', component: () => import('../views/profile/MedicationProfileDetailView.vue'), meta: { requiresAuth: true } },

  { path: '/reminders', name: 'reminders', component: () => import('../views/reminder/ReminderListView.vue'), meta: { requiresAuth: true } },
  { path: '/reminders/new', name: 'reminder-create', component: () => import('../views/reminder/ReminderCreateView.vue'), meta: { requiresAuth: true } },
  { path: '/reminders/plan-history', component: () => import('../views/reminder/PlanHistoryView.vue'), meta: { requiresAuth:true } },
  { path: '/reminders/plan-history/:id', component: () => import('../views/reminder/PlanHistoryDetailView.vue'), meta: { requiresAuth:true } },
  { path: '/reminders/plans', name: 'reminder-plans', component: () => import('../views/reminder/ReminderPlansView.vue'), meta: { requiresAuth: true } },
  { path: '/reminders/:id', name: 'reminder-detail', component: () => import('../views/reminder/ReminderDetailView.vue'), meta: { requiresAuth: true } },
  { path: '/records', name: 'medication-records', component: () => import('../views/reminder/MedicationRecordListView.vue'), meta: { requiresAuth: true } },
  { path: '/calendar', name: 'reminder-calendar', component: () => import('../views/reminder/ReminderCalendarView.vue'), meta: { requiresAuth: true } },
  { path: '/statistics', name: 'statistics', component: () => import('../views/statistics/StatisticsView.vue'), meta: { requiresAuth: true } },

  { path: '/medicines', name: 'medicines', component: () => import('../views/medicine/MedicineListView.vue'), meta: { requiresAuth: true } },
  { path: '/medicines/:id', name: 'medicine-detail', component: () => import('../views/medicine/MedicineDetailView.vue'), meta: { requiresAuth: true } },

  /*
   * 旧「医嘱」入口已并入计划录入助手：系统不再提供医生账号或医嘱审核，
   * 线下医嘱由用户本人在助手内核对后录入。旧地址保留重定向，避免书签失效。
   */
  { path: '/prescriptions', name: 'prescriptions', redirect: '/plan-assistant', meta: { requiresAuth: true } },
  { path: '/prescriptions/:id', name: 'prescription-detail', redirect: '/plan-assistant', meta: { requiresAuth: true } },

  { path: '/ai', name: 'ai', component: () => import('../views/ai/AiChatView.vue'), meta: { requiresAuth: true } },

  /* 医生 / 审核医生角色已按开题报告移除，旧地址统一回到首页。 */
  { path: '/doctor/apply', redirect: '/' },
  { path: '/doctor/profile', redirect: '/profile' },
  { path: '/doctor/workspace', redirect: '/' },

  { path: '/admin', name: 'admin', component: () => import('../views/admin/AdminHomeView.vue'), meta: adminMeta('概览', '待处置告警、账号与审计记录的整体情况') },
  { path: '/admin/alarms', name: 'admin-alarms', component: () => import('../views/admin/AlarmListView.vue'), meta: adminMeta('安全告警处置', '越权、冒用与异常绑定告警，高风险未处置前不解除限制') },
  { path: '/admin/users', name: 'admin-users', component: () => import('../views/admin/AdminUserListView.vue'), meta: adminMeta('用户管理', '查看用户列表，点击账号查看详情') },
  { path: '/admin/users/new-test', name: 'admin-user-create', component: () => import('../views/admin/AdminTestUserCreateView.vue'), meta: adminMeta('新增测试用户', '设置测试账号与登录密码') },
  { path: '/admin/users/:id', name: 'admin-user-detail', component: () => import('../views/admin/AdminUserDetailView.vue'), meta: adminMeta('用户详情', '查看账号资料，管理封禁、解封与注销') },
  { path: '/admin/audit-logs', name: 'admin-audit-logs', component: () => import('../views/admin/AdminAuditLogListView.vue'), meta: adminMeta('审计日志', '写操作、登录与管理处置的留痕查询') },

  /* 医生资质、机构与特殊药品证明均依赖医生角色，已从客户端移除。 */
  { path: '/admin/doctor-reviews', redirect: '/admin' },
  { path: '/admin/special-medicine', redirect: '/admin' },
  { path: '/admin/institutions', redirect: '/admin' },

  { path: '/:pathMatch(.*)*', redirect: '/' }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  /**
   * 前进到新页面回顶部，后退 / 前进回到原来的位置。
   *
   * 之前这里无条件返回 top: 0，于是从「关于」退回设置页时会被扔回页首：
   * 设置页通常要滚到很下面才点得到「关于」，回来等于重新找一遍。
   * savedPosition 是路由按浏览历史记下的位置，只在后退/前进时存在。
   */
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    return { top: 0 }
  }
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()

  if (to.meta.requiresAuth && !auth.loggedIn) {
    return { path: '/login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } }
  }

  if (to.meta.guestOnly && auth.loggedIn) {
    // 角色来自 /me，刷新页面时尚未取到，而下面的 ensureUser 只对 requiresAuth 路由生效。
    // 不在这里补齐就会出现"后台入口时有时无"：登录时能进 /admin，一刷新又落回手机端首页。
    try {
      await auth.ensureUser()
    } catch (error) {
      // 令牌失效等情形：留在登录页，由请求层负责提示
      return true
    }
    return landingFor(auth.roles)
  }

  if (to.meta.requiresAuth) {
    try {
      await auth.ensureUser()
    } catch (error) {
      return true
    }
  }

  /*
   * 初始密码未改：除改密页以外哪儿都不去。
   *
   * 后端会同时把其它接口拦成 403（见 PasswordChangeRequiredFilter），
   * 这里的作用是让用户看到"该做什么"，而不是一进首页就收到一串请求失败。
   * 改完密后标记会被清掉，这条判断自然不再命中。
   */
  if (auth.loggedIn && auth.user?.mustChangePassword) {
    return to.path === '/change-password' ? true : { path: '/change-password' }
  }

  // 已经改过密的账号再点进改密页：没有要强制的事，送回正常落地页
  if (auth.loggedIn && to.path === '/change-password') return landingFor(auth.roles)

  const required = to.meta.roles
  if (required && required.length) {
    const roles = auth.roles
    if (!roles.some((role) => required.includes(role))) {
      showToast({ message: '当前账号无权访问该页面', position: 'bottom' })
      return '/'
    }
  }

  return true
})

export default router
