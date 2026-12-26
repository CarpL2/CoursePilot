# BiliStudy 项目当前状态（STATE）

> 最后更新：2026-12-26

## 当前阶段
**Phase 2 已全部完成并通过 15/15 JUnit 5 测试 → 准备进入 Phase 3（Embedding 向量 + RRF 混合检索 + 离线评测集与 3 组消融实验）**

## 已完成
- **Phase 0（数据验证）**：`scripts/verify_bili.py`（42 集元数据 + `cookies.txt` AI 字幕 + 480p 抽帧）与 `scripts/transcribe_local.py`（本地 `faster-whisper-small` CPU 4.68x 实时倍速）。
- **Phase 1（Java 底座与 SQLite FTS5 检索）**：
  - Spring Boot 3.3.5 + Java 21 + `sqlite-jdbc` + `StudyRepository` 端口接口隔离；
  - `SrtParser`、`TerminologyPolisher`、`ParentChildChunker`、`FtsTokenizer`、`SqliteStudyRepository`、`StudyIndexService`、`StudyController`。
- **Phase 2（自研薄 Agent Runtime + 确定性引用校验 + 核心工作流，`mvn test` 15/15 通过）**：
  - **薄 Runtime**：`LlmClient` 接口 + `OpenAiCompatibleLlmClient`（默认对接 DeepSeek，支持超时/重试/截断检测/错误归一化）+ `FakeLlmClient`（离线可编程测试桩）；
  - **零幻觉边界**：`EvidenceItem`、`EvidenceBundle`、`ContextAssembler`、`CitationValidator`（100% 校验 `[E#]` 编号与 `[pN MM:SS]` 时间戳区间，越界自动拦截）；
  - **PDF/Markdown 考纲解析与扩展表**：引入 `Apache PDFBox 3.0.3` 实现 `SyllabusParser`（PDF 逐页保留 `P{page}`），SQLite 新增 `syllabus_items`、`alignments`、`course_glossaries` 及 `agent_traces` Token 统计列；
  - **核心工作流与调度**：`StudyQaService`（以题定位问答 + 零命中确定性拒答 + LLM 故障确定性降级）、`SyllabusAlignmentService`（考点对齐 + 砍时长统计）、`GlossaryGeneratorService`（自动术语表生成与缓存）、`PythonIngestWorker`（Java `ProcessBuilder` 调度 Python 摄取）；
  - **Web API**：`/api/health`、`/api/ingest/srt`、`/api/search`、`/api/qa`、`/api/syllabus/import`、`/api/syllabus/import-pdf`、`/api/syllabus/align`、`/api/glossary/generate`。
- **Git 与规划文档**：已初始化本地 Git，按 Conventional Commits 保持原子小步提交；维护 `docs/ROADMAP.md`、`docs/STATE.md`、`docs/specs/`。

## 已踩坑与关键事实
1. Windows 新版 Edge/Chrome 启用 App-Bound 加密，`yt-dlp --cookies-from-browser` 报 DPAPI 错误，统一使用本地 `www.bilibili.com_cookies.txt`（已被 `.gitignore` 忽略）。
2. B 站 AI 字幕存在 `Vibe Coding -> web coding / 外部coding`、`Claude Code -> cloud code` 等术语漂移，已支持手工词表与自动 LLM 术语表缓存。
3. Windows 下 `@SpringBootTest` 结合 SQLite `@TempDir` 需标注 `@DirtiesContext(AFTER_CLASS)`，确保 `@PreDestroy` 先关闭 SQLite 连接再删临时目录。
4. 考纲对齐时 BM25 可能因共享通用词（如“日志”）出现沾边误命中，必须由 LLM 判定器结合上下文拒绝为 `not_covered`，且对不存在的 `evidence_id` 做确定性校验拦截。

## 下一步第一件事（Phase 3）
1. 编写 `docs/specs/phase3-hybrid-eval.md`；
2. 实现 OpenAI-compatible `EmbeddingClient` + SQLite `chunk_embeddings`（Float32 BLOB）+ 内存余弦相似度 + **RRF 混合检索融合**（Embedding 故障自动降级纯 BM25 并记 `degraded=true`）；
3. 构造支持多课程的 15 条离线评测样本（`eval/samples/`）与 Java 评测执行器，输出 3 组消融实验对比报表（`eval/runs/`）；
4. 如需在线联调 DeepSeek，配置环境变量 `DEEPSEEK_API_KEY` 启动 `mvn spring-boot:run` 即可直接调用 `/api/qa` 与 `/api/syllabus/align`。
