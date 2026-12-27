# CoursePilot（原 BiliStudy）项目当前状态（STATE）

> 最后更新：2026-12-26 | 远端仓库：https://github.com/CarpL2/CoursePilot

## 当前阶段
**Phase 4 已全部完成并通过 22/22 JUnit 5 测试并同步至 GitHub → 准备进入 Phase 5（视觉补盲：480p 稳定帧去抖 + pHash 去重 + OCR/VLM 公式板书解析，或扩充多门期末课评测集）**

## 已完成
- **Phase 0（数据验证）**：`scripts/verify_bili.py`（42 集元数据 + `cookies.txt` AI 字幕 + 480p 抽帧）与 `scripts/transcribe_local.py`（本地 `faster-whisper-small` CPU 4.68x 实时倍速）。
- **Phase 1（Java 底座与 SQLite FTS5 检索）**：Spring Boot 3.3.5 + Java 21 + `sqlite-jdbc` + `StudyRepository` 端口隔离 + `SrtParser` / `TerminologyPolisher` / `ParentChildChunker` / `FtsTokenizer`。
- **Phase 2（自研薄 Agent Runtime + 确定性引用校验 + 核心工作流）**：
  - `OpenAiCompatibleLlmClient`（默认 DeepSeek）+ `FakeLlmClient` + `CitationValidator`（100% 校验 `[E#]` 与时间戳，拒答时清空误导性跳转链接）；
  - `Apache PDFBox 3.0.3` PDF/Markdown 考纲解析 + `StudyQaService` + `SyllabusAlignmentService` + `GlossaryGeneratorService` + `PythonIngestWorker`。
- **Phase 3（Embedding RRF 混合检索 + 词法覆盖率门控 + 15 条离线消融评测）**：
  - `EmbeddingClient` / `OpenAiCompatibleEmbeddingClient` / `FloatVectorCodec` + SQLite `chunk_embeddings`（Float32 BLOB）+ `HybridRetrievalService`（BM25 + Vector RRF 融合，故障自动降级纯 BM25 并记 `degraded=true`）；
  - 词法覆盖率门控将离线 Refusal Acc 从 `42.9%` 提升至 `100.0%`；
  - 3 组消融对比报告 `eval/runs/ablation-latest.md` / `.csv`：`MVP-Full` Recall@5 **`100.0%`**，术语漂移 **`100.0%`**，Citation Validity **`100.0%`**，Refusal Acc **`100.0%`**。
- **Phase 4（异步摄取编排 + `weakness_memory` 长期记忆防假懂闭环 + 独立 React 前端工程，`mvn test` 22/22 通过）**：
  - `AsyncIngestService`（有界线程池 + 状态机 `PENDING -> FETCHING -> INDEXING -> DONE/FAILED`）与 `GET /api/courses`、`POST /api/ingest/bili`、`GET /api/ingest/jobs/{jobId}`；
  - SQLite `weakness_memory` 表 + `QuizAndMemoryService`（基于课程证据出题 + 确定性绑定真实跳转秒数 + 批改 + 答错累加 `wrong_count` + 考前薄弱点回跳清单 + 标记掌握 `resolved`）；
  - 独立现代前端工程 `frontend/`（React 19 + TypeScript + Vite 6 + Tailwind CSS v4 + Lucide 图标），按 `frontend-design` / `ui-ux-pro-max` / `audit-ai-design-slop` 反 AI 味规范打造纯净极简桌面级工作台（含交互式课程砍时长时间轴与荧光高光标记），开发态代理 `/api -> localhost:8080`，生产构建自动输出至 `src/main/resources/static/`。

## 已踩坑与关键事实
1. Windows 新版 Edge/Chrome 启用 App-Bound 加密，`yt-dlp --cookies-from-browser` 报 DPAPI 错误，统一使用本地 `www.bilibili.com_cookies.txt`（已被 `.gitignore` 忽略）。
2. 长查询在 BM25 `OR` 检索下容易因单个泛用词误命中无关片段，引入词法覆盖率门控后，超纲题在检索层即可实现 0 Token 确定性拒答（Refusal Acc `42.9% -> 100.0%`）。
3. Windows 下 `@SpringBootTest` 结合 SQLite `@TempDir` 需标注 `@DirtiesContext(AFTER_CLASS)` 确保先释放 SQLite 文件句柄。

## 下一步第一件事（Phase 5 可选演进）
1. **视觉补盲流水线（V2）**：对公式/板书密集分 P，在 Python Sidecar 增加稳定帧去抖（过滤瞬时弹窗）+ pHash 感知哈希去重 + OCR/轻量 VLM 提取公式与板书文本并挂接到对应时间戳 Chunk；
2. **多课程离线评测扩充**：在 `eval/samples/` 下新增第 2 门大学期末课（如计网/操作系统）评测样本，进一步充实消融对比数据；
3. **可选存储扩展**：新增 `@Profile("postgres")` 的 PostgreSQL (`pgvector`) `StudyRepository` 实现以支持多用户云端部署。
