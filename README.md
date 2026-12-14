# AI Interviewer（AI 多 Agent 模拟面试官）

基于 **Spring AI Alibaba 1.1** 从 0 到 1 构建的多 Agent 模拟面试系统：输入 JD / 简历 / 代码，多 Agent 并行画像，按《面试计划》实时自适应考核，或用题库组卷背题自检，输出**带证据链的《面试评估报告》**。

## 核心功能

- **双模式面试**：
  - **资料面试**：ReactAgent 面试官按《面试计划》逐轮出题、追问、点评（自适应），SSE 流式输出
  - **知识库面试**：从题库随机抽卷、按卷逐题作答（不追问），入场一次组卷、卷子快照定稿
- **点击即开始**：`POST /assistant/begin` 一次完成「绑定 + 画像投影 + 计划 + 首题」，无欢迎页空窗
- **上传即分析**：简历/JD 上传即异步跑分析官，结构化画像按资料 id 归属、跨会话复用；入场投影到当前会话，下游零改动
- **简历库**：独立页面管理简历（列表/上传/删除带引用检查），可带入入场表单
- **知识库双类型**：
  - **题目清单（PARSED）**：「【考点】+【参考答案】」文档解析成题，直接参与组卷
  - **知识文档（VECTOR）**：分块向量化入库，面试入场时按文档现场生成题（不落库、每次随机），或用于独立「知识问答」
- **智能意图路由**：三道关口——复用快路径 → 资料规则路径 → 语义路由（LLM 二分类），省 token 且不误路由
- **会话内评估闭环**：答案评估器（考官/评分分离）对每轮回答结构化评分、落库留痕，评分异步化不阻塞出题
- **跨会话薄弱点回顾**：候选人维度 SQL 聚合历史评分（零幻觉），开场注入或工具主动获取
- **MCP 工具生态**：MCP Client 接入官方 Filesystem Server（只读），支持"代码评审式面试"
- **会话与报告**：按候选人分组管理、历史回看/继续面试；带证据链的评估报告，支持重新生成与 Markdown 导出

## 系统架构

![AI Interviewer 系统架构图](docs/images/architecture-new.png)

> 前端 6 个页面 → WebFlux 后端（入场 / 路由 / 画像 / 面试官 / 评估闭环 / 核心能力层）→ OpenAI 兼容的对话模型 + Embedding 服务，数据落 PostgreSQL 与 Redis Stack

## 核心流程（一次资料面试会话）

![AI Interviewer 核心流程时序图](docs/images/interview-flow.png)

> 上传即分析（画像按资料落库）→ 点开始：入场绑定 + 画像投影 + 生成《面试计划》+ 首题流式输出 → 每轮「评估上一答 → 调整难度 → 流式出题」闭环 → 结束后输出《面试评估报告》

## 技术栈

### 后端

| 层           | 选型                                                                 |
| ----------- | ------------------------------------------------------------------ |
| 框架          | Spring Boot 3.5.7（WebFlux / Netty，SSE 流式）                          |
| AI 框架       | Spring AI 1.1.2 + Spring AI Alibaba 1.1.2.0                        |
| 模型接入        | 对话：OpenAI 兼容协议（端点在配置中固定）；Embedding：独立服务的向量模型（详见下方密钥配置） |
| 短期记忆 / 向量检索 | Redis Stack（滑动窗口记忆 + 向量库）                                          |
| 业务持久化       | PostgreSQL 16 + Spring Data JPA                                    |
| MCP         | MCP Client 接入官方 Filesystem Server（ReadOnlyMcpToolFilter 只读）        |
| Agent 模式    | ReactAgent（面试官 + 分析官×3）、ParallelAgent 并行画像、LlmRoutingAgent 意图路由    |

### 前端

| 维度   | 选型                                 | 说明                                |
| ---- | ---------------------------------- | --------------------------------- |
| 框架   | Vue 3（`<script setup>`）            | 响应式天然契合 SSE 流式聊天                  |
| 构建   | Vite                               | 开发态 proxy `/api` → 8080，免 CORS    |
| 语言   | TypeScript                         | 接口契约与后端一一对应                       |
| 状态管理 | Pinia                              | 按域拆分（chat / sessions / knowledge） |
| 路由   | Vue Router（hash 模式）                | 模拟面试 / 会话 / 简历库 / 知识库 / 知识问答 / 报告 六页面 |
| 流式解析 | 自写 SSE 解析器（fetch + ReadableStream） | POST 流式，支持打字机效果                   |
| 样式   | 自写轻量 CSS（CSS 变量）                   | 不引重型 UI 库，可控干净                    |

## 项目结构

```
├── src/main/java/com/xiao/aiagent/
│   ├── controller/        # Begin（入场）/ Assistant（SSE 对话）/ Assessment（报告）/ Material / KnowledgeBase / Rag
│   ├── agent/             # AgentRouter 路由、面试官、3 个分析官、流式流水线
│   ├── service/           # 上传即分析 / 画像投影 / 面试计划 / 答案评估 / 报告 / 组卷 / 题目生成 / 薄弱点聚合
│   ├── tools/ common/ dto/ config/ entity/ repository/
│   └── resources/db/migration/  # Flyway 版本化迁移（当前 V1~V7，ddl-auto=validate）
├── frontend/              # Vue 3 独立工程（Vite + TS + Pinia）
│   └── src/{api,stores,views,components,utils}
├── docs/                  # 活文档（架构速览 / 功能规格 / 前端速览 / 开发环境等）
├── AGENTS.md              # 项目宪法：工程红线与开发流程
└── docker-compose.yml     # PostgreSQL / Redis Stack 本地依赖
```

## 快速开始

### 1. 启动依赖（PostgreSQL + Redis Stack）

```bash
docker compose up -d
```

### 2. 配置密钥

Key 的**唯一来源**是环境变量 `DASHSCOPE_API_KEY`，项目内不存在任何含密钥的配置文件。三种方式任选，**推荐方式一**（一次配好，终端和 IDEA 都生效）。

#### 方式一：Windows 用户环境变量（推荐）

```powershell
setx DASHSCOPE_API_KEY "sk-xxx"
```

- **生效范围**：之后新开的终端、`mvn spring-boot:run`、IDEA 里点启动，全都能读到
- **注意**：`setx` 写的是注册表，**不会灌进当前已经打开的窗口**。执行后必须**关掉终端/IDE 重开**，新进程才拿得到

#### 方式二：IDEA 启动配置（只对 IDEA 生效）

`Run/Debug Configurations` → 选中你的 Spring Boot 配置 → `Environment variables` 栏填一行：

```
DASHSCOPE_API_KEY=sk-xxx
```

- **好处**：立刻生效，不用重启 IDE，也不用改系统设置
- **代价**：只对 IDEA 生效——在终端敲 `mvn spring-boot:run` 时仍然是空值
- **安全性**：值存在 `.idea/workspace.xml`，已被 `.gitignore` 忽略，不会进 git

> API Key 从你所用服务商的控制台获取。项目走 OpenAI 兼容端点（`compatible-mode`），配置中已固定；任何兼容该协议的服务都能接。
>
> **环境变量没设会怎样**：应用能正常启动（占位符取空串不会报错），但第一次调用 LLM 时会返回 `401 InvalidApiKey`。遇到这个错先确认变量是否真的生效：
>
> ```bash
> echo $env:DASHSCOPE_API_KEY    # PowerShell；IDEA 方式要在 IDEA 的终端里查
> ```
>
> 输出为空说明当前进程没拿到——回到上面检查一下是不是漏了"重开窗口"这一步。

#### RAG 知识库问答：第二个 key（Embedding 服务）`SILICONFLOW_API_KEY`

> 变量名沿用历史配置名 `SILICONFLOW_API_KEY`（代码占位符即此名，不可改），实际可填任意 OpenAI 兼容 Embedding 服务的 key。

向量化（embedding）走独立服务，**和上面的对话 key 是两条独立的线**，需要单独配一把：

```powershell
setx SILICONFLOW_API_KEY "sk-xxx"
```

- 获取：从你所用 Embedding 服务商的控制台申请 API 密钥（不少服务商提供免费额度）
- 同样要**重开终端/IDE**才生效；IDEA 启动配置也可以在 Environment variables 里加一行 `SILICONFLOW_API_KEY=sk-xxx`
- **没设的后果**：应用能启动，但第一次上传「知识文档」或提问时向量化会报 401。只做资料面试 / 题目清单模式不受影响（那些不碰 embedding）

### 3. 启动后端

```bash
mvn spring-boot:run           # 默认端口 8080（需本机已装 Maven）
```

### 4. 启动前端

```bash
cd frontend
npm install
npm run dev                   # http://localhost:5173，/api 已代理到 8080
```

### 5. 生产态部署（可选）

```bash
cd frontend && npm run build
# 构建脚本直出到 src/main/resources/static/（无需手工拷贝 dist/*）
# 访问 http://localhost:8080/ 即前端，/api/* 同源无跨域
```

## 安全说明

- 仓库内不含任何真实密钥：`application.properties` 只留 `${DASHSCOPE_API_KEY:}` 占位符，Key 由环境变量注入；项目内没有任何存放密钥的文件（`.gitignore` 通配兜底 `application-*local*.properties`）
- MCP Filesystem 根目录收窄到 `${user.dir}/data`，LLM 读不到 `src/` 源码和任何配置文件（曾经的隐性泄露通道）
- Agent 输出三层防线：`MaterialSanitizer`（注入剥离）→ `InterviewerStreamFilter`（身份白名单）→ `OutputGuard`（出口守卫，默认 log 模式）
- `data/`（上传资料）、`test-http/`、`.verify-payloads/` 等本地调试产物均不入库；`.workbuddy/` 与 `docs/*.md` 为项目元数据，不进版本库

## 效果演示

<p align="center">
  <img src="docs/images/interface-home.png" width="720" alt="模拟面试入口">
  <br/>
  <sub><b>模拟面试入口</b>：选择资料 / 知识库模式，点击即开始（历史截图）</sub>
</p>

<p align="center">
  <img src="docs/images/upload-materials.png" width="720" alt="上传简历与JD">
  <br/>
  <sub><b>面试入场</b>：候选人姓名 + 简历（可本地上传或从简历库选）+ JD 可选，点开始即出首题</sub>
</p>

<p align="center">
  <img src="docs/images/interview-review.png" width="720" alt="面试点评">
  <br/>
  <sub><b>面试对话与点评</b>：流式追问、单题评估、答后点评</sub>
</p>

<p align="center">
  <img src="docs/images/session-cross-memory.png" width="720" alt="会话管理">
  <br/>
  <sub><b>会话管理</b>：按候选人分组，薄弱点跨会话累积</sub>
</p>

<p align="center">
  <img src="docs/images/knowledge-base.png" width="720" alt="知识库管理">
  <br/>
  <sub><b>知识库管理</b>：题目清单（解析成题）与知识文档（向量化、入场现场生成题）两类，分别用于组卷与知识问答</sub>
</p>
