import { ref, watch } from 'vue'

/*
 * 长者模式（适老化界面）：放大全站文字与点击区域。
 *
 * 偏好存在本机而不是账号上：给长辈用的那台手机，无论登哪个账号都应该是大字，
 * 换个账号就缩小回去反而是事故。因此它不进按用户隔离的提醒偏好（utils/preferences.js），
 * 用一个独立的 localStorage 键。
 *
 * 实现方式是给 <html> 挂 elder-mode 类：global.css 里按这个前缀覆盖 Vant 的
 * CSS 变量（cell、field、button、dialog 等全站组件随之放大）和常用文本类，
 * 页面结构不动——重排版面远比放大文字更容易把界面弄坏。
 */
const KEY = 'medremind.elder-mode'

function readInitial() {
  try {
    return localStorage.getItem(KEY) === '1'
  } catch (error) {
    // 隐私模式禁用 localStorage 时退回关闭，不影响功能
    return false
  }
}

export const elderMode = ref(readInitial())

const apply = (on) => {
  document.documentElement.classList.toggle('elder-mode', on)
}

// 模块在 main.js 里首个 import 执行，此时 document 已就绪；首帧就是正确的字号
apply(elderMode.value)

watch(elderMode, (on) => {
  apply(on)
  try {
    localStorage.setItem(KEY, on ? '1' : '0')
  } catch (error) {
    // 写入失败只影响下次打开时的记忆，当前会话的大字仍然生效
  }
})
