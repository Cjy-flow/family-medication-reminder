<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import StatusTag from '../../components/StatusTag.vue'
import { listAlarms, listAuditLogs, listUsers } from '../../api/admin'
import { auditActionLabels } from '../../mock/dataset'
import { useAuthStore } from '../../stores/auth'
import { formatDateTime, roleText } from '../../utils/format'

const router = useRouter()
const auth = useAuthStore()

const counts = ref({ alarms: 0, restricted: 0, users: 0, audits: 0 })
const latest = ref([])
const loading = ref(true)

const entries = [
  { key: 'alarms', title: '安全告警处置', desc: '越权、冒用与异常绑定告警，高风险未处置前不解除限制', icon: 'warning-o', to: '/admin/alarms' },
  { key: 'users', title: '用户管理', desc: '核对账号状态，为忘记密码的用户重置初始密码', icon: 'friends-o', to: '/admin/users' },
  { key: 'audits', title: '审计日志', desc: '查询写操作、登录与管理处置的留痕记录', icon: 'records', to: '/admin/audit-logs' },
  { key: 'medicines', title: '药品资料', desc: '维护药品名称、条码、规格、批号、有效期与上下架状态', icon: 'pill-o', to: '/admin/medicines' },
  { key: 'knowledge', title: '知识条目', desc: '维护药品分类与启用版本，核对相互作用来源信息', icon: 'book-o', to: '/admin/categories', extra: { title: '相互作用维护', to: '/admin/interactions' } },
  { key: 'announcements', title: '公告管理', desc: '发布系统公告，下架不再展示的通知', icon: 'bell-o', to: '/admin/announcements' },
  { key: 'ai-review', title: '问答审核', desc: '查看受控问答会话与消息，提交审核结论或删除会话', icon: 'chat-o', to: '/admin/ai-review' }
]

const load = async () => {
  loading.value = true
  try {
    const [alarms, users, audits] = await Promise.all([
      listAlarms({}),
      listUsers(),
      listAuditLogs({ page: 1, pageSize: 6 })
    ])
    counts.value = {
      alarms: (alarms || []).filter((item) => ['PENDING', 'PROCESSING', 'ESCALATED'].includes(item.status)).length,
      restricted: (alarms || []).filter((item) => item.restrictionActive).length,
      users: (users || []).length,
      audits: audits?.total || 0
    }
    latest.value = audits?.items || []
  } catch (error) {
    // 请求层已统一提示
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div>
    <van-skeleton v-if="loading" title :row="6" />

    <template v-else>
      <div class="admin-stats">
        <router-link :to="{ path: '/admin/alarms', query: { status: 'OPEN' } }" class="admin-stat admin-stat--danger" aria-label="查看待处置告警">
          <strong>{{ counts.alarms }}</strong><span>待处置告警</span>
        </router-link>
        <router-link :to="{ path: '/admin/alarms', query: { status: 'OPEN' } }" class="admin-stat admin-stat--warn" aria-label="查看受限告警">
          <strong>{{ counts.restricted }}</strong><span>受限告警</span>
        </router-link>
        <router-link to="/admin/users" class="admin-stat admin-stat--brand" aria-label="查看用户账号">
          <strong>{{ counts.users }}</strong><span>用户账号</span>
        </router-link>
        <router-link to="/admin/audit-logs" class="admin-stat" aria-label="查看审计记录">
          <strong>{{ counts.audits }}</strong><span>审计记录</span>
        </router-link>
      </div>

      <div class="notice mb-12">
        <van-icon name="shield-o" />
        <span>
          当前身份：{{ auth.displayName }}（{{ roleText(auth.roles) || '管理员' }}）。
          管理员不修改服药事实记录，也不提供诊断、处方或剂量建议。
        </span>
      </div>

      <div v-if="counts.restricted" class="notice notice--warn mb-12">
        <van-icon name="warning-o" />
        <span>当前有 {{ counts.restricted }} 条告警仍处于限制状态：高风险告警未处置前不会解除限制。</span>
      </div>

      <div class="admin-grid mb-16">
        <div v-for="entry in entries" :key="entry.key" class="admin-entry" @click="router.push(entry.to)">
          <div class="admin-entry-title">
            <van-icon :name="entry.icon" />
            <span>{{ entry.title }}</span>
          </div>
          <p class="admin-entry-desc">{{ entry.desc }}</p>
          <router-link
            v-if="entry.extra"
            :to="entry.extra.to"
            class="small text-brand"
            style="display: inline-block; margin-top: 6px;"
            @click.stop
          >
            {{ entry.extra.title }} →
          </router-link>
        </div>
      </div>

      <div class="admin-card">
        <div class="admin-toolbar" style="padding: 14px 14px 0; margin-bottom: 10px;">
          <span class="strong">最近处置记录</span>
          <div class="admin-toolbar-spacer"></div>
          <van-button size="small" plain round @click="router.push('/admin/audit-logs')">
            查看全部审计日志
          </van-button>
        </div>
        <div class="admin-table-wrap">
          <table class="admin-table">
            <thead>
              <tr>
                <th class="col-nowrap">时间</th>
                <th>操作人</th>
                <th class="col-nowrap">动作</th>
                <th>对象与说明</th>
                <th class="col-nowrap">结果</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in latest" :key="item.id">
                <td data-label="时间" class="col-nowrap">{{ formatDateTime(item.createdAt) }}</td>
                <td data-label="操作人">
                  <div class="cell-strong">{{ item.operatorName }}</div>
                  <div class="cell-sub">{{ item.operatorRole }}</div>
                </td>
                <td data-label="动作" class="col-nowrap">{{ auditActionLabels[item.action] || item.action }}</td>
                <td data-label="对象与说明">
                  <div>{{ item.targetName }}</div>
                  <div class="cell-sub">{{ item.detail }}</div>
                </td>
                <td data-label="结果" class="col-nowrap"><StatusTag :status="item.result" /></td>
              </tr>
              <tr v-if="!latest.length">
                <td colspan="5">
                  <div class="admin-empty">
                    <div class="admin-empty-title">暂无审计记录</div>
                    <p class="admin-empty-desc">管理处置动作完成后会在这里出现</p>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>
  </div>
</template>
