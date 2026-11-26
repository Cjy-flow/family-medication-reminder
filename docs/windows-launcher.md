# Windows 启动说明

在项目根目录双击 `启动系统.cmd`。脚本会检查 JDK 17 或以上、Maven、Node.js 18 或以上（建议 22），检查 MySQL，依次启动后端 8080 和前端 5173，确认就绪后打开浏览器。无需打开 Navicat。

首次运行需要网络下载 Maven/前端依赖，可能较慢。MySQL 数据库账号需具有应用初始化所需权限；后端按照既有 application.yml 和 Flyway 迁移规则连接及初始化数据库，脚本不会导入旧备份、清空数据库或覆盖已有数据。已有正常服务会被复用，脚本不会自动重新加载由 IDEA 等工具启动的旧后端；代码修改后应重启对应服务。

## 配置

默认沿用系统环境变量和 `backend/src/main/resources/application.yml`。若需填写本机数据库密码或模型密钥，将根目录 `launcher.env.example` 复制为 `.env.launcher`，取消需要配置的行前面的 `#` 并填写值。该文件是简单的 `NAME=value` 格式，不支持命令执行、变量展开或多行值；带空格的值可加引号，行尾不要追加注释。脚本不打印配置值。

`.env.launcher` 已由项目 `.gitignore` 的 `.env.*` 规则排除；提交毕设时只保留示例文件，移除本机配置。更换配置后，需要先停止由脚本启动的系统，再重新启动。未配置外部模型密钥不影响基本用药管理服务启动，但会影响外部 AI 调用。

本机 MySQL 未启动时，脚本会尝试启动唯一匹配的 MySQL/MariaDB Windows 服务。若没有权限，右键 `启动系统.cmd` 选择“以管理员身份运行”，或先从 Windows 服务中启动 MySQL。存在多个实例时设置 `MYSQL_SERVICE_NAME`，远程数据库不会尝试启动本机服务。

## 停止与排查

图片识别另外配置 `AI_VISION_MODEL`；留空时图片入口会提示尚未配置，不影响手动录入。短信需要 `SMS_GATEWAY_URL` 和可选 `SMS_GATEWAY_TOKEN`，并由用户验证手机号后启用。网关协议与设备提醒限制见 [功能对照](proposal-alignment.md)。

双击 `停止系统.cmd` 仅停止本脚本记录的前后端进程及其子进程，不停止 MySQL，也不停止 IDEA 等工具手动启动的服务。关闭浏览器或启动窗口不代表停止服务。

运行日志位于项目根目录 `.run/Backend.log`、`.run/Backend.error.log`、`.run/Frontend.log` 和 `.run/Frontend.error.log`。脚本校验环境但不启动服务的命令为：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\start.ps1 -Action Check
```

启动超时后后台进程可能仍在下载或启动，可查看日志后再次启动或使用停止脚本。端口占用时先确认对应进程，不要随意结束其他 Java 或 Node 进程。更换电脑时复制整个项目目录，脚本会基于自身位置定位源码和 Maven 缓存。
