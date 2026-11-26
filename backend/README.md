# 后端基础模块

当前实现范围：认证、JWT、密码 BCrypt、统一错误响应、基础角色初始化、健康检查和 OpenAPI 页面。

## 启动前配置

1. 数据库迁移已由 Flyway 接管（见下节），首次启动会自动建库建表，无需再手工执行 SQL。
2. 在 PowerShell 配置本次会话变量：`$env:DB_PASSWORD='你的MySQL密码'`。
3. 可选：设置不少于 32 个字符的 `$env:JWT_SECRET`。
4. 在本目录运行：`mvn '-Dfile.encoding=UTF-8' -s .mvn/settings.xml spring-boot:run`。

服务默认地址：`http://localhost:8080`；接口文档：`http://localhost:8080/swagger-ui/index.html`。

`.mvn/settings.xml` 将 Maven 依赖缓存放在工作区的 `work/m2`，避免使用当前机器无写权限的全局缓存目录。

> 在 IntelliJ IDEA 中运行时，请在 Run Configuration 的 Environment variables 里配置 `DB_PASSWORD`，并注意**修改代码后要重启该运行配置**，否则运行的仍是旧 class。

## 数据库迁移（Flyway）

- 迁移脚本唯一存放在 `../database/migrations/`，由 `pom.xml` 在构建时复制到 classpath 的 `db/migration/`，不需要维护两份 SQL。
- 配合 `spring.datasource.url` 中的 `createDatabaseIfNotExist=true`，全新环境可以直接启动：数据库不存在则自动创建，表不存在则执行 `V1` 建表。
- 已配置 `baseline-on-migrate: true` + `baseline-version: 1`：如果库已经用 Navicat 手工建过表，Flyway 会把现有结构 baseline 到版本 1 并跳过 `V1`，不会重复建表。

## 错误响应约定

统一响应体 `{code, message, traceId, details}`，状态码映射如下：

| 场景 | 状态码 | code |
|---|---|---|
| 参数校验失败 | 400 | `VALIDATION_ERROR` |
| 请求体不是合法 JSON | 400 | `INVALID_BODY` |
| 未登录 / 令牌失效 | 401 | `UNAUTHORIZED` |
| 无权限 | 403 | `FORBIDDEN` |
| 接口不存在 | 404 | `NOT_FOUND` |
| 请求方法不支持 | 405 | `METHOD_NOT_ALLOWED` |
| 用户名已存在、唯一键冲突 | 409 | `USERNAME_EXISTS` / `DATA_CONFLICT` |
| Content-Type 不支持 | 415 | `UNSUPPORTED_MEDIA_TYPE` |
| 其他未预期异常 | 500 | `INTERNAL_ERROR` |

约定：**未实现的接口必须返回 404**，前端据此判断"接口尚未实现"并切换到演示数据；若返回 500，前端不会降级。所有 500 会以 `traceId` 为关键字记录 ERROR 日志与完整堆栈。

`logging.charset.console/file` 已显式设为 UTF-8，避免 Windows 控制台默认 GBK 造成的日志中文乱码。

## 已提供接口

- `POST /api/v1/auth/register`：注册普通用户并返回令牌。
- `POST /api/v1/auth/login`：登录并返回令牌。
- `POST /api/v1/auth/logout`：注销（刷新令牌撤销表启用后实现具体逻辑）。
- `GET /api/v1/me`：携带 Bearer 令牌查询当前用户。
- `GET /api/v1/health`：健康检查。

医生资质、家庭授权、医嘱、提醒、特殊药品和 AI 问答将在后续业务阶段实现。在此之前，前端会对未实现的接口（404）自动降级为虚构演示数据。

## 权限边界（角色鉴权）

**后端是唯一的权限边界**，前端路由守卫只负责交互体验——否则任何人拿到一个普通用户的令牌就能直接调用管理员接口。

- `SecurityConfig` 已开启 `@EnableMethodSecurity`，并按权限矩阵在**路径级**落地：
  `/api/v1/admin/**` 要求 `hasRole('ADMIN')`；已登录但不是管理员的请求由 `accessDeniedHandler` 以 403 `FORBIDDEN` 返回。
- 角色由 `JwtAuthenticationFilter` 从数据库加载并映射为 `ROLE_<code>`；`BootstrapDataConfiguration` 初始化 `USER` / `DOCTOR` / `ADMIN` 三个代码（`DOCTOR` 为历史兼容代码，客户端不再提供医生入口，也不再把该角色作为有效身份展示）。
- 其余端点默认「登录即可访问」。当前客户端只使用普通用户与管理员两条边界；医生资质、医嘱与审核接口仅保留为后端历史兼容，不属于客户端契约。

回归测试 `AdminAuthorizationTests` 覆盖三种情况：未登录访问管理员路径返回 401、普通用户返回 403、普通用户访问自己的端点不受影响。

```powershell
mvn -s .mvn/settings.xml -B '-Dfile.encoding=UTF-8' '-Dtest=AdminAuthorizationTests' test
```

> `/admin/**` 的业务接口本身尚未实现：请求会先通过鉴权，再由 404 兜底（前端据此降级为演示数据）。实现管理员功能时，把新 Controller 放在该路径下即可自动受保护。

## 受控 AI 问答

已实现的接口：`POST /api/v1/ai/ask`、`GET /api/v1/ai/conversations`、`GET /api/v1/ai/conversations/{id}`、`POST /api/v1/ai/suggestions/{id}/apply`。

执行顺序固定为：**登录鉴权 → 安全边界拒答 → 授权数据检索 → 模型调用 → 落库与审计**。

### 三种 provider 模式

| `AI_PROVIDER` | 行为 |
|---|---|
| `none`（默认） | 不调用任何模型，直接返回"暂时无法回答"并写审计；不会用模型常识编造 |
| `ollama` | 本地模型，数据不出本机，可离线演示 |
| `external` | 外部 API（OpenAI 兼容协议），密钥只从环境变量读取 |

启用本地模型（4GB 显存建议 3B 级）：

```powershell
ollama pull qwen2.5:3b
$env:AI_PROVIDER='ollama'; $env:OLLAMA_MODEL='qwen2.5:3b'
```

启用外部 API：

```powershell
$env:AI_PROVIDER='external'
$env:AI_API_BASE_URL='https://api.deepseek.com'
$env:AI_API_PATH='/v1/chat/completions'
$env:AI_API_MODEL='deepseek-chat'
$env:AI_API_KEY='你的Key'
```

### 已实现的安全约束

- 诊断、剂量调整、停药换药、处方类问题**在调用模型之前**直接拒答，`refusalReason=OUT_OF_SCOPE`
- 只检索当前账号**被授权**的档案（本人 / 照护授权 / 有效医患关系）；管理员数据不参与问答
- 只使用**已审核来源**：已审核医嘱版本、已发布说明书、已生成提醒
- 没有任何已审核资料时**不调用模型**，返回固定说明，避免编造
- 模型只能返回文本，**不写业务数据**；建议必须由用户确认后走普通提醒表单
- 每次请求都写 `audit_logs`（动作、结果、原因、provider）

### 落库说明

- 产生模型回答时写 `ai_conversations` / `ai_messages` / `ai_sources` / `ai_citations`
- **拒答只写 `audit_logs`**：`ai_conversations.provider` 的 CHECK 只允许 `EXTERNAL_API` / `OLLAMA`，拒答时并没有真实模型参与，因此不落对话表
- 账号没有个人档案、仅依据公共说明书回答时同样不落对话表（`ai_conversations.profile_id` 非空）

### 相关环境变量

| 变量 | 默认值 |
|---|---|
| `AI_PROVIDER` | `none` |
| `AI_TIMEOUT_SECONDS` | `30` |
| `AI_MAX_CONTEXT_CHARS` | `4000`（限制进入提示词的授权资料长度） |
| `OLLAMA_BASE_URL` / `OLLAMA_MODEL` | `http://localhost:11434` / `qwen2.5:3b` |
| `AI_API_BASE_URL` / `AI_API_PATH` / `AI_API_MODEL` / `AI_API_KEY` | 空 / `/v1/chat/completions` / 空 / 空 |

> 当前业务表（药品、说明书、医嘱、提醒）为空，因此问答会如实回答"没有可依据的已审核资料"。要看到有内容的回答，需要先有业务数据（实现业务模块，或导入虚构演示数据）。

## 本地校验

```powershell
mvn -s .mvn/settings.xml -B '-Dfile.encoding=UTF-8' test
```
