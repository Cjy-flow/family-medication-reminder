import { createApp } from 'vue'
import { createPinia } from 'pinia'
import 'vant/lib/index.css'
import App from './App.vue'
import router from './router'
import { installAutofillGuard } from './utils/autofill'
// 副作用导入：进首帧前就把本机的长者模式偏好挂到 <html> 上，避免先小字再放大闪一下
import './utils/elderMode'
import './styles/global.css'

createApp(App).use(createPinia()).use(router).mount('#app')

// 挂载后再装：首屏的表单（登录页）已经渲染出来，一次扫描即可覆盖；
// 之后的弹窗与动态表单由 MutationObserver 接管
installAutofillGuard()
