<script setup>
import { onMounted, ref } from 'vue'
import { showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import { useProfileStore } from '../../stores/profile'
import { useAuthStore } from '../../stores/auth'
import { reminderPrefs, notificationPermission, notificationPermissionText, requestNotificationPermission } from '../../utils/preferences'
import { voiceSupported, speakReminder, downloadCalendar } from '../../utils/reminderChannels'
import { getChannels, getDeliveryHistory, requestPhoneCode, verifyPhone, setSmsChannel, exportCalendar } from '../../api/reminderChannels'
const profiles=useProfileStore(),auth=useAuthStore(),profileId=ref(auth.profileId || '')
const settings=ref(null),history=ref([]),phone=ref(''),code=ref(''),busy=ref(false),permission=ref(notificationPermission())
const load=async()=>{try{[settings.value,history.value]=await Promise.all([getChannels(),getDeliveryHistory()])}catch{}}
onMounted(async()=>{await profiles.ensure();if(!profiles.items.some(p=>p.id===profileId.value))profileId.value=profiles.items[0]?.id || '';await load()})
const calendar=async()=>{if(!profileId.value)return showToast('请选择用药档案');busy.value=true;try{downloadCalendar(await exportCalendar(profileId.value));showSuccessToast('已导出，请在设备日历中导入并允许提醒')}catch{}finally{busy.value=false}}
const browserNotify=async(enabled)=>{if(enabled){permission.value=await requestNotificationPermission();reminderPrefs.browser=permission.value==='granted';if(!reminderPrefs.browser)showToast('请允许浏览器通知权限')}else reminderPrefs.browser=false}
const voice=(enabled)=>{reminderPrefs.voice=enabled;if(enabled)speakReminder()}
const send=async()=>{busy.value=true;try{await requestPhoneCode(phone.value.trim());showSuccessToast('验证码请求已提交，请留意手机');await load()}catch{}finally{busy.value=false}}
const verify=async()=>{busy.value=true;try{await verifyPhone(code.value.trim());code.value='';phone.value='';showSuccessToast('手机号已验证');await load()}catch{}finally{busy.value=false}}
const sms=async(enabled)=>{busy.value=true;try{await setSmsChannel(enabled);await load()}catch{}finally{busy.value=false}}
const labels={IN_APP:'站内消息',SMS:'短信',CREATED:'已写入站内消息',PENDING:'待处理',SENDING:'请求中',ACCEPTED:'网关已受理（未确认送达）',FAILED:'发送请求失败'}
</script>
<template><div class="page page--plain page--footer"><AppNav title="提醒方式"/><div class="content stack mt-12">
  <div class="card stack"><h3>设备日历与日历闹铃</h3><van-radio-group v-model="profileId"><van-cell v-for="p in profiles.items" :key="p.id" :title="p.displayName" clickable @click="profileId=p.id"><template #right-icon><van-radio :name="p.id"/></template></van-cell></van-radio-group><van-button block round type="primary" :loading="busy" @click="calendar">导出未来31天日历与闹铃</van-button><p class="muted small">将ICS文件导入设备日历，并允许该日历的提醒权限。包含当前已生成任务；计划修改后需重新导入。系统时钟App的独立闹钟需客户端或系统接口支持，网页不能直接设置。</p></div>
  <van-cell-group inset title="状态栏与锁屏通知"><van-cell title="启用设备通知" :label="notificationPermissionText[permission]"><template #right-icon><van-switch :model-value="reminderPrefs.browser" @update:model-value="browserNotify"/></template></van-cell><van-cell title="页内提醒" label="打开系统时显示到期提醒"><template #right-icon><van-switch v-model="reminderPrefs.inPage"/></template></van-cell></van-cell-group>
  <p class="muted small">设备通知需要浏览器权限和HTTPS或本机localhost；锁屏显示由设备系统设置决定。当前网页不具备关闭浏览器后持续推送的能力，可结合设备日历和已配置的短信使用。</p>
  <van-cell-group inset title="语音播报"><van-cell title="到期语音提醒" :label="voiceSupported() ? '使用设备语音合成，点击启用后试听' : '当前设备不支持语音合成'"><template #right-icon><van-switch :model-value="reminderPrefs.voice" :disabled="!voiceSupported()" @update:model-value="voice"/></template></van-cell></van-cell-group>
  <div class="card stack"><h3>关联手机号短信</h3><template v-if="settings"><p>{{settings.smsConfigured ? '短信网关已配置' : '短信服务尚未配置，暂不能发送验证码或短信'}}</p><p>已关联：{{settings.phoneMasked || '未关联'}} {{settings.phoneVerified ? '（已验证）' : '（未验证）'}}</p><van-field v-model="phone" label="手机号码" placeholder="填写本人号码，国际号码带国家区号" maxlength="16" :disabled="!settings.smsConfigured||busy"/><van-button round plain :disabled="!settings.smsConfigured||busy" @click="send">获取绑定验证码</van-button><van-field v-model="code" label="验证码" maxlength="6" :disabled="!settings.smsConfigured||busy"/><van-button round plain :disabled="!settings.smsConfigured||busy" @click="verify">验证并关联手机号</van-button><van-cell title="同意接收到期提醒短信" label="需手机号验证通过，可随时关闭"><template #right-icon><van-switch :model-value="settings.smsEnabled" :disabled="!settings.phoneVerified||!settings.smsConfigured||busy" @update:model-value="sms"/></template></van-cell></template></div>
  <div class="card"><h3>最近投递记录</h3><p v-if="!history.length" class="muted">暂无记录</p><div v-for="(item,i) in history" :key="i" class="kv"><span>{{labels[item.channel] || item.channel}}</span><span>{{labels[item.status] || item.status}}<small class="muted" style="display:block">{{item.createdAt}}</small></span></div><p class="muted small">发送请求、网关受理和手机实际送达是不同状态，此处不会将受理记为送达。</p></div>
</div></div></template>
