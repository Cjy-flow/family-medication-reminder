# 基于 Spring Boot 的家庭用药智能问答提醒系统设计与实现

毕业设计项目：Spring Boot + MySQL + Vue 3，面向家庭用药管理、用药提醒与智能问答。

## 客户端形态

客户端为**响应式 Web 应用**（Vue 3 + Vite + Vant）：手机浏览器使用 H5 页面，桌面浏览器使用左侧导航布局。**不使用微信小程序**，也不依赖微信开发者工具；同一套代码同时覆盖手机、平板与电脑。

## 角色

- **普通用户**：管理本人及经授权的家庭成员档案、用药计划、提醒、记录、问答与统计。
- **家属（照护授权）**：仍是普通用户账号，通过家庭邀请与细粒度授权查看档案、协助管理计划、确认服药；权限可随时撤销。
- **管理员**：维护药品资料、管理账号、处置安全告警、查询审计日志。

系统不设医生或审核医生账号。线下医嘱由用户本人在「计划录入助手」中核对后录入，系统不提供诊断、处方、剂量调整或购药服务。

## 主要功能

- 家庭成员档案、既往病史/过敏史、药品有效期预警（不足 30 天高亮）。
- 用药计划、定时提醒、服药确认、延后/跳过、漏服补提醒与家属预警。
- 家庭照护：邀请、接受、细粒度授权与撤销；家属代录非处方药的家庭计划码。
- 本地药品资料库 + 外部大模型 API 的受控问答、问答历史与来源展示。
- 服药日历、依从情况与历史计划溯源。
- 管理后台：用户管理、安全告警、审计日志。

## 运行

Windows 可直接双击根目录 `启动系统.cmd`，结束使用时双击 `停止系统.cmd`。首次配置、日志及环境要求见 [Windows 启动说明](docs/windows-launcher.md)。

```powershell
$env:DB_PASSWORD='你的MySQL密码'
cd backend
mvn '-Dfile.encoding=UTF-8' -s .mvn/settings.xml spring-boot:run   # http://localhost:8080
```

前端：

```powershell
cd frontend
npm install
npm run dev      # http://localhost:5173
npm run dev:lan  # 手机与电脑同一 Wi-Fi 时使用
npm run build    # 生产构建，产物在 dist/
```

## 文档

- [开题报告与项目对齐说明](docs/proposal-alignment.md)
- [前端说明](frontend/README.md)
- [REST API 清单](docs/api-contract.md)
- [数据库初始化说明](database/README.md)
- [后端基础模块](backend/README.md)

## 边界

部分历史页面保留带提示的虚构演示降级；演示数据不能代替真实接口验收。图片模型与短信网关需自行配置后使用。系统不诊断、不生成处方、不调整剂量、不销售药品；演示数据必须为虚构数据。
