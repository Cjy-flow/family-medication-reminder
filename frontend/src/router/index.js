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
  { path: '/admin/deliveries', name: 'admin-deliveries', component: () => import('../views/admin/AdminDeliveryListView.vue'), meta: adminMeta('提醒投递台账', '站内消息、模拟短信箱与微信订阅的发送结果与跳过原因（只读）') },

  /* 药品资料、知识条目、公告与问答审核：写操作由后端统一写入审计日志 */
  { path: '/admin/leaflets', name: 'admin-leaflets', component: () => import('../views/admin/AdminLeafletListView.vue'), meta: adminMeta('说明书管理', '按药品维护说明书来源、版本、结构化内容与发布状态') },
  { path: '/admin/medicines', name: 'admin-medicines', component: () => import('../views/admin/AdminMedicineListView.vue'), meta: adminMeta('药品目录', '维护药品名称、通用名、剂型、厂家、条码、批准文号与上下架状态') },
  { path: '/admin/medicines/new', name: 'admin-medicine-new', component: () => import('../views/admin/AdminMedicineFormView.vue'), meta: adminMeta('新增药品', '填写药品基础资料，药品通用名、展示名与分类为必填项') },
  { path: '/admin/medicines/:id/edit', name: 'admin-medicine-edit', component: () => import('../views/admin/AdminMedicineFormView.vue'), meta: adminMeta('编辑药品', '修改药品基础资料与上架状态') },
  { path: '/admin/categories', name: 'admin-categories', component: () => import('../views/admin/AdminCategoryView.vue'), meta: adminMeta('药品分类', '维护分类名称与当前启用的资料版本') },
  { path: '/admin/interactions', name: 'admin-interactions', component: () => import('../views/admin/AdminInteractionListView.vue'), meta: adminMeta('药物相互作用', '维护药物相互作用风险等级与来源标题、版本') },
  { path: '/admin/announcements', name: 'admin-announcements', component: () => import('../views/admin/AdminAnnouncementListView.vue'), meta: adminMeta('公告管理', '发布系统公告与下架已发布公告') },
  { path: '/admin/announcements/new', name: 'admin-announcement-new', component: () => import('../views/admin/AdminAnnouncementDetailView.vue'), meta: adminMeta('发布公告', '以书信格式编写并发布系统公告') },
  { path: '/admin/announcements/:id', name: 'admin-announcement-detail', component: () => import('../views/admin/AdminAnnouncementDetailView.vue'), meta: adminMeta('公告详情', '查看、编辑并重新发布公告') },
  { path: '/admin/ai-review', name: 'admin-ai-review', component: () => import('../views/admin/AdminAiReviewView.vue'), meta: adminMeta('问答审核', '查看问答会话与消息，提交审核结论或删除会话') },

  /* 以下旧地址指向后台登录，避免历史书签直接 404；其余未知路径由 catch-all 接管。 */
  { path: '/login', redirect: '/admin/login' },
  { path: '/register', redirect: '/admin/login' },
  { path: '/plans/import', redirect: '/admin/login' },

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
