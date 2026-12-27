// 仅含文字问答与本地播报的调试副本（语音识别走自身录音+后端转写，正常工程已无需此脚本）。保留真实问答与播报接口，不构造语音结果。
const fs = require('node:fs')
const path = require('node:path')
const project = path.resolve(__dirname, '..')
const src = path.join(project, 'miniprogram')
const tmp = path.join(project, '.tmp')
fs.mkdirSync(tmp, { recursive: true })
const out = fs.mkdtempSync(path.join(tmp, 'assistant-text-'))
// 按内容复制，避免受 Windows 文件属性、时间戳或复制权限影响。
function copyTree(source, target) {
  if (fs.statSync(source).isDirectory()) {
    fs.mkdirSync(target, { recursive: true })
    for (const file of fs.readdirSync(source)) copyTree(path.join(source, file), path.join(target, file))
  } else {
    fs.writeFileSync(target, fs.readFileSync(source))
  }
}
for (const name of ['assets', 'components', 'custom-tab-bar', 'pages', 'utils', 'sitemap.json', 'app.js', 'app.wxss', 'project.config.json']) {
  copyTree(path.join(src, name), path.join(out, name))
}
const config = JSON.parse(fs.readFileSync(path.join(src, 'app.json'), 'utf8'))
if (config.plugins) {
  delete config.plugins.WechatSI
  if (!Object.keys(config.plugins).length) delete config.plugins
}
fs.writeFileSync(path.join(out, 'app.json'), JSON.stringify(config, null, 2))
fs.writeFileSync(path.join(out, 'components/ai-composer/voice.js'),
  "module.exports = { begin(state) { state('', '文字调试版未启用语音识别，请打字提问'); return null } }\n")
console.log(out)
