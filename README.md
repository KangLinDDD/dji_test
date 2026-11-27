# 星巡 StarPatrol 无人机管理平台

无人机管理平台（前后端分离）。已接入本机部署的 DJI FlightHub Cloud API 2 底座，八个模块均使用真实 SDK 数据：数据看板、设备管理、驾驶舱、航线管理、任务管理、SEI 与 OSD、AI Agent、媒体库。

- 平台名称由后端启动时随机生成（示例：`星巡 StarPatrol 无人机管理平台`）。
- 前端：Vue 3 + Vite + Vue Router，开发服务端口 **9090**。
- 后端：Spring Boot 3.2（Java 17），端口 **9080**。
- 前端通过 Vite 代理 `/api` 到后端，浏览器只访问 9090。

## 目录结构

```
.
├── backend/                    # Spring Boot 后端
│   ├── pom.xml
│   └── src/main/java/com/skyfalcon/platform/
│       ├── SkyFalconApplication.java
│       ├── agent/                         # AI Agent：MCP 客户端、规划、校验、执行
│       ├── config/                        # CORS、WebSocket、SDK/Agent 配置
│       ├── controller/                    # dashboard/devices/waylines/tasks/sei/agent/media
│       ├── model/                         # 各模块 DTO
│       └── service/                       # SDK 设备/媒体、OSD、任务、Agent 执行等
├── frontend/                   # Vue 前端
│   ├── vite.config.js          # 端口 9090 + /api 代理
│   └── src/
│       ├── layouts/MainLayout.vue         # 顶栏、导航、右上角账号
│       ├── components/ModulePlaceholder.vue
│       ├── components/AiCopilot.vue       # 悬浮 AI Copilot
│       ├── router/index.js
│       └── views/                         # 七个模块页面
├── .claude/skills/ui-ux-pro-max/          # UI/UX 设计智能技能
└── design-system/starpatrol/              # 设计系统（MASTER.md + tokens + pages/dashboard.md）
```

## 页面与路由

| 导航 | 路由 | 视图文件 |
| --- | --- | --- |
| 数据看板 | `/dashboard` | `views/DashboardView.vue` |
| 设备管理 | `/devices` | `views/DevicesView.vue` |
| 驾驶舱 | `/cockpit` | `views/CockpitView.vue` |
| 航线编辑器 | `/routes` | `views/RouteEditorView.vue` |
| 任务管理 | `/tasks` | `views/TasksView.vue` |
| SEI 与 OSD | `/sei-osd` | `views/SeiOsdView.vue` |
| 媒体管理 | `/media` | `views/MediaView.vue` |

各页面均已接入后端真实数据与 SDK 能力，不再使用 `ModulePlaceholder` 占位。

## 数据看板（真实数据）

- 数据源：DJI FlightHub Cloud API 2 SDK `3.3.5`，连接本机已部署的底座 `39.97.68.141:30812`。
- 后端启动后异步初始化 SDK；每 10 秒拉取一次设备列表，并为每个机场/飞机注册在线状态与位置监听（`listenDockOnlineStatus`、`listenDockLocation`、`listenDroneOnlineStatus`、`listenAircraftLocation`）。
- 统计口径：机场 = `deviceClass` 为 `airport` / `dock`；飞机 = `drone`；`base_station` 不计入。数量与位置全部来自 SDK，不使用任何演示数据。
- 地图标注：仅标注 SDK 已上报实时位置的设备。离线且从未上报过位置的设备会在设备列表显示“位置未知”，不会伪造坐标；设备离线后保留其最后一次真实位置并置灰。
- 前端每 10 秒自动刷新（间隔由接口返回），同时展示 SDK 状态、数据同步时间与错误提示。
- SDK 原生日志写入 `logs/flighthub-sdk*.log`（5 MB × 3 轮转），默认不输出到控制台，可通过配置打开。
- 说明：SDK 原生库在网络线程仍活跃时执行 `shutdown` 可能触发 JNI 崩溃，因此服务停止时只取消监听并释放调度线程，原生资源随进程退出回收。

可配置项（`backend/src/main/resources/application.yml`，也可用环境变量覆盖）：

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `skyfalcon.sdk.enabled` | `true` | 是否启用 SDK 接入 |
| `skyfalcon.sdk.address` / `port` | `39.97.68.141` / `30812` | FlightHub 底座地址 |
| `skyfalcon.sdk.user-id` | `paas_test` | 底座账号（`user_id` 头） |
| `skyfalcon.sdk.refresh-interval-ms` | `10000` | 设备列表轮询间隔 |
| `skyfalcon.sdk.log-to-console` | `false` | SDK 原生日志是否输出控制台 |
| `skyfalcon.sdk.log-file-path` | `logs/flighthub-sdk.log` | SDK 原生日志路径 |

## 各模块能力

- **设备管理**：设备拓扑树、设备详情、机场/无人机状态快照；`/api/devices/stream`（SSE）推送设备与拓扑变更；页面右侧展示 OSD 遥测字段与变更记录。
- **驾驶舱**：集成 cloudapi2 前端组件，展示实时画面与飞行状态；TopBar 与主画面 leftToolbar 各有一个自定义按钮，点击展示自定义内容。
- **航线管理**：航线库列表、创建、重命名/修改、删除，以及航线详情查看。
- **任务管理**：任务列表、创建、详情、暂停/恢复；集成前端飞行记录组件回放。
- **SEI 与 OSD**：订阅 ArSeiInfo / FovSeiInfo 并经 WebSocket 推送，Cesium 绘制飞机模型、相机三轴、视锥与贴地四边形，同时展示 OSD 字段作为频率对照。当前底座为 SRS/WHEP 直播（`provider_type=0`），SEI 通道不可用，页面会明确提示并降级为 OSD 频率对照，不伪造 SEI 数据。
- **AI Agent**：自然语言 → 结构化执行计划（工具名、参数、风险等级、依赖关系）→ Schema 与工具白名单校验 → 人工确认（高风险步骤逐个确认）→ 按依赖顺序调用 MCP 工具并逐步回传进度，失败即停，最终返回执行结果。计划 10 分钟内有效，只读步骤与写操作均需显式确认后才会执行；未确认时后端拒绝执行。
- **媒体库**：通过 SDK `MediaServiceModule` 展示媒体列表，按设备与类型（图片/视频）筛选、`startIndex/nextIndex` 游标翻页、图片/视频预览、单文件下载与批量删除。删除需二次确认；当前工作空间媒体为空时展示空状态。

AI Agent 配置（`backend/src/main/resources/application.yml` 的 `skyfalcon.agent.*`，均可用环境变量覆盖）：

| 环境变量 | 说明 |
| --- | --- |
| `SKYFALCON_MCP_BASE_URL` / `SKYFALCON_MCP_PATH` / `SKYFALCON_MCP_TOKEN` | FlightHub MCP 服务地址、SSE 路径与 Bearer Token |
| `ANTHROPIC_BASE_URL` | 规划模型网关（默认 `https://api.deepseek.com/anthropic`） |
| `ANTHROPIC_API_KEY` / `ANTHROPIC_AUTH_TOKEN` | 模型鉴权（二选一，API Key 优先） |
| `ANTHROPIC_MODEL` | 规划模型（默认 `deepseek-flash`） |

> `SKYFALCON_MCP_BASE_URL` 与 `SKYFALCON_MCP_TOKEN` 不含默认值，必须通过环境变量注入，仓库中不保存 MCP 地址与 Token。
> 可以把上述变量写入项目根目录的 `.env.local`（已在 `.gitignore` 中忽略），`scripts/start-backend.sh` 启动时会自动加载。

生成计划阶段只读取平台自己的设备注册表并调用 MCP `tools/list` 做工具发现，不会发起任何 `tools/call`；
所有工具调用都发生在用户在对话框中确认计划之后，高风险步骤还必须逐项勾选确认。

## 内置大疆 Skills

DJI Cloud API 2 开发知识包已复制到项目内 `.claude/skills/`，Claude Code 打开本项目即可按需加载：

| 类别 | Skill |
| --- | --- |
| 基础层 | `cloudapi2-sdk-core`、`cloudapi2-frontend-component`、`cloudapi2-mcp-guide` |
| 垂直场景 | `cloudapi2-device-management`、`cloudapi2-sei-osd`、`cloudapi2-map`、`cloudapi2-payload`、`cloudapi2-ai`、`cloudapi2-skeleton-deploy`、`cloudapi2-mcp-deploy` |
| 横切层 | `cloudapi2-troubleshooting`、`cloudapi2-feedback`、`cloudapi2-knowledge-ingest` |

跨 Skill 的 SOP 模板与路由规则位于 `.claude/skills/_shared/`。

## 设计系统（ui-ux-pro-max）

- 技能安装位置：`.claude/skills/ui-ux-pro-max/`（含 `SKILL.md`、`data/`、`scripts/`、`references/`）。
- 按技能 Step 1→4 生成并持久化：
  - `design-system/starpatrol/MASTER.md`：全局设计规范（HUD / Sci-Fi FUI、配色、字体、动效、反模式）。
  - `design-system/starpatrol/pages/dashboard.md`：数据看板页面级覆盖（指挥中心布局、组件规则、响应式与无障碍要求）。
  - `design-system/starpatrol/tokens.css` / `tokens.json`：机器可读令牌。
  - 设计系统预览：`http://39.97.68.141:9090/design-system-preview.html`（源文件 `frontend/public/design-system-preview.html`）。
- 实际落地（`frontend/src/styles/main.css`）：
  - 背景 `#060B16`、卡片 `#0D1728`、边框 `#1E2C46`、主信号色信号蓝 `#4AA8FF`、辅助青色 `#2EE6D6`、错误色 `#FF3333`。
  - 字体：Fira Sans（正文）+ Fira Code（数字/SN/坐标/遥测标签），通过 `@fontsource` 本地自托管，不依赖 Google Fonts。
  - 视觉细节：蓝/青色氛围光背景、面板四角刻度、地图暗化与网格叠加、脉冲标记；动效尊重 `prefers-reduced-motion`。
  - 适配说明：离线状态使用琥珀色而非红色，红色仅用于错误/阻塞状态，避免将普通离线误读为故障；中文标题保留中文无衬线字体以保证可读性。
- 看板布局（指挥中心）：
  - 三栏指挥网格：左栏综合在线率环 + 机场/飞机生命体征 + 链路信息；中栏战术地图（四角 HUD、准星、雷达扫描、实时 LAT/LON/ZOOM 读数、TRACKS 计数）；右栏目标列表；底部实时状态带。
  - 地图缩放控件移至右下角，避免与 HUD 角标冲突；地图瓦片降饱和、叠加网格，突出设备标记。
  - 响应式：≤1120px 折叠为单列，≤780px 头部纵向堆叠并关闭雷达扫描，≤560px 状态带换行。
  - 未同步/延迟时 `LIVE FEED` 会切换为 `LINKING` / `STALE FEED`，装饰波形同步停用或转为琥珀色，不伪装实时数据。
- 看板交互增强：
  - 自动刷新开关（可暂停/恢复），标签页隐藏时暂停轮询，回到前台立即同步。
  - 数据新鲜度提示（超过 3 个刷新周期或 30 秒标记“数据延迟”）。
  - `role="status"` 实时播报统计变化、KPI/设备行完整 `aria-label`、跳转到主要内容链接、可见键盘焦点态。

## 后端接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/health` | 健康检查 |
| GET | `/api/platform/info` | 随机平台名称、英文名、标语 |
| GET | `/api/auth/me` | 当前登录账号（骨架阶段返回演示账号） |
| GET | `/api/dashboard/overview` | 机场/飞机在线离线统计 + 设备实时位置（SDK 真实数据） |
| GET | `/api/devices/tree`、`/api/devices` | 设备拓扑树、扁平设备列表 |
| GET | `/api/devices/{sn}` | 设备详情 |
| GET | `/api/devices/{sn}/osd`、`/api/devices/{sn}/osd/changes` | OSD 快照与变更记录 |
| GET | `/api/devices/snapshots/docks`、`/drones` | 机场/无人机状态快照 |
| GET (SSE) | `/api/devices/stream` | 设备与拓扑变更事件 |
| GET/POST/PUT/DELETE | `/api/waylines`、`/api/waylines/{uuid}` | 航线列表、创建、修改、删除 |
| GET/POST/DELETE | `/api/tasks`、`/api/tasks/{uuid}` | 任务列表、创建、详情、删除 |
| POST | `/api/tasks/{uuid}/pause`、`/resume` | 任务暂停与恢复 |
| GET/POST | `/api/sei/status`、`/start`、`/stop`、`/osd` | SEI 状态、启停与 OSD 频率对照 |
| POST | `/api/agent/plan`、`/execute`、`/cancel` | AI Agent 规划、确认执行、放弃 |
| GET | `/api/agent/plan/{planId}` | 计划与执行结果 |
| GET | `/api/media` | 媒体列表（按设备/类型筛选，游标翻页） |
| GET/POST | `/api/media/{fileId}/download-url`、`/api/media/download-urls` | 单个/批量下载地址 |
| DELETE | `/api/media` | 批量删除（需 `confirm=true`） |
| WS | `/ws/telemetry` | 遥测、SEI/OSD 与 Agent 执行进度推送 |

## 与根目录示例工程的关系

仓库根目录的 `pom.xml`、`src/main/java/com/example/drone/` 和 `libs/m2` 是 DJI FlightHub SDK 的示例工程（JDK 自带 HttpServer，默认监听 9090）。本次平台骨架未改动它，两者相互独立；后续接入 DJI SDK 时可将 `backend` 与该示例整合。

## 本地启动

```bash
# 后端（9080）
# 必须用平铺 classpath 启动；java -jar 可执行 jar 会让 FlightHub SDK 的 SWIG director
# 在 native 线程里找不到 com/dji/flighthubsdk/generated/* 类，直接导致 JVM 崩溃。
bash scripts/start-backend.sh
# 等价命令：
#   cd backend && mvn -DskipTests package
#   java -cp "target/classes:target/lib/*" com.skyfalcon.platform.SkyFalconApplication

# 前端（9090）
cd frontend
npm install
npm run dev
```

访问：`http://<ECS公网IP>:9090/`

当前部署实例：`http://39.97.68.141:9090/`

日志：`logs/backend.log`、`logs/frontend.log`。
