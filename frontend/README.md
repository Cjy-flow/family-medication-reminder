# Web 端（Vue 3 + Vite + Vant）

本项目有两套前端，账号与业务接口共用：

| 前端 | 目录 | 使用者 | 功能 |
|---|---|---|---|
| 微信小程序 | `miniprogram/` | 普通用户、家属 | 注册、建档、提醒、记录、计划码、问答、家庭照护授权、改密 |
| Web 管理后台 | `frontend/` | 管理员 | 毕设交付仅 `/admin/**`；用户端业务页面保留作开发参考，不列入交付 |

管理员登录后进入 `/admin`。用户端页面（`/`、`/profiles`、`/reminders` 等）仅用于开发对照，不作为毕设客户端演示。

## 运行方式

```powershell
cd frontend
npm install
npm run dev      # http://localhost:5173
npm run build    # 产物输出到 dist/
```

接口默认走同源相对路径 `/api/v1`，由 Vite 开发服务器转发到本机后端 `http://127.0.0.1:8080`。指向别的后端时：

```powershell
$env:VITE_API_BASE_URL='http://localhost:8080/api/v1'
```

## 页面

用户端（登录后可见）：

| 页面 | 路径 | 说明 |
|---|---|---|
| 登录 / 注册 | `/login`、`/register` | 用户、家属、管理员共用入口 |
| 首页 | `/` | 今日提醒、当前档案与常用入口 |
| 用药提醒 | `/reminders`、`/reminders/new`、`/reminders/:id` | 提醒列表、新建（支持扫码选药、剂量/库存/有效期录入、相互作用风险提示）、详情与确认/延后 |
| 用药计划 | `/reminders/plans`、`/reminders/plan-history` | 计划列表与历史版本 |
| 计划录入助手 | `/plan-assistant` | 文字/语音/拍照提取计划草稿，人工核对后保存 |
| **用药统计** | `/statistics` | 按时服药率、漏服次数、药品消耗与剩余量、预计耗尽时间、有效期 30 天预警；可导出 CSV 报告 |
| 家庭计划码 | `/plans/invitation`、`/plan-codes` | 接收或生成家庭计划码 |
| 服药记录 | `/records`、`/calendar` | 记录列表与日历视图 |
| 用药档案 | `/profiles`、`/profiles/new`、`/profiles/:id` | 建档、切换与维护；详情展示并可编辑**病史、过敏史**（用于问答风险提示） |
| 药品知识 | `/medicines`、`/medicines/:id` | 说明书、条码与**带来源/版本的相互作用条目**；资料不足时提示与医生/药师核对 |
| 智能问答 | `/ai` | 带来源引用的受控问答，支持图片与语音转文字 |
| 家庭与照护 | `/family` | 邀请码、授权项与撤销 |
| 消息 | `/notifications` | 提醒与系统消息 |
| 我的 | `/profile`、`/account`、`/settings`、`/safety`、`/about` | 账号资料、改密、注销与偏好设置 |

管理后台（仅 `ADMIN`）：

| 页面 | 路径 | 说明 |
|---|---|---|
| 概览 | `/admin` | 待处置告警、受限告警、用户数、审计记录与最近处置 |
| 安全告警处置 | `/admin/alarms` | 处置动作必须填写说明；高风险未处置前不解除限制 |
| 用户管理 | `/admin/users` | 查看账号、封禁/解封、注销、重置密码、新增测试用户 |
| 审计日志 | `/admin/audit-logs` | 按动作 / 结果 / 关键字筛选，分页查询留痕 |

未登录访问受保护页面会先跳 `/login`；普通用户访问 `/admin/**` 会提示无权并回到首页。

## 权限边界

三层控制，前端只负责体验：

1. 路由守卫：用户页面要求登录；`/admin/**` 额外要求 `ADMIN`，非管理员会被挡回首页；
2. 后端 `SecurityConfig`：`/api/v1/admin/**` 需要 `ROLE_ADMIN`，这是真正的边界；
3. 写操作全部写入 `audit_logs`，包含操作人、对象与结果。

## 演示数据

请求层 `src/api/request.js` 优先请求后端；当后端未启动（网络错误）或接口返回 404/405/501 时，会降级到 `src/mock/` 里的虚构数据，并在页面提示「演示数据模式」。演示数据只存在于内存，刷新即恢复。

| 用户名 | 密码 | 角色 |
|---|---|---|
| `admin` | `admin1234` | 管理员 |
| `demo` | `demo1234` | 普通用户（已建档） |
| `guardian` | `guardian1234` | 家属（已获得 demo 的照护授权） |

真实后端的管理员账号由 `BootstrapDataConfiguration` 初始化，角色为 `ADMIN`；普通用户与家属也可直接在 Web 端登录，或使用小程序。

## 目录

```
src/
├── App.vue                 用户端侧栏 + 管理后台布局 + 提醒/AI 浮层
├── router/index.js         用户端业务路由、/login、/register、/change-password、/admin/**
├── layouts/AdminLayout.vue 深色左侧导航 + 顶栏，窄屏收敛为顶部横向导航
├── views/
│   ├── auth/               登录、注册、强制改密
│   ├── admin/              概览、告警、用户、审计
│   ├── account/            账号资料、改密、注销
│   ├── plans/              计划录入、计划码、提醒渠道
│   ├── profile/            用药档案
│   ├── reminder/           提醒、记录、日历、计划历史
│   ├── medicine/           药品知识
│   ├── statistics/         用药统计与 CSV 报告导出
│   ├── family/             家庭与照护
│   ├── ai/                 智能问答
│   └── *.vue               首页、消息、我的、设置、安全边界、关于
├── api/                    业务接口与 admin/auth/http/request
├── mock/                   离线演示数据
└── components/             侧栏、底栏、提醒条、语音输入、AI 悬浮球等
```

## 本地校验

```powershell
node --test tests/*.test.mjs                        # 会话、隔离、语音、浮层等 38 项
npx vite build --outDir .tmp/build-check --emptyOutDir false
```

统计页的 CSV 导出用 `fetch` 直接读取 `Content-Disposition`，不经过全局 `http` 拦截器；导出内容带 UTF-8 BOM，Excel 双击打开不会把中文显示成乱码。
