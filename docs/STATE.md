# CoursePilot（原 BiliStudy）项目当前状态（STATE）

> 最后更新：2026-12-28 | 远端仓库：https://github.com/CarpL2/CoursePilot

## 当前阶段
**Phase 5A（实战闭环打通）已全部完成并通过全套 JUnit 5 测试、React 生产构建与 Python 语法检查 → 准备进入 Phase 5B（用真实 20~40 集大学/技术长课跑端到端实战与多课程离线评测）**

## 已完成
- **Phase 0（数据验证）**：`scripts/verify_bili.py`（42 集元数据 + `cookies.txt` AI 字幕 + `--max-parts N` 多 P 断点续传 + `--whisper-only` 音频转写降级 + 480p 抽帧）与 `scripts/transcribe_local.py`（本地 `faster-whisper-small` CPU 4.68x 实时倍速）。
- **Phase 1（Java 底座与 SQLite FTS5 检索）**：Spring Boot 3.3.5 + Java 21 + `sqlite-jdbc` + `StudyRepository` 端口隔离 + `SrtParser` / `TerminologyPolisher` / `ParentChildChunker` / `FtsTokenizer`。
- **Phase 2（自研薄 Agent Runtime + 确定性引用校验 + 核心工作流）**：
  - `OpenAiCompatibleLlmClient`（默认 DeepSeek）+ `FakeLlmClient` + `CitationValidator`（100% 校验 `[E#]` 与时间戳，拒答时清空误导性跳转链接）；
  - `Apache PDFBox 3.0.3` PDF/Markdown 考纲解析 + `StudyQaService` + `SyllabusAlignmentService` + `GlossaryGeneratorService` + `PythonIngestWorker`。
- **Phase 3（Embedding RRF 混合检索 + 词法覆盖率门控 + 15 条离线消融评测）**：
  - `EmbeddingClient` / `OpenAiCompatibleEmbeddingClient` / `FloatVectorCodec` + SQLite `chunk_embeddings`（Float32 BLOB）+ `HybridRetrievalService`（BM25 + Vector RRF 融合，故障自动降级纯 BM25 并记 `degraded=true`）；
  - 词法覆盖率门控将离线 Refusal Acc 从 `42.9%` 提升至 `100.0%`；`MVP-Full` Recall@5 **`100.0%`**，术语漂移 **`100.0%`**，Citation Validity **`100.0%`**，Refusal Acc **`100.0%`**。
- **Phase 4（异步摄取编排 + `weakness_memory` 长期记忆防假懂闭环 + 独立 React 前端工程）**：
  - `AsyncIngestService`、`QuizAndMemoryService`、独立现代前端 `frontend/`（React 19 + TypeScript + Vite 6 + Tailwind CSS v4 + Lucide 图标）。
- **Phase 4.5（多协议 LLM 适配器 + 上下文工程升级 + 多课程期末总控与数据生命周期）**：
  - `AnthropicMessagesLlmClient`、`GeminiGenerateContentLlmClient`、`@Primary RoutingLlmClient`；
  - `ContextPlanner` + `PlanValidator` + 对称窗口扩展 + 多源隔离编排；
  - SQLite 12 表（增 `courses.exam_date`、`ingest_jobs`、`qa_messages`）与事务级安全级联删除 `deleteCourse(bvid)`；`BenchCompare` 回归对比器；前端 `ExamOverviewView` 与跨科检索。
- **Phase 5A（实战闭环打通，`mvn test` 34/34 全通过）**：
  - **全链路接入 `HybridRetrievalService`**：`StudyIndexService` 入库自动触发向量写入（未配 Key 静默降级），`StudyQaService`、`SyllabusAlignmentService`、`QuizAndMemoryService` 全部走混合检索；
  - **全自动摄取闭环**：`AsyncIngestService` 解析 `metadata.json` 回填真实分 P 标题与课程名、自动调用 `GlossaryGeneratorService` 为新课生成并缓存专属术语表、无 B 站 AI 字幕时自动降级调用本地 Whisper 转写；
  - **并发考纲对齐 + `概念 / 例题` 多片段 + 按需前置追溯**：`SyllabusAlignmentService` 改为 4 并发对齐提速，数据库 `alignments.segment_role` 支持单考点同时绑定 `concept`（概念讲解）与 `example`（例题演练），新增 `POST /api/prereq/trace` 按需基于当前片段真实字幕在 `part < current` 前序分 P 校验前置概念（课内跳秒 / 课外文字速补，绝不编造时间戳）；
  - **多轮追问与一键启动**：`StudyQaService` 自动识别指代追问并携带最近 2 轮有效历史改写检索词；新增 `start.bat` 与 `.env.example` 开箱即用启动脚本。

## 已踩坑与关键事实
1. Windows 新版 Edge/Chrome 启用 App-Bound 加密，`yt-dlp --cookies-from-browser` 报 DPAPI 错误，统一使用本地 `www.bilibili.com_cookies.txt`（已被 `.gitignore` 忽略），且 `verify_bili.py` 默认直连 `--proxy ""`。
2. 词法覆盖率门控 + `ContextPlanner` 元意图词剥离确保超纲题 0 Token 确定性拒答（Refusal Acc `100.0%`）且不误杀考纲类提问。
3. SQLite FTS5 虚拟表不支持外键 `ON DELETE CASCADE`，`deleteCourse` 必须在同一事务中显式先清 `chunks_fts`。
4. 考纲并发对齐（4 线程）在离线 `FakeLlmClient` FIFO 单测中可通过构造器控制 `alignmentConcurrency=1`，同时在生产 Spring Bean 中默认启用 4 并发。

## 下一步第一件事（Phase 5B：真实长课实战与评测扩充）
1. 选定 1 门真实的 20~40 集 B 站大学期末/技术长课（如操作系统 / 计网 / 数据库）+ 真实考纲 PDF，批量拉取并跑通全链路实战；
2. 扩充第 2 门课程离线评测集（含前置定义定位样本），通过 `BenchCompare` 产出多课程对比报告；
3. 可选 Phase 5C：视觉补盲（480p 稳定帧去抖 + pHash 去重 + OCR/VLM 公式板书解析）。
