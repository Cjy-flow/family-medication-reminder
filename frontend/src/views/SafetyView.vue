<script setup>
import AppNav from '../components/AppNav.vue'

const boundaries = [
  { icon: 'close', title: '不做诊断', text: '系统不判断病情、不解释症状含义，只展示你记录的计划、提醒与服药记录。' },
  { icon: 'close', title: '不生成处方', text: '系统不提供处方药或特殊管理药品的计划创建。线下医嘱由你本人在计划录入助手中核对后记录，系统不做任何处方判断。' },
  { icon: 'close', title: '不调整剂量', text: '剂量与频次只能来自你核对录入的医嘱原文或非处方药说明，前端与问答模型都不能修改。' },
  { icon: 'close', title: '不销售药品', text: '系统不提供购药、支付或医保相关功能。' }
]

const guarantees = [
  { title: '最小化授权', text: '每次切换用药档案都重新进行后端鉴权，只返回该档案被授权范围内的数据。' },
  { title: '操作留痕', text: '登录、写操作与告警处置都会记录操作人、角色、时间与结果。' },
  { title: '记录不可覆盖', text: '计划来源、服药记录与审计日志只追加，不覆盖、不物理删除。' },
  { title: '模型不可写库', text: '智能问答只返回文本与引用来源，任何提醒都需要你在表单中确认后才创建。' },
  { title: '处方药只读', text: '处方药与特殊管理药品只提供说明书查阅，客户端不提供创建提醒的入口。' },
  { title: '演示数据虚构', text: '所有演示账号、患者、药品与证明均为虚构数据，不得导入真实病历或证件。' }
]
</script>

<template>
  <div class="page page--plain">
    <AppNav title="安全边界与使用说明" />
    <div class="content">
      <div class="stack mt-12">
        <div class="notice notice--danger">
          <van-icon name="shield-o" />
          <span>本系统是校内教学原型，不能替代医生、药师或任何医疗判断。任何用药调整请咨询开具医嘱的医生。</span>
        </div>

        <div class="section-title" style="margin-left: 0;">系统明确不做的事情</div>
        <div class="card card--flat">
          <div v-for="item in boundaries" :key="item.title" class="kv" style="display: block;">
            <p class="strong" style="margin: 0 0 4px;">
              <van-icon name="warning-o" class="text-danger" /> {{ item.title }}
            </p>
            <p class="muted small" style="margin: 0; line-height: 1.6;">{{ item.text }}</p>
          </div>
        </div>

        <div class="section-title" style="margin-left: 0;">系统的安全设计</div>
        <div class="card card--flat">
          <div v-for="item in guarantees" :key="item.title" class="kv" style="display: block;">
            <p class="strong" style="margin: 0 0 4px;"><van-icon name="passed" class="text-ok" /> {{ item.title }}</p>
            <p class="muted small" style="margin: 0; line-height: 1.6;">{{ item.text }}</p>
          </div>
        </div>

        <div class="section-title" style="margin-left: 0;">角色说明</div>
        <div class="card card--flat">
          <div class="kv"><span class="kv-label">普通用户</span><span class="kv-value">管理本人档案、添加非处方药提醒、确认服药</span></div>
          <div class="kv"><span class="kv-label">家属（照护授权）</span><span class="kv-value">经授权后可查看档案、协助管理计划与确认服药</span></div>
          <div class="kv"><span class="kv-label">管理员</span><span class="kv-value">维护药品资料、管理账号、处置高风险告警</span></div>
        </div>
      </div>
    </div>
  </div>
</template>
