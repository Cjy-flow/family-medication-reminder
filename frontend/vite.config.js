import { defineConfig } from 'vite'
import { readFileSync } from 'node:fs'
import vue from '@vitejs/plugin-vue'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { VantResolver } from '@vant/auto-import-resolver'

/*
 * 开发/预览时把 /api 转发到本机后端。
 *
 * 这么做是为了让手机等局域网设备也能连上真后端。原本浏览器是直连
 * http://localhost:8080 的，在手机上 localhost 指的是手机自己，必然失败，
 * 只能退回演示数据；而把地址改成电脑的局域网 IP，又会撞上后端只放行
 * localhost:5173 的 CORS 白名单（见 backend 的 CorsConfig）。
 * 改成"前端同源请求 /api + 由开发服务器转发"后，两个问题一起消失：
 *   1) 浏览器只访问 http://<电脑IP>:5173 这一个源，压根不产生跨域请求；
 *   2) 转发时**不要**设 changeOrigin：Host 头会保留成浏览器访问用的地址，
 *      与 Origin 一致，后端的 CORS 过滤器据此判定为同源请求并跳过检查。
 *      一旦设了 changeOrigin，Host 变成 127.0.0.1，Origin 仍是局域网地址，
 *      就会被判定为跨域并因不在白名单里而 403。
 *
 * 目标用 127.0.0.1 而不是 localhost：Windows 上 localhost 可能解析到 ::1，
 * 而后端只监听 IPv4，转发会以 ECONNREFUSED 失败。
 */
const apiProxy = {
  '/api': {
    target: 'http://127.0.0.1:8080',
    xfwd: true
  }
}
const https = process.env.MEDREMIND_HTTPS_PFX ? {
  pfx: readFileSync(process.env.MEDREMIND_HTTPS_PFX),
  passphrase: readFileSync(process.env.MEDREMIND_HTTPS_PASSWORD_FILE, 'utf8').trim()
} : undefined
const phoneCertificate = () => ({
  name: 'phone-public-ca',
  configureServer(server) {
    if (!https || !process.env.MEDREMIND_PHONE_CA) return
    server.middlewares.use('/phone-ca.cer', (req, res) => {
      if (req.method !== 'GET') { res.statusCode=405; res.end(); return }
      res.setHeader('Content-Type','application/pkix-cert')
      res.setHeader('Content-Disposition','attachment; filename="phone-ca.cer"')
      res.end(readFileSync(process.env.MEDREMIND_PHONE_CA))
    })
  }
})

export default defineConfig({
  plugins: [
    phoneCertificate(),
    vue(),
    AutoImport({ imports: ['vue', 'vue-router', 'pinia'], resolvers: [VantResolver()] }),
    Components({ resolvers: [VantResolver()] })
  ],
  server: { port: 5173, proxy: apiProxy, https },
  preview: { proxy: apiProxy }
})
