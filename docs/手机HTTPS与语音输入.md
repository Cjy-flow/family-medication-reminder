# 手机 HTTPS 与语音输入

## 已完成的项目配置

- 新增项目根目录 `手机HTTPS预览.cmd`，使用独立端口 5175，不占用原来的 5173/5174。
- 使用项目现有 JDK 的 keytool 创建本地测试 CA 和带电脑 IP 的服务器证书，无须安装其他证书工具。
- 私钥与密码只存放在 `.run/mobile-https/`，不进入 Git，也不通过前端下载接口公开。`outputs/mobile-https/phone-ca.cer` 只有公开的 CA 证书。
- HTTP、HTTPS 均通过前端代理访问后端；后端只接受来自本机回环代理的转发协议头。
- 不会自动向电脑或手机的系统信任库安装证书。

## 在手机操作

1. 电脑先运行 `启动系统.cmd`，再双击 `手机HTTPS预览.cmd`，保持 HTTPS 预览窗口运行。
2. 用数据线将项目 `outputs/mobile-https/phone-ca.cer` 复制到自己的测试手机。不要复制 `.p12` 或 `password.txt`。
3. 在 Android 设置中搜索“安装证书”，选择安装 **CA 证书**，从文件中选择 `phone-ca.cer`，由你确认安装。具体菜单依系统版本不同，通常在“安全与隐私 → 更多安全设置 → 加密与凭据”附近。这会让手机信任本项目的本地测试 CA；测试结束后可在“用户凭据/用户证书”删除 `MedRemind Local Test CA`。
4. 手机与电脑使用同一路由器网络，打开 **https://192.168.1.6:5175**。若电脑 IP 改变，以脚本打印的网址为准，重新运行脚本会生成该 IP 的证书。
5. 确认证书正常受信任、浏览器没有证书错误后，再点击语音按钮，并在手机上允许该站点使用麦克风。若出现证书错误，应检查证书安装、IP 和设备时间，不要直接忽略错误继续使用。

目前公开证书的 SHA256 指纹：`E7F33165624812CB98640A16344D1A9488B7199B4BF8CCC76BBF866EAA875147`。重新生成测试 CA 后指纹会变化，以电脑脚本打印的指纹为准。

## 浏览器兼容与临时办法

HTTPS 解决的是安全上下文限制，不保证所有浏览器都实现了 `SpeechRecognition`，也不保证浏览器使用的在线识别服务在当前网络可达。如果证书和权限都正常，但仍提示“不支持语音”或“网络错误”，可以先用手机键盘自带的语音输入，把识别出的文字填进文本框后发送。当前项目的语音识别调用浏览器服务，并非直接调用文字/图像大模型的 API Key。

参考：[MDN 麦克风访问与安全上下文](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia)、[MDN SpeechRecognition 兼容性](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition)、[Vite HTTPS 配置](https://vite.dev/config/server-options#server-https)。

## 手机键盘布局

项目已监听手机视觉视口与输入框聚焦状态。键盘展开时，底部标签栏不再停在键盘上方；输入框单独移动到可见区域。键盘收起后，标签栏恢复。浏览器工具栏的轻微伸缩、桌面窗口缩放和双指缩放不会按键盘处理。
