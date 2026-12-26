# Spec: Phase 2 — 自研薄 Agent Runtime、确定性引用校验、考纲对齐与摄取调度

## 目标
在 Phase 1（SQLite FTS5 + 父子时间片 + 术语纠偏）底座之上，落地真正的 Agent 编排层与核心学习工作流：
1. **不引入 Spring AI / LangChain4j**，用 Java 21 标准 `HttpClient` + `Jackson` 实现约 250 行自研薄 `AgentRuntime`（默认对接 DeepSeek / OpenAI-compatible 协议）；
2. **零幻觉时间戳边界**：实现确定性 `CitationValidator`，100% 校验模型回复中的 `[E#]` 引用编号与时间戳，越界或编造自动拦截并记录 Trace；
3. **考纲/PPT 导入与考点对齐**：引入 `Apache PDFBox` 支持 PDF + Markdown/TXT 考纲导入，拆解考点并映射到多 P 视频片段（`must_watch` / `optional` / `skip` / `not_covered`）；
4. **以题定位到秒（QA 工作流）**：检索 → Small-to-Big 上下文组装与 Token 预算裁剪 → LLM 生成带 `[E#]` 引用解答 → 确定性校验 → 返回可点击 B 站跳转链接；
5. **自动术语表生成（v1 轻量版）** 与 **Python 摄取调度器（`PythonIngestWorker`）**。

---

## 模块拆解与原子提交计划

### Milestone 2.1：自研薄 `AgentRuntime` + `CitationValidator`
- `com.bilistudy.runtime.LlmClient`（接口）：`chat(LlmRequest)`，支持离线注入 `FakeLlmClient`。
- `com.bilistudy.runtime.OpenAiCompatibleLlmClient`：基于 `java.net.http.HttpClient` + `Jackson`，支持配置 `baseUrl`（默认 `https://api.deepseek.com/v1`）、`apiKey`、`model`（默认 `deepseek-chat`）、超时控制、有限重试与错误归一化（超时/限流/HTTP 非 2xx/截断检测）。
- `com.bilistudy.runtime.EvidenceBundle` & `EvidenceItem`：由 `ContextAssembler` 按固定字符/Token 预算组装，给每条证据分配唯一 `[E1]..[En]` 编号与 `[startSec, endSec]` 区间。
- `com.bilistudy.runtime.CitationValidator`：
  - 正则提取回答中的所有 `[E#]` 引用以及 `[pN MM:SS]` / `MM:SS` 时间戳；
  - 校验所有 `[E#]` 是否存在于当前 `EvidenceBundle`；
  - 校验显式时间戳是否落在对应证据（或任意已提供证据）的 `[startSec, endSec]`（允许 ±2s 取整容差）内；
  - 输出结构化 `ValidationResult(valid, validCitations, invalidCitations, sanitizedAnswer)`。
- **测试**：`AgentRuntimeAndCitationTest`（覆盖合法引用、越界编号 `[E99]`、编造时间戳拦截、无证据拒答、`OpenAiCompatibleLlmClient` 响应解析与截断信号）。

### Milestone 2.2：PDF/MD/TXT 考纲解析 + SQLite 表扩展
- 引入 `org.apache.pdfbox:pdfbox`（仅用于文本提取，零重依赖）。
- `com.bilistudy.ingest.SyllabusParser`：支持 `.pdf`（逐页提取并保留 `P{page}` 来源页码）、`.md` / `.txt`（按标题/列表项切分考点）。
- `StudyRepository` & `SqliteStudyRepository` 扩展：
  - 新增 `syllabus_items` 表（`id, course_id, source_file, page_ref, topic, detail`）；
  - 新增 `alignments` 表（`id, syllabus_item_id, chunk_id, relevance, verdict, reason`）；
  - 新增 `course_glossaries` 表（缓存按课程生成的术语别名表）；
  - `agent_traces` 补充 `tokens_in`, `tokens_out` 字段（兼容旧库自动迁移）。
- **测试**：`SyllabusParserAndStorageTest`（内存生成真实 PDF 用 PDFBox 解析、Markdown 考点切分、SQLite 持久化与查询）。

### Milestone 2.3：核心 Agent 工作流 + Web API + `PythonIngestWorker`
- `com.bilistudy.agent.ContextAssembler`：Top-K 命中去重、合并相邻时间片、Small-to-Big 父章节裁剪、按预算打包 `EvidenceBundle`。
- `com.bilistudy.agent.StudyQaService`：端到端“以题定位到秒”问答（检索 → 组装 → 调用 `LlmClient` → `CitationValidator` 校验 → 自动附带跳转卡片 → 写 `agent_traces`；检索为空或无有效证据时确定性拒答，不浪费 LLM 调用）。
- `com.bilistudy.agent.SyllabusAlignmentService`：遍历 `syllabus_items` → 检索匹配片段 → LLM 判定 `must_watch`/`optional`/`not_covered` + 确定性校验 → 计算课程总时长与压缩后必看时长。
- `com.bilistudy.agent.GlossaryGeneratorService`：从课程/分 P 标题与考纲自动抽取候选专业术语，单次调用 LLM 生成常见误识别别名并缓存到 SQLite（失败时安全回退空表/手工表）。
- `com.bilistudy.ingest.PythonIngestWorker`：通过 `ProcessBuilder` 封装调用 `scripts/verify_bili.py` 与 `scripts/transcribe_local.py`，带超时与标准输出解析，供 Web API 触发真实 B 站课程摄取。
- `StudyController` 新增端点：
  - `POST /api/qa`
  - `POST /api/syllabus/import`（支持文本与 PDF 文件上传）
  - `POST /api/syllabus/align`
  - `POST /api/ingest/bili`
- **测试**：`Phase2WorkflowTest`（使用 `FakeLlmClient` 完整验证 QA 合法引用、编造引用拦截、无证据拒答、考纲对齐砍时长统计、自动术语表生成与 Web 端点）。

---

## 验收标准
- 全套 `mvn test` 100% 通过（无需真实 API Key 即可离线运行全部单元测试与集成测试）；
- `CitationValidator` 对越界引用和编造时间戳拦截率 100%；
- 每个 Milestone 独立测试通过后按 Conventional Commits 原子提交。
