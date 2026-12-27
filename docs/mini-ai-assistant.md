# 家庭用药助手 · 原生微信悬浮问答

## 项目接入

项目已在 `miniprogram/app.json` 全局注册 `ai-float-ball`。目前 24 个页面中，登录和重设密码无登录会话，其余 22 个业务页各使用一个实例。智能问答与计划录入由 `wx:if / wx:else` 互斥展示，底栏没有第二个入口。开关复用「我的 → 设置 → AI 问答悬浮球」，默认关闭。

`miniprogram/components/ai-float-ball/` 中的四个 index 文件与 stream.js、playback.js 和共享组件 `ai-composer`（含 voice.js） 一起使用。球由原生 movable-area 和 movable-view 承载，空白区域允许点击和滚动。小窗用固定定位。共享模块按逻辑 px 计算屏幕坐标和当前页面的视口坐标，优先使用当前底栏实例在本次视口下测得的上沿。没有底栏时只保留安全区和边距。依赖原项目的 `utils/ai-float.js`、`utils/audio.js`、`utils/recorder.js`、`utils/api.js`、`utils/config.js`、`getApp().globalData.user.id` 和 `getApp().getSession()`。语音识别不再使用微信同声传译插件：`voice.js` 通过全局 `RecorderManager` 录 PCM（与智能问答页、计划录入助手共用 `utils/recorder.js` 租约），前端补 WAV 头后上传 `POST /ai/transcriptions` 转写，因此 `app.json` 不需要声明 `plugins`，开发者工具也不会因插件未授权而启动失败。账号设置与上次坐标由共享模块维护。位置写入 `float_ball_pos` 的 {x,y}，另存归属账号和分账号副本。y 采用逻辑屏幕像素，显示时减去页面视口起点。窗口变窄只修正当前显示值。

### 共用输入栏

智能问答与浮窗共用 `components/ai-composer`。语音和图片均需用户手动发送。相机与「拍照/相册」一次只选一张，先上传至 `POST /ai/images`，发送时传 imageId。后端复用图片归属校验和已有视觉模型，视觉答复通过一个 delta 返回。上线需配置 uploadFile 合法域名，并在隐私指引声明相机、相册、语音转写和模型读图的用途。
有问答档案时，浮窗默认按该档案咨询，每次发送前确认。点击标题下的档案名可切到页面问答。没有档案时直接进入页面问答，问题只在本页临时显示。账号、档案或录入对象变化会清空当前会话并取消在途问答。录入计划入口复用 plan-assistant 组件，非标签页使用 navigateTo 保留页面栈。

浮窗调用 `GET /ai/conversations?profileId=…` 与 `GET /ai/conversations/{id}?profileId=…`。两个接口均复核当前账号的档案访问权限和会话归属。列表先按账号和档案筛选有效会话，再按置顶和时间排序取前 20 条。独立问答页保留原有不带 profileId 的请求方式。部署时先更新后端，无需迁移数据库。

### 最小宿主页

在 app.json 合入如下全局注册。已有宿主页无需重复注册或再加一个组件。

```json
{
  "usingComponents": {
    "ai-float-ball": "/components/ai-float-ball/index"
  }
}
```

```xml
<ai-float-ball id="floatingAI" scene="HOME" initial-open="{{false}}"
  profile-id="{{profileId}}" profile-name="{{profileName}}"
  bind:open="onAssistantOpen" bind:close="onAssistantClose" bind:send="onAssistantSend" />
```

```js
Page({
  data: { profileId: '', profileName: '' },
  onAssistantOpen() {
    this.selectComponent('#floatingAI').openPanel()
  },
  onAssistantClose() {},
  onAssistantSend(event) {
    // event.detail.text 已由组件提交。这里仅接收通知，不再请求或记录问题正文。
  }
})
```

`initialOpen` 为 Boolean，默认 false。已开启悬浮球并且页面可见时，设 true 可首次自动展开。页面可自行决定是否响应 open。小窗保留原页面的输入、滚动及草稿。标题固定为「AI问答」，左侧可打开历史抽屉或新建对话，右侧可切换播报或关闭小窗。选择一条历史会话可在原窗口接着提问。新建时只重置当前会话，不删除已保存的历史。

浮窗喇叭、独立问答的自动播报和设置页共用本机原有的 `autoSpeakAi`。未设置时默认开启。静音立即停止播放并清空队列，恢复后仅播报新问题的完整回复。历史回复不会自动重播。

## 接口与配置

- 小程序地址来自 `miniprogram/utils/config.js` 的 getBaseUrl()，包含 `/api/v1`。请求复用当前会话 Bearer 令牌。不要把密钥放进小程序。
- `POST /ai/ask/page/stream` 默认只接收 page、question、可选 profileId、用户主动选择的 imageId。档案 ID 用于鉴权，模型只接收问题、白名单页面说明和用户选择发送的图片。页面说明在 AiAuthorizedContextRepository.pageHelp。页面模式保留本页可视记录，每次提问独立处理。
- `POST /ai/ask/stream` 只在单次确认后使用，要求 profileId。浮窗默认走这条路径，可传 conversationId 接着历史会话提问；服务端用 `resolveConversation` 校验本人、当前档案和 ACTIVE 状态，写入同一套 `ai_conversations / ai_messages`。页面问答流不写历史。两条路径都经过 AiConversationService 的原权限、审核与拒答规则。原 JSON 接口保持有效。
- 流响应为 UTF-8 的 text/event-stream。服务端将外部兼容接口的 delta 与 [DONE]，或 Ollama 的 message 与 done 统一为下例。只有正常结束并完成事务才写 done。错误用 event: error 和 data 中的 code。异常 EOF 不播报，不自动重试。每次请求只发送一次。
- 现有 AI 配置位于 `backend/src/main/resources/application.yml` 的 app.ai。保留 AI_PROVIDER、AI_API_BASE_URL、AI_API_PATH、AI_API_MODEL、AI_API_KEY 或 OLLAMA_BASE_URL、OLLAMA_MODEL。外部提供方需要支持流式输出。
- `POST /ai/reply-speech/mp3` 接收 {"text":"你好"}，返回 {"url":"/ai/reply-speech/标识.mp3"}。wx.downloadFile 只向同一后端携带登录凭证下载。GET 只允许同一用户读取一次，音频在服务端内存最多保留 120 秒、24 条。多实例部署应让合成与下载落在同一实例。旧 WAV 接口继续使用。
- 语音合成和编码在后端本地完成。演示机在 .env.launcher 设置 AI_LOCAL_TTS_EXECUTABLE=windows-sapi，并由 AI_LOCAL_MP3_EXECUTABLE 指定 FFmpeg。其他服务器可使用带 cmn 音色的 eSpeak NG 可执行路径和带 libmp3lame 的 FFmpeg。未配置或处理失败会明确报错。

```text
event: delta
data: {"content":"你好"}

event: done
data: {"conversationId":""}

```

## 上线与真机检查

1. 语音识别使用小程序自带 `RecorderManager` + 后端 `POST /ai/transcriptions` 转写，不再依赖「微信同声传译」插件；`app.json` 不声明 `plugins`，无需在公众平台申请插件，开发者工具可直接启动模拟器。需要仅文字调试时仍可运行 `node scripts/preview-ai-text.cjs` 生成文本调试副本。
2. 在「用户隐私保护指引」声明麦克风用途并发布。建议文案为「当你主动按住说话时，使用麦克风录制最长 60 秒的语音并上传到本系统后端转写为文字。正常松手后，转写结果先填入输入栏，由你核对并发送。取消或录音过短时不提交问题。可随时改用文字。」录音仅用于本次转写，不保存用于其他用途；后端需配置可用的语音识别服务（`AI_SPEECH_PATH` / 外部 ASR）。
3. 正式环境使用 HTTPS，配置 request 与 downloadFile 合法域名。开启域名校验，用测试账号验证 MP3 下载和播放。源码项目的开发者工具当前选择基础库 3.18.1，需额外选择 2.20 系列验证兼容性。
4. 真机验证 iOS 首次播放手势、暂停继续、长按停止、真实麦克风授权与录音回调、后端转写。分别检查 iOS 和 Android 的球外点击、滚动、软键盘、侧滑返回、跨页位置与安全区。原生球松手停在原处，移动达到 6px 后即使回到起点也不能触发点击。小窗初次至少占屏幕高度的三分之一，空间不足时以可用区域为限。标题中央可移动整窗，上下边缘单独调高度，左上、左下、右下角可同时调宽高。缩放不应改变球的样式和位置。打开/关闭为 180ms opacity + scale。实际时长取决于微信渲染层对 transform 的支持。
5. Nginx 示例仅作部署参考。将 upstream 名称替换为实际后端。应用已发送 X-Accel-Buffering: no。

```nginx
location ^~ /api/v1/ai/ask/ {
    proxy_pass http://medremind_backend;
    proxy_http_version 1.1;
    proxy_buffering off;
    proxy_cache off;
    gzip off;
    proxy_read_timeout 90s;
}
```

## 测试入口

- `node --test scripts/test-ai-float.cjs` 覆盖宿主事件、坐标、安全区、面板、录音、跨块解码、重试、授权失效和队列竞态。微信 API 由测试替身提供。
- 后端的 AiStreamReaderTest 与 UserDataIsolationTests 覆盖协议解析、流式权限、异常终止与一次性音频。设置 TEST_MP3=true 并配置上文两项本地语音环境变量后，后端测试包含真实合成、FFmpeg 解码与鉴权下载。模型使用测试数据，不发送真实健康信息。
