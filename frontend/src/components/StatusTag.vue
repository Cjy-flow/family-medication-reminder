<script setup>
import { computed } from 'vue'

const props = defineProps({
  status: { type: String, default: '' },
  text: { type: String, default: '' },
  /**
   * 按业务覆盖文案，例如 { PENDING: '待审核' }。
   *
   * 下面这张 MAP 是"一个状态码一套文案"，但状态码在不同业务里会重名：
   * PENDING 在用药提醒里是"待服药"，在账号审核、机构绑定、家庭邀请里
   * 却是"待审核 / 待确认"。没有这个入口，资质页就会显示成"待服药"。
   * 颜色仍然按状态的通用语义取，只有文案可覆盖。
   */
  labels: { type: Object, default: () => ({}) }
})

const MAP = {
  // 提醒任务
  PENDING: { text: '待服药', type: 'warning' },
  COMPLETED: { text: '已服用', type: 'success' },
  MISSED: { text: '漏服', type: 'danger' },
  SKIPPED: { text: '已跳过', type: 'default' },
  POSTPONED: { text: '已延后', type: 'primary' },
  CANCELLED: { text: '已取消', type: 'default' },
  // 服药记录动作
  TAKEN: { text: '已服用', type: 'success' },
  PARTIAL: { text: '部分服用', type: 'primary' },
  // 用药计划与审核
  DRAFT: { text: '草稿', type: 'default' },
  PENDING_REVIEW: { text: '待审核', type: 'warning' },
  APPROVED: { text: '已通过', type: 'success' },
  REJECTED: { text: '已驳回', type: 'danger' },
  PENDING_EFFECTIVE: { text: '待生效', type: 'primary' },
  ACTIVE: { text: '生效中', type: 'success' },
  PENDING_STOP: { text: '待停用', type: 'warning' },
  STOPPED: { text: '已停用', type: 'default' },
  EXPIRED: { text: '已过期', type: 'default' },
  // 账号与资质状态
  NOT_SUBMITTED: { text: '未提交', type: 'default' },
  SUSPENDED: { text: '已暂停', type: 'danger' },
  LEFT: { text: '已离职', type: 'default' },
  DISABLED: { text: '已停用', type: 'default' },
  // 告警
  PROCESSING: { text: '处理中', type: 'primary' },
  CLOSED: { text: '已关闭', type: 'default' },
  FALSE_POSITIVE: { text: '误报', type: 'default' },
  ESCALATED: { text: '升级处理', type: 'danger' },
  // 风险等级
  LOW: { text: '低风险', type: 'warning' },
  MEDIUM: { text: '中风险', type: 'warning' },
  HIGH: { text: '高风险', type: 'danger' },
  // 审计结果
  SUCCESS: { text: '成功', type: 'success' },
  DENIED: { text: '被拒绝', type: 'danger' },
  FAILED: { text: '失败', type: 'danger' },
  // 邀请与关系
  ACCEPTED: { text: '已接受', type: 'success' },
  REVOKED: { text: '已撤销', type: 'default' },
  ENDED: { text: '已结束', type: 'default' },
  INACTIVE: { text: '已停用', type: 'default' }
}

const info = computed(() => {
  const base = MAP[props.status] || { text: '', type: 'default' }
  // 优先级：调用方直接给的 text > 业务文案 > 通用文案 > 原始状态码
  const label = props.text || props.labels?.[props.status] || base.text || props.status || '-'
  return { text: label, type: base.type || 'default' }
})
</script>

<template>
  <van-tag round plain :type="info.type">{{ text || info.text }}</van-tag>
</template>
