# DeepSeekChat

基于 Jetpack Compose 打造的 Android DeepSeek API 客户端，支持对话树管理、流式响应、推理过程展示和上下文自动压缩。

> **当前版本**: 2.0.1 | **API 模型**: deepseek-flash (V4.1 Flash) / deepseek-v4-pro (V4 Pro)

## 功能特性

- **流式对话** — 实时 SSE 流式响应，逐字展示 AI 回复
- **思考过程** — 推理模式（thinking）下完整展示模型思考链
- **对话树** — 支持用户消息二次编辑分叉（在聊天页或分支图谱内修改提问内容并创建新分支重新回复）、版本切换、可视化分支图谱、双分支 A/B 对比（支持并排查看不同提问及其对应 AI 回复）与分支修剪
- **可回溯多步工作流（对话树 × Agent 检查点）** — 输入框上方「⚡ 多步」开关触发动态 `1..N` 步执行（默认上限 6 步，设置页可调 `2/4/6/8/10`），内置 6 个可插拔只读端侧工具（联网搜索、网页正文抓取、个人知识库检索、长期记忆查询、精确计算与日期、附件分段精读）与重复调用防死循环拦截；支持在聊天页及对话树节点内展开执行轨迹、**勾选/剔除单条 RAG/记忆/搜索片段**、**编辑中间产物续跑**、**从已接入模型列表切换模型重跑指定步骤**，以及步骤级 A/B 对比
- **个人知识库（内置 RAG）** — 支持按专题新建多个永久知识库，自动清洗页眉页脚与句/段语义切块；默认内置离线 SQLite FTS4 中文停用词分词 + BM25 校准排序与门控，可选配硅基流动 `BAAI/bge-m3` 语义向量混合精排；支持闲聊跳过、Query 改写、未命中同义词扩展补搜、邻近块上下文拼接、严格模式拒答、`[#序号]` 引用溯源与 ZIP 备份迁移
- **跨会话长期记忆** — 支持自动总结提炼与手动管理记忆卡片，普通会话自动注入，角色扮演模式默认隔离并支持单独开关
- **自定义接口与参数** — 升级为**多 API 服务商 / 中转站档案管理**（默认 DeepSeek 官方，支持同时添加保存多套硅基流动及任意 OpenAI 兼容中转站，独立 `AES-256-GCM` 加密存储互不覆盖）；兼容多种 `/models` 返回格式与分页游标拉取（支持大列表实时搜索选择器 `ModelPickerDialog`）、手动输入模型 ID，调节 `temperature` / `top_p` / 最大输出 Token，并支持在多步工作流「换模型重跑」时跨服务商选模型
- **API Key 安全存储** — 使用 Android Keystore（AES-256-GCM）硬件级加密本地密钥，并自动无损迁移老版本明文配置
- **上下文压缩** — 接近模型上下文上限（默认 90% `maxTokens`）时自动调用模型生成摘要压缩历史对话，压缩失败保留原消息
- **联网搜索** — 双层检索方案：支持可选配 **Tavily / 博查 Bocha / Serper** 官方 JSON 搜索 API（设置页一键连通性测试），免配置默认走修复后的必应移动端 HTML / RSS + 相关性过滤与 DuckDuckGo 快速超时兜底；同时兼容导入的 DeepSeek 联网搜索结果展示
- **导入导出** — 支持 DeepSeek 官方 JSON/ZIP 格式和本机备份 ZIP 格式
- **文件解析** — 支持上传 PDF / DOCX / MD / TXT / XLSX 作为对话上下文或存入知识库
- **角色扮演** — 自定义系统提示词和角色配置（Kotlinx Serialization）
- **全文搜索** — 基于 Room FTS4 的跨会话全文检索（覆盖超长正文与落盘文件）
- **流畅渲染** — 流式 Markdown 分块增量缓存、多语言代码语法高亮与块级 LaTeX 公式美化
- **暗色主题** — Material 3 dark theme

## 截图

| 聊天主界面（分支胶囊 & 多步入口） | 多步执行轨迹与版本直切 |
|:---:|:---:|
| ![聊天主界面](screenshots/01_chat_main.png) | ![多步执行轨迹](screenshots/02_agent_steps.png) |

| 多版本 A/B 并排对比 | 对话树可视化图谱（多分支） |
|:---:|:---:|
| ![多版本对比](screenshots/03_branch_compare.png) | ![对话树图谱](screenshots/04_conversation_tree.png) |

| 多中转站可搜索模型选择器 | 多服务商档案与联网搜索增强 |
|:---:|:---:|
| ![模型选择器](screenshots/05_settings_models.png) | ![联网搜索增强](screenshots/06_settings_websearch.png) |

## 技术栈

| 组件 | 技术 |
|------|------|
| UI | Jetpack Compose + Material 3 |
| 数据库 | Room (SQLite) + 双层存储 (inline ≤16KB / file) |
| 网络 | OkHttp 4.12（已移除未使用的 Ktor 依赖） |
| DI | Hilt 2.51 |
| 序列化 | kotlinx-serialization 1.6 |
| PDF | PDFBox Android 2.0.27 |

## 架构

```
┌─────────────────────────────────────┐
│  UI Layer (Compose Screens)         │
│  ChatScreen · Sidebar · Settings    │
├─────────────────────────────────────┤
│  ViewModels                         │
│  ChatViewModel · SidebarViewModel   │
├─────────────────────────────────────┤
│  Repository Layer                   │
│  Chat · Session · Knowledge · Memory│
├─────────────────────────────────────┤
│  Data Layer                         │
│  Room DAO (FTS4) · ContentStore · API│
└─────────────────────────────────────┘
```

### 数据存储设计

- **message_contents** — 消息正文，≤16KB 入库内联，超限落文件系统
- **message_nodes** — 对话树节点，CTE 递归查询 active path
- **agent_steps** — 可回溯多步工作流步骤树（外键级联绑定 `message_nodes`，支持动态检查点与步骤级分支对比）
- **knowledge_bases / kb_documents / kb_chunks(_fts)** — 多专题知识库、分块原文、FTS4 全文索引与可选语义向量
- **memory_cards** — 跨会话长期记忆卡片（支持分类、启停与角色隔离）
- **reasoning** — 思考过程 JSON 持久化，按会话分文件
- **conversations** — 会话元数据，含摘要引用和角色配置

### 自动压缩流程

1. 发送消息前估算当前上下文 token 数
2. 超过阈值（默认 90% maxTokens）触发压缩
3. 将早期消息发送给模型生成结构性摘要
4. 被压缩消息从 active path 中移除，摘要节点插入树中
5. 原有分支子节点保留，不可达节点定期 GC

## 构建

### 环境要求

- Android Studio Hedgehog+
- JDK 17
- Gradle 8.x（wrapper 已包含）

### 编译

```bash
./gradlew assembleDebug        # Debug APK
./gradlew assembleRelease      # Release APK（已启用混淆）
```

### 运行测试

```bash
./gradlew test
./gradlew connectedAndroidTest
```

## 配置

所有设置存储在 `SharedPreferences (deepseek_prefs)`：

| 键 | 默认值 | 说明 |
|----|--------|------|
| `api_key` | — | API 密钥（Android Keystore AES-256-GCM 加密存储） |
| `api_provider_profiles` | `[DeepSeek 官方]` | 多服务商 / 中转站档案列表（独立密钥加密存储） |
| `api_base_url` | `https://api.deepseek.com/v1` | 当前激活档案的接口地址（支持 OpenAI 兼容中转站） |
| `model` | `deepseek-flash` | 当前模型（支持拉取 `/v1/models` 或手动填写） |
| `model_temperature` / `model_top_p` / `model_max_output_tokens` | 默认 | 高级采样参数 |
| `siliconflow_api_key` | — | 硅基流动 Key（可选，加密存储，用于 `BAAI/bge-m3` 语义向量增强） |
| `auto_memory_extract` | `true` | 跨会话长期记忆自动提炼开关 |
| `rag_strict_mode` | `false` | 知识库严格模式（未命中高相关片段时拒答防编造） |
| `reasoning_effort` | `off` | 推理模式 (off/high/max) |
| `theme_mode` | `system` | 主题 (system/dark/light) |
| `auto_compress` | `true` | 自动压缩开关（超过 90% 模型上下文上限触发） |
| `agent_mode_enabled` | `false` | 聊天页「⚡ 多步」工作流开关 |
| `agent_max_steps` | `6` | 多步工作流动态执行最大步数（2/4/6/8/10） |
| `web_search_provider` | `auto` | 联网搜索源（`auto` / `tavily` / `bocha` / `serper`） |
| `web_search_api_key` | — | 联网搜索 API 密钥（可选，Keystore AES-256-GCM 加密存储） |

## 项目结构

```
app/src/main/java/com/deepseekchat/
├── data/
│   ├── local/
│   │   ├── entity/       # Room 实体
│   │   ├── dao/          # Room DAO（含 CTE 递归查询）
│   │   └── AppDatabase.kt
│   ├── remote/           # DeepSeek API · 流式解析 · DTO
│   └── repository/       # Chat · Session · Knowledge · Memory Repository
├── di/                   # Hilt DI Module
├── ui/
│   ├── chat/             # 聊天主界面 · ViewModel · 压缩浮层
│   ├── tree/             # 对话树可视化图谱 · 双分支 A/B 对比 · 分支修剪
│   ├── knowledge/        # 多专题个人知识库管理 · 导入导出
│   ├── memory/           # 跨会话长期记忆卡片管理
│   ├── components/       # 消息气泡 · Markdown · 推理区 · RAG 引用 · 输入栏
│   ├── sidebar/          # 侧边栏 · 角色创建
│   ├── settings/         # 设置页
│   ├── search/           # 全文搜索
│   ├── compress/         # 手动压缩对话框
│   ├── navigation/       # 导航控制
│   └── theme/            # Material 3 主题
└── util/                 # ContentStore · ContextCompressor · TokenCounter
                          # ExportImportManager · DocumentParser · ReasoningStorage
                          # rag/ (TextCleaner · TextSplitter · ChineseTokenizer · EmbeddingClient · KnowledgeBackupManager)
                          # agent/ (AgentModels · MathAndTimeEvaluator · WebTools · AgentToolRegistry)
```

## License

MIT
