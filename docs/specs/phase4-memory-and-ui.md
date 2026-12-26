# Spec: Phase 4 — 异步摄取编排、防假懂薄弱点记忆（Weakness Memory）与 4-Tab Web 工作台

## 目标
将 CoursePilot 从“单次检索问答工具”升级为**带异步任务编排、长期学习记忆与完整前端工作台的垂直学习 Agent**：
1. **异步摄取状态机（`AsyncIngestService`）**：支持输入 B 站课程 URL，后台通过 Java 线程池异步调度 `PythonIngestWorker` 拉取元数据/AI 字幕并自动入库，暴露任务状态查询与已入库课程列表；
2. **长期记忆与防假懂闭环（`weakness_memory` + `QuizAndMemoryService`）**：
   - 基于已索引视频证据生成 2–3 道期末风自测题（每道题强绑定真实 `chunk_id` 与跳转秒数，零幻觉）；
   - 批改用户作答；答错自动写入或累加到 `weakness_memory`（支持状态流转 `active -> resolved`）；
   - 生成“考前薄弱点回跳清单”，一键跳转回漏听的原视频秒数；
3. **4-Tab 本地 Web 工作台**：课程库与 URL 导入 / 考纲对齐砍时长 / 以题定位问答 / 考点自测与薄弱点错题本。

---

## 模块拆解与原子提交计划

### Milestone 4.1：异步 B 站 URL 入库状态机 + 课程列表查询
- `StudyRepository` & `SqliteStudyRepository` 新增：
  - `CourseSummary(long id, String bvid, String title, double totalDuration, int videoCount, int chunkCount)`
  - `listCourses()`
- `com.bilistudy.service.AsyncIngestService`（`@Service`）：
  - 使用有界线程池（`ExecutorService`）管理后台摄取任务，维护线程安全的 `ConcurrentHashMap<String, IngestJobStatus>`；
  - 状态机：`PENDING -> FETCHING -> INDEXING -> DONE | FAILED`；
  - 调用 `PythonIngestWorker.fetchBilibiliMetadataAndSubs(...)` 后自动扫描输出目录的 `.srt` / `.json`，调用 `StudyIndexService` 完成术语纠偏与入库；
  - REST API：`POST /api/ingest/bili`（提交异步任务返回 `jobId`）、`GET /api/ingest/jobs/{jobId}`（轮询状态）、`GET /api/courses`（查看已入库课程列表）。
- **测试**：`AsyncIngestServiceTest`（使用 stub worker 验证异步状态机流转、失败状态捕获与自动入库）。

### Milestone 4.2：防假懂闭环 — 考点小测 + `weakness_memory` 长期记忆
- SQLite 新增 `weakness_memory` 表：
  - `id, course_id, topic, question, user_answer, expected_points, status ('active'|'resolved'), wrong_count, evidence_chunk_id, jump_url, created_at, updated_at`
- `StudyRepository` & `SqliteStudyRepository` 新增薄弱点 CRUD：`upsertWeakness(...)`、`listWeaknesses(long courseId, String status)`、`updateWeaknessStatus(long id, String status)`。
- `com.bilistudy.agent.QuizAndMemoryService`（`@Service`）：
  - `generateQuiz(String bvid, String topic, int count)`：先检索该考点真实证据包 `EvidenceBundle`，让 LLM 基于证据生成结构化 JSON 小测（题干、参考要点、引用的 `evidence_id`），**确定性校验每道题的 `evidence_id` 并绑定真实 `chunkId` 和 `jumpUrl`**（LLM 不可用时降级为基于原文片段的确定性自测卡片）；
  - `gradeAndRecord(String bvid, String topic, String question, String expectedPoints, String userAnswer, Long evidenceChunkId, String jumpUrl)`：调用 LLM 批改（或离线规则降级），若 `passed == false`，自动写入/累加到 `weakness_memory`（`wrong_count + 1`）；若 `passed == true`，返回肯定反馈；
  - `listReviewPlan(String bvid)` & `markResolved(long weaknessId)`：输出按错误次数降序排列的“考前薄弱点回跳清单”。
- REST API：`POST /api/quiz/generate`、`POST /api/quiz/grade`、`GET /api/weaknesses`、`POST /api/weaknesses/{id}/resolve`。
- **测试**：`QuizAndMemoryTest`（用 `FakeLlmClient` 验证出题引用校验、答错自动入库并累加 `wrong_count`、标记掌握 `resolved` 及 LLM 故障降级）。

### Milestone 4.3：升级 4-Tab 本地 Web 工作台 + 完整集成测试
- 升级 `src/main/resources/static/index.html`：清晰的 4 Tab 导航（课程库与 URL/SRT 导入、考纲对齐砍时长、以题定位问答、考点自测与薄弱点本），支持一键切换已索引课程、实时轮询异步任务进度、在线做题批改与薄弱点一键回跳 B 站。
- 扩充 `StudyControllerTest` 覆盖 `/api/courses` 与 `/api/weaknesses` 接口。

---

## 验收标准
- `mvn test` 全部通过（无须真实 API Key 即可离线运行）；
- 每个 Milestone 独立原子提交，阶段结束后同步更新 `docs/STATE.md`、`docs/ROADMAP.md` 并推送至 GitHub。
