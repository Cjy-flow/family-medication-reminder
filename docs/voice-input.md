# 计划录入助手语音输入

进入“AI助手 → 计划录入助手”，选择“语音录入”。按住说话后，结果会回填到资料原文输入框，可继续用键盘更正或追加文字。溯源问答模块仅用于查询与解释，不再包含语音、拍照或录入计划操作。

按住按钮开始中文识别，松开后等待最终结果填回原文输入框，核对文字并同意发送给模型后点击“提取用药计划草稿”。再逐项核对药名、剂量、时间与日期，确认后才保存计划。按住时向上滑动超过65像素再松开可取消；拖回按钮方向后松开可继续完成。键盘也可按住空格或回车操作，Esc取消。最长60秒自动结束。

语音转文字使用浏览器SpeechRecognition服务，与大模型API Key独立。浏览器可能将音频交给其在线识别服务，具体由浏览器与系统决定，不保证离线；本项目不保存音频文件。转写后的文字经用户核对和同意后，通过现有外部模型提取结构化计划草稿，来源类型记为VOICE；不自动生成或保存计划。

需浏览器支持SpeechRecognition或webkitSpeechRecognition、允许麦克风访问，并使用HTTPS或电脑本机localhost。手机通过局域网HTTP地址访问时，可能无法直接使用网页语音输入，可使用手机系统键盘自带的语音输入。浏览器不支持、权限拒绝、无麦克风、无语音、网络失败和识别超时均会显示提示。

切换账号、档案、对话，退出语音模式、离开页面或切到后台时会取消当前识别，旧会话的迟到结果不会填入新输入框。未识别完的临时文字不会作为最终问题自动发送。

自动化检查覆盖松手确认、提前结束、取消后的迟到结果、权限和网络错误、最终文本为空、超时及60秒限制；实际麦克风收音和语音服务可用性需要在用户设备上验证。

接口行为参考：[MDN SpeechRecognition](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition)、[stop](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition/stop)、[abort](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition/abort)。

## 小程序端（智能问答）

小程序「智能问答」的语音输入不走浏览器 SpeechRecognition，而是录音后交给服务端转写：

1. 输入条右侧波形按钮切换到语音模式；按住「按住 说话」，松开转成文字，上滑超过 60 像素松开取消，最长 60 秒。
2. 录音先用 `format: 'PCM'` 录裸数据（16 kHz / 单声道 / 16 bit），再由前端补 44 字节 WAV 头。原因是多数 Android 机型并不真正支持 `format: 'wav'`，会静默降级成 webm 或直接 `start` 失败；开发者工具基于 Chromium，同理只能录出 webm，所以语音要在手机预览/真机上测。松手后上传到 `POST /api/v1/ai/transcriptions`（multipart 字段 `file`），后端转发 DeepSeek `POST /v1/tools/asr`。
3. 录音前依次检查隐私授权（`wx.getPrivacySetting` / `wx.requirePrivacyAuthorize`）与 `scope.record`：没问过就主动申请，被拒过就引导 `wx.openSetting`。底层报错会按 `banned`（后台隐私指引未声明麦克风）、`privacy`（用户未同意指引）、`auth/deny`（系统权限被拒）、`recording`（上一段未结束）分别提示，其余错误原样带出，便于定位机型问题。
4. 返回的文字**回填输入框，不自动发送**；用户可以先用键盘更正，再点发送。这样识别错误不会被当成用户本人的提问写进对话。
5. 音频只在内存中转发，不落盘、不写日志；审计只记字节数、时长与字数，不记正文。转写文字为空或服务不可用时提示重试。

首次使用会由 `utils/audio.js` 在运行时调用 `wx.authorize({ scope: 'scope.record' })` 申请麦克风，授权用途写在自定义弹窗里；**`app.json` 的 `permission` 字段只支持 `scope.userLocation`，不能写 `scope.record`**，写了会被开发者工具判为「无效的 app.json permission["scope.record"]」，因此项目已在 `app.json` 中移除该段配置。同时小程序后台「设置 → 服务内容声明 → 用户隐私保护指引」要勾选**麦克风**，否则录音接口会直接拒绝（报 `banned`）。拍照识图同理需声明相机/相册用途；真机还需配置 request、uploadFile、downloadFile 的合法域名。开发者工具中可勾选「不校验合法域名」联调本地 HTTP 后端。
