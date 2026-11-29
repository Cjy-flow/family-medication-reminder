# 基于 Spring Boot 的家庭用药智能问答提醒系统设计与实现

毕业设计项目：Spring Boot + MySQL + 微信小程序，面向家庭用药管理、用药提醒与智能问答。

## 客户端形态

- **微信小程序**（`miniprogram/`，原生 WXML / WXSS / JS）：普通用户与家属的主要客户端，承载档案、提醒、服药记录、计划码、智能问答与家庭照护授权。
- **Web 管理后台**（`frontend/`，Vue 3 + Vite + Vant）：毕设交付范围仅 `/admin/**`（账号管理、安全告警处置、审计日志）。现有用户业务页面保留作开发参考与功能对照，不列入毕设客户端交付。

小程序与管理后台共用同一个 Spring Boot 后端与 MySQL 数据库，小程序不复制任何业务逻辑，所有越权校验都在服务端完成。

## 角色

- **普通用户**：在小程序管理本人及家庭成员的用药档案、用药计划、提醒、记录与问答。
- **家属（照护授权）**：仍是普通账号，通过邀请码建立细粒度照护授权，只能查看被授权档案的提醒与记录，权限可随时撤销。
- **管理员**：通过 Web 后台登录，管理账号、处置安全告警、查询审计日志。

系统不设医生或审核医生账号。线下医嘱由用户本人在小程序「接收用药计划」中核对后录入，系统不提供诊断、处方、剂量调整或购药服务。

## 主要功能

- 家庭成员档案（小程序或 Web 端新建与切换，含病史、过敏史）、用药计划、定时提醒、服药确认、延后/跳过；新建提醒支持**扫码录入药品**、剂量数值、库存数量与有效期。
- 家庭照护：小程序或 Web 端生成邀请码、家属认领并接受、细粒度授权与撤销；家属代录非处方药的计划码。
- 本地药品资料库 + 外部大模型 API 的受控问答、问答历史与来源展示；小程序支持拍照识图与语音输入（语音先转文字，核对后再发送）。问答与药品详情会提示**药物相互作用 / 过敏冲突**（本地可核对来源知识库），资料不足时明确说明并建议与医生/药师核对。
- 计划录入助手（小程序 + Web）：语音、药盒/药袋、纸质扫描、电子截图、长文本、表单填写六种方式，模型提取草稿后逐项人工核对，再保存为本人提醒或生成家庭计划码。**草稿可暂存不应用**（我的草稿列表支持继续编辑/删除，未确认不排提醒），丢弃会清空原文与图片，7 天未确认自动清理；已确认草稿幂等，不可复活。**保存时可勾选「立即开启用药提醒」**：不勾选则计划以「未启用」落库、不生成剂次，之后可在「我的用药计划」列表一键开启。
- **计划生命周期**：保存后可处于「提醒中 / 未启用 / 已暂停 / 已结束」等状态，统一在「我的用药计划」列表查看与操作；未启用的计划可开启提醒（按原时间规则排期，已过时刻记为跳过），暂停的计划可恢复。提醒仍由计划派生，未启用与暂停都不产生新的待服剂次。与「停止计划」（软删除、不可逆、保留历史）分层；过往计划保留「已暂停」筛选并可直接恢复。
- **用药统计**（Web `/statistics` + 小程序「用药统计」页）：按时服药率、漏服次数、药品消耗、剩余数量、预计耗尽时间、距有效期不足 30 天预警；Web 端可导出 UTF-8 BOM 的 CSV 报告。
- **Quartz 调度与漏服预警**：到点投递、漏服补提醒与授权家属站内预警、有效期预警，所有告警去重；短信渠道需真实网关配置。
- 管理后台：用户管理、安全告警、审计日志。
- **安全**：Spring Security + JWT、敏感字段 AES-256-GCM 加密、操作审计日志、可切换 Redis 缓存（默认 `simple`，部署设 `CACHE_TYPE=redis`）。

## 运行

Windows 可直接双击根目录 `启动系统.cmd`，结束使用时双击 `停止系统.cmd`。首次配置、日志及环境要求见 [Windows 启动说明](docs/windows-launcher.md)。

```powershell
$env:DB_PASSWORD='你的MySQL密码'
cd backend
mvn '-Dfile.encoding=UTF-8' -s .mvn/settings.xml spring-boot:run   # http://localhost:8080
```

微信小程序（用户与家属端）：

用微信开发者工具导入 `miniprogram/`，AppID 已写入工程配置。真机预览需把 `miniprogram/utils/config.js` 的地址改成电脑局域网 IP，详见 [小程序说明](miniprogram/README.md)。

Web 管理后台（`frontend/` 中仅 `/admin/**` 属于毕设交付；用户端页面保留作参考）：

```powershell
cd frontend
npm install
npm run dev      # http://localhost:5173，管理员登录后进入 /admin
npm run build    # 生产构建，产物在 dist/
```

管理员登录后进入 `/admin`；用户端页面仅用于开发对照，不作为毕设客户端演示。

新增运行变量（均可选，见 [后端说明](backend/README.md) 与 [开题对照](docs/proposal-alignment.md)）：`APP_CRYPTO_KEY`（生产必须设置）、`CACHE_TYPE=redis` / `REDIS_HOST` / `REDIS_PORT`、`QUARTZ_ENABLED`、`REMINDER_MISSED_WINDOW_MINUTES`、`REMINDER_EXPIRY_ALERT_DAYS`、`AI_VISION_MODEL` / `AI_SPEECH_PATH`。

## 验证

```powershell
cd backend;  mvn -q -o test                          # 99 项
cd frontend; node --test tests/*.test.mjs           # 38 项
cd frontend; npx vite build                        # 生产构建
node .tmp/check-miniprogram.js                     # 小程序静态校验
```

端到端验收（需本机 MySQL 已按 `.env.launcher` 配置，临时占用 8081 端口，跑完自动关闭）：

```bash
bash scripts/verify-plan-lifecycle.sh              # 19 项：注册→建档→草稿暂存/丢弃→确认→暂停/恢复
```

脚本覆盖「用药档案 / 用药计划 / 用药提醒」完整链路，可作为答辩时的可复现验收材料。

## 文档

- [开题报告与项目对齐说明（含逐项查缺补漏对照表）](docs/proposal-alignment.md)
- [开题对照检查报告（2026-11-29，含缺口清单与验证记录）](docs/开题对照检查报告-2026-11-29.md)
- [前端说明](frontend/README.md)
- [REST API 清单](docs/api-contract.md)
- [数据库初始化说明](database/README.md)
- [后端基础模块](backend/README.md)

## 边界

部分历史页面保留带提示的虚构演示降级；演示数据不能代替真实接口验收。图片模型与短信网关需自行配置后使用。系统不诊断、不生成处方、不调整剂量、不销售药品；演示数据必须为虚构数据。
