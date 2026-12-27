# Spec: Phase 4.5 — 多协议 LLM 适配器、上下文工程升级、多课程期末总控与回归对比

## 目标
补齐与 ElsePage 对标的核心架构深度，同时将产品定位从“单门课程”升级为**涵盖多门期末课程的统一备考总控台**：
1. **多协议 LLM 适配器（Adapter + Factory 模式）**：在统一 `LlmClient` 端口下原生适配 OpenAI-compatible（DeepSeek/Qwen/OpenAI）、Anthropic Claude（`/v1/messages`）与 Google Gemini（`:generateContent`）三套协议；
2. **上下文工程升级**：引入 `ContextPlanner` 语义意图路由 + `PlanValidator` 确定性校验兜底 + 围绕命中 Child 的对称窗口扩展 + 多源上下文编排（视频证据 `[E#]`、考纲重点、历史错题分区注入且严禁混淆引用编号）+ `ContextPipelineMetrics` 全链路指标；
3. **多课程数据治理与期末总控台**：
   - `courses` 增 `exam_date` 考试日期；新增持久化 `ingest_jobs` 与 `qa_messages` 表；
   - 实现事务级**安全级联删除课程**（显式清理 FTS5 虚拟表 + 外键级联删除所有关联分 P/分片/向量/考纲/错题）；
   - `scripts/verify_bili.py` 支持 `--max-parts N` 多 P 批量增量拉取（已下载字幕自动跳过实现断点续传）；
   - 前端新增 **「期末总览」** 视图（多科倒计时、压缩时长汇总、跨科薄弱点、删除课程）与问答页 **「当前课程 / 全部课程」** 跨科检索开关；
4. **评测回归对比（`BenchCompare`）**：对比任意两次消融跑分 CSV，输出指标 Δ 变化与退步告警。

---

## 原子里程碑拆解

### Milestone 4.5.1：多协议 LLM 适配器与 `RoutingLlmClient`
- `LlmProperties` 新增 `provider`（`deepseek` | `openai` | `anthropic` | `gemini`，默认 `deepseek`）。
- 新增 `AnthropicMessagesLlmClient`：适配 `x-api-key`、`anthropic-version: 2023-06-01`、顶层 `system` 字段、`content[0].text`、`stop_reason == "max_tokens"` 截断映射与 `usage.input_tokens/output_tokens`。
- 新增 `GeminiGenerateContentLlmClient`：适配 `:generateContent`、`systemInstruction`、`contents[].parts[].text`、`candidates[0].finishReason == "MAX_TOKENS"` 截断映射与 `usageMetadata`。
- 新增 `@Primary RoutingLlmClient` 按配置路由至具体适配器。
- **单测**：`MultiProviderAdapterTest` 离线验证 3 套协议请求体构造、响应解析、截断归一化与路由分发。

### Milestone 4.5.2：`ContextPlanner` + `PlanValidator` + 对称窗口扩展 + 多源编排
- `com.bilistudy.agent.ContextPlan`：包含 `intent`（`CONCEPT_LOCATE` / `CROSS_PART_COMPARE` / `SYLLABUS_CHECK` / `WEAKNESS_REVIEW`）、`topK`、`maxContextChars`、`includeSyllabus`、`includeWeaknesses`、`rewrittenQuery`、`fallbackUsed`、`corrections`。
- `com.bilistudy.agent.ContextPlanner`：支持规则快速规划与可选 LLM 语义规划（失败剥围栏重试 1 次，仍失败回退确定性规则路由）+ `PlanValidator` 边界校验。
- `ContextAssembler` 升级：
  - 将“粗暴末尾截断 5 分钟 Parent”升级为**以命中 `childText` 为中心向两侧对称扩展**，保留最密集的上下文语境；
  - 支持组装独立只读区块：`[课程考纲相关要求]` 与 `[个人历史薄弱点提醒]`（**绝不混入 `[E#]` 外部可校验视频证据编号**）。
- `StudyQaService` 接入 `ContextPlanner`、支持跨课程检索（`bvid == null` 或 `"ALL"`）、持久化 `qa_messages` 并在 `QaResponse` 返回 `ContextPipelineMetrics`。
- **单测**：`ContextPlannerAndPipelineTest` 覆盖规则路由、LLM 规划异常兜底、越界字段修正、对称窗口裁剪与多源不污染 `[E#]` 引用校验。

### Milestone 4.5.3：多课程期末总控、级联删除、多 P 增量拉取、`BenchCompare` 与前端升级
- SQLite 新增 `courses.exam_date`、`ingest_jobs`、`qa_messages`；实现 `deleteCourse(bvid)`（先删 `chunks_fts` 再级联删 `courses`）、`updateCourseExamDate`、`listAllActiveWeaknesses`、`saveQaMessage`/`listQaMessages`。
- `scripts/verify_bili.py` 新增 `--max-parts N` 支持多 P 批量拉取与断点续传（已存在 `.srt` 自动跳过）。
- `com.bilistudy.eval.BenchCompare`：读取两个评测报告并输出 Δ 变化与退步判定。
- REST API：`DELETE /api/courses/{bvid}`、`PATCH /api/courses/{bvid}/exam-date`、`GET /api/exam/overview`、`GET /api/qa/history`。
- `frontend/` 新增 `ExamOverviewView`（多科倒计时总览、全科错题清单、一键删除课程）、`QaView` 增「当前课程 / 全部期末课程」切换与历史问答自动回显。
- **验收**：`npm run build` + 全套 `mvn test` 全绿，同步更新 `docs/STATE.md` / `docs/ROADMAP.md` 并推送至 GitHub。
