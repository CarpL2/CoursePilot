# CoursePilot（原 BiliStudy）项目当前状态（STATE）

> 最后更新：2026-12-27 | 远端仓库：https://github.com/CarpL2/CoursePilot

## 当前阶段
**Phase 4.5 已全部完成并通过 31/31 JUnit 5 测试与 React 生产构建 → 准备进入 Phase 5（视觉补盲：480p 稳定帧去抖 + pHash 去重 + OCR/VLM 公式板书解析，或扩充多门期末课评测集）**

## 已完成
- **Phase 0（数据验证）**：`scripts/verify_bili.py`（42 集元数据 + `cookies.txt` AI 字幕 + `--max-parts N` 多 P 批量断点续传 + 480p 抽帧）与 `scripts/transcribe_local.py`（本地 `faster-whisper-small` CPU 4.68x 实时倍速）。
- **Phase 1（Java 底座与 SQLite FTS5 检索）**：Spring Boot 3.3.5 + Java 21 + `sqlite-jdbc` + `StudyRepository` 端口隔离 + `SrtParser` / `TerminologyPolisher` / `ParentChildChunker` / `FtsTokenizer`。
- **Phase 2（自研薄 Agent Runtime + 确定性引用校验 + 核心工作流）**：
  - `OpenAiCompatibleLlmClient`（默认 DeepSeek）+ `FakeLlmClient` + `CitationValidator`（100% 校验 `[E#]` 与时间戳，拒答时清空误导性跳转链接）；
  - `Apache PDFBox 3.0.3` PDF/Markdown 考纲解析 + `StudyQaService` + `SyllabusAlignmentService` + `GlossaryGeneratorService` + `PythonIngestWorker`。
- **Phase 3（Embedding RRF 混合检索 + 词法覆盖率门控 + 15 条离线消融评测）**：
  - `EmbeddingClient` / `OpenAiCompatibleEmbeddingClient` / `FloatVectorCodec` + SQLite `chunk_embeddings`（Float32 BLOB）+ `HybridRetrievalService`（BM25 + Vector RRF 融合，故障自动降级纯 BM25 并记 `degraded=true`）；
  - 词法覆盖率门控将离线 Refusal Acc 从 `42.9%` 提升至 `100.0%`；
  - 3 组消融对比报告 `eval/runs/ablation-latest.md` / `.csv`：`MVP-Full` Recall@5 **`100.0%`**，术语漂移 **`100.0%`**，Citation Validity **`100.0%`**，Refusal Acc **`100.0%`**。
- **Phase 4（异步摄取编排 + `weakness_memory` 长期记忆防假懂闭环 + 独立 React 前端工程）**：
  - `AsyncIngestService`（有界线程池 + 状态机 `PENDING -> FETCHING -> INDEXING -> DONE/FAILED`）与 `QuizAndMemoryService`；
  - 独立现代前端工程 `frontend/`（React 19 + TypeScript + Vite 6 + Tailwind CSS v4 + Lucide 图标），极简桌面工作台与交互式课程砍时长时间轴。
- **Phase 4.5（多协议 LLM 适配器 + 上下文工程升级 + 多课程期末总控与数据生命周期，`mvn test` 31/31 全通过）**：
  - **多协议适配器（Adapter + Factory）**：新增 `AnthropicMessagesLlmClient`（`/v1/messages`）、`GeminiGenerateContentLlmClient`（`:generateContent`）与 `@Primary RoutingLlmClient`，按 `bilistudy.llm.provider` 路由，统一归一化截断检测与 Token 统计；
  - **上下文工程升级**：新增 `ContextPlanner`（规则路由 + 可选 LLM 语义规划剥围栏重试 1 次 + 降级兜底）+ `PlanValidator` 边界硬修正 + `ContextAssembler` 以命中 Child 为中心的对称窗口扩展 + 多源隔离编排（考纲要点与历史薄弱点作为独立只读区块注入，严禁混入 `[E#]` 视频引用）+ `ContextPipelineMetrics` 全链路可观测；
  - **多课程期末总控与数据治理（12 张 SQLite 表）**：`courses.exam_date`、持久化 `ingest_jobs` 与 `qa_messages` 表；事务级安全级联删除 `deleteCourse(bvid)`（显式先清 `chunks_fts` 虚拟表再级联删除课程，杜绝幽灵检索命中）；`scripts/verify_bili.py --max-parts N` 多 P 批量断点续传；新增 `BenchCompare` 离线评测回归对比器；
  - **前端升级**：新增 **「期末总览」** 视图（多科考试倒计时设置、总时长 vs 考纲压缩必看时长汇总、全科置顶错题清单、一键安全删除课程），`QaView` 新增 **「当前课程 / 全部期末课程」** 跨科检索开关、意图标签与 SQLite 持久化历史对话自动回显。

## 已踩坑与关键事实
1. Windows 新版 Edge/Chrome 启用 App-Bound 加密，`yt-dlp --cookies-from-browser` 报 DPAPI 错误，统一使用本地 `www.bilibili.com_cookies.txt`（已被 `.gitignore` 忽略），且 `verify_bili.py` 默认直连 `--proxy ""` 避免本地代理干扰 B 站请求。
2. 长查询在 BM25 `OR` 检索下容易因单个泛用词误命中无关片段，引入词法覆盖率门控 + `ContextPlanner` 剥离学习元意图词后，既保证超纲题 0 Token 确定性拒答（Refusal Acc `100.0%`），又不误杀“XX 的期末考纲重点是什么”类提问。
3. SQLite FTS5 虚拟表不支持外键 `ON DELETE CASCADE`，因此 `deleteCourse` 必须在同一事务中先显式 `DELETE FROM chunks_fts WHERE video_id IN (...)` 再删除 `courses`。
4. Spring Boot 3 中含多个构造函数的 `@ConfigurationProperties` Java `record` 必须在主构造函数上标注 `@ConstructorBinding`。
5. Windows 下 `@SpringBootTest` 结合 SQLite `@TempDir` 需标注 `@DirtiesContext(AFTER_CLASS)` 确保先释放 SQLite 文件句柄。

## 下一步第一件事（Phase 5 可选演进）
1. **视觉补盲流水线（V2）**：对公式/板书密集分 P，在 Python Sidecar 增加稳定帧去抖（过滤瞬时弹窗）+ pHash 感知哈希去重 + OCR/轻量 VLM 提取公式与板书文本并挂接到对应时间戳 Chunk；
2. **多课程离线评测扩充**：在 `eval/samples/` 下新增第 2 门大学期末课（如计网/操作系统）评测样本，并用 `BenchCompare` 自动门禁回归；
3. **可选存储扩展**：新增 `@Profile("postgres")` 的 PostgreSQL (`pgvector`) `StudyRepository` 实现以支持多用户云端部署。
