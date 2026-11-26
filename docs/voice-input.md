# 计划录入助手语音输入

进入“AI助手 → 计划录入助手”，选择“语音录入”。按住说话后，结果会回填到资料原文输入框，可继续用键盘更正或追加文字。溯源问答模块仅用于查询与解释，不再包含语音、拍照或录入计划操作。

按住按钮开始中文识别，松开后等待最终结果填回原文输入框，核对文字并同意发送给模型后点击“提取用药计划草稿”。再逐项核对药名、剂量、时间与日期，确认后才保存计划。按住时向上滑动超过65像素再松开可取消；拖回按钮方向后松开可继续完成。键盘也可按住空格或回车操作，Esc取消。最长60秒自动结束。

语音转文字使用浏览器SpeechRecognition服务，与大模型API Key独立。浏览器可能将音频交给其在线识别服务，具体由浏览器与系统决定，不保证离线；本项目不保存音频文件。转写后的文字经用户核对和同意后，通过现有外部模型提取结构化计划草稿，来源类型记为VOICE；不自动生成或保存计划。

需浏览器支持SpeechRecognition或webkitSpeechRecognition、允许麦克风访问，并使用HTTPS或电脑本机localhost。手机通过局域网HTTP地址访问时，可能无法直接使用网页语音输入，可使用手机系统键盘自带的语音输入。浏览器不支持、权限拒绝、无麦克风、无语音、网络失败和识别超时均会显示提示。

切换账号、档案、对话，退出语音模式、离开页面或切到后台时会取消当前识别，旧会话的迟到结果不会填入新输入框。未识别完的临时文字不会作为最终问题自动发送。

自动化检查覆盖松手确认、提前结束、取消后的迟到结果、权限和网络错误、最终文本为空、超时及60秒限制；实际麦克风收音和语音服务可用性需要在用户设备上验证。

接口行为参考：[MDN SpeechRecognition](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition)、[stop](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition/stop)、[abort](https://developer.mozilla.org/en-US/docs/Web/API/SpeechRecognition/abort)。
