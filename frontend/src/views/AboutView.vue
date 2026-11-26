<script setup>
import { ref } from 'vue'
import AppNav from '../components/AppNav.vue'
import BrandMark from '../components/BrandMark.vue'
import { APP_NAME, APP_VERSION } from '../utils/appInfo'

/*
 * 「关于」页参考常见 App 的版式：图标、名称、版本居中，下面三行说明性入口。
 *
 * 本系统是校内教学原型，没有真实客服与更新渠道，
 * 所以这三点不做成假页面，而是用弹窗把事实讲清楚：
 * 能做什么、有问题找谁、这一版有什么。
 */
const infoOpen = ref(false)
const infoTitle = ref('')
const infoText = ref('')

const openInfo = (title, text) => {
  infoTitle.value = title
  infoText.value = text
  infoOpen.value = true
}

const features = `只展示你已授权的用药档案、计划与提醒。

· 用药档案与家庭计划码接收
· 家庭照护授权与家属协作
· 用药提醒：确认、延后、跳过与漏服记录
· 服药日历与历史记录查询
· 受控智能问答与对话历史管理
· 账号注销即删除个人数据

系统不提供诊断、处方、剂量调整或购药建议。`

const complaints = `本系统是校内教学原型，不对外提供服务，也没有真实客服渠道。

如发现数据或功能问题，请通过课程群、指导教师或项目仓库提交反馈。

请勿在反馈中附上真实病情、身份证件或其他敏感个人信息。`

const changelog = `v0.1.0

· 家庭用药档案与家庭计划码接收
· 家庭照护授权与家属协作
· 用药计划、提醒、延后与服药记录
· 服药日历与历史记录查询
· 受控智能问答与对话历史管理
· 账号注销即删除个人数据`
</script>

<template>
  <div class="page page--plain about-page">
    <AppNav title="关于" />
    <div class="content">
      <div class="about-brand">
        <BrandMark class="about-icon" :size="84" :radius="22" />
        <h1>{{ APP_NAME }}</h1>
        <p>Version {{ APP_VERSION }}</p>
      </div>

      <div class="settings-group about-links">
        <van-cell title="功能介绍" is-link @click="openInfo('功能介绍', features)" />
        <van-cell title="投诉" is-link @click="openInfo('投诉与反馈', complaints)" />
        <van-cell title="版本更新" is-link @click="openInfo('版本更新', changelog)" />
      </div>

      <p class="about-note">
        校内教学原型 · 全部数据均为虚构数据<br />
        不提供诊断、处方、剂量调整或购药服务
      </p>
    </div>

    <van-dialog v-model:show="infoOpen" :title="infoTitle" confirm-button-text="知道了">
      <div class="about-dialog">{{ infoText }}</div>
    </van-dialog>
  </div>
</template>

<style scoped>
/* 图标区：与首页同一套品牌蓝渐变，不直接沿用微信的绿色 */
.about-brand {
  display: flex; flex-direction: column; align-items: center;
  padding: 34px 20px 28px; background: #fff;
}
.about-brand h1 { margin: 18px 0 6px; font-size: 22px; letter-spacing: .5px; }
.about-brand p { margin: 0; font-size: 14px; letter-spacing: .3px; color: var(--muted); }

.about-links { margin-top: 12px; }

.about-note {
  margin: 24px 24px 0;
  text-align: center; font-size: 12px; line-height: 1.8; color: var(--muted);
}

/* 弹窗里的说明较长，给出自己的滚动区，避免把按钮顶出屏幕 */
.about-dialog {
  max-height: 48vh; overflow-y: auto;
  padding: 4px 20px 18px;
  font-size: 14px; line-height: 1.8; color: var(--text-2);
  white-space: pre-line;
}
</style>
