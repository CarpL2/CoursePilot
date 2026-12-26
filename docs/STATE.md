# BiliStudy 项目当前状态（STATE）

> 最后更新：2026-12-26

## 当前阶段
**Phase 3（MVP 全部核心里程碑）已完成并通过 18/18 JUnit 5 测试 → 准备进入 Phase 4（完整本地 Web UI、错题自测与 `weakness_memory` 薄弱点记忆闭环）或推送 GitHub**

## 已完成
- **Phase 0（数据验证）**：`scripts/verify_bili.py`（42 集元数据 + `cookies.txt` AI 字幕 + 480p 抽帧）与 `scripts/transcribe_local.py`（本地 `faster-whisper-small` CPU 4.68x 实时倍速）。
- **Phase 1（Java 底座与 SQLite FTS5 检索）**：Spring Boot 3.3.5 + Java 21 + `sqlite-jdbc` + `StudyRepository` 端口隔离 + `SrtParser` / `TerminologyPolisher` / `ParentChildChunker` / `FtsTokenizer`。
- **Phase 2（自研薄 Agent Runtime + 确定性引用校验 + 核心工作流 + 本地体验页）**：
  - `OpenAiCompatibleLlmClient`（默认 DeepSeek）+ `FakeLlmClient` + `CitationValidator`（100% 校验 `[E#]` 与时间戳，拒答时清空误导性跳转链接）；
  - `Apache PDFBox 3.0.3` PDF/Markdown 考纲解析 + `StudyQaService` + `SyllabusAlignmentService` + `GlossaryGeneratorService` + `PythonIngestWorker`；
  - 零依赖本地 Web 控制台 `src/main/resources/static/index.html`（已通过真实 DeepSeek 端到端实测验证）。
- **Phase 3（Embedding 混合检索 RRF + 词法覆盖率门控 + 15 条离线消融评测，`mvn test` 18/18 通过）**：
  - `EmbeddingClient` / `OpenAiCompatibleEmbeddingClient` / `FloatVectorCodec` + SQLite `chunk_embeddings`（Float32 BLOB）+ `HybridRetrievalService`（BM25 + Vector RRF 融合，故障自动降级纯 BM25 并记 `degraded=true`）；
  - `SqliteStudyRepository` 新增词法覆盖率门控（长查询至少命中 ≥2 且 ≥25% 词元），将离线拒答准确率从 `42.9%` 提升至 `100.0%`；
  - 15 条手工标注评测集 `eval/samples/sdd_p1_samples.json` 与 `EvalRunner`，产出 3 组消融对比报告 `eval/runs/ablation-latest.md` / `.csv`：
    - `Baseline-1`（纯向量无纠偏）：Recall@5 `37.5%`，术语漂移 `20.0%`，Timestamp Acc `37.5%`
    - `Baseline-2`（Hybrid RRF 无纠偏）：Recall@5 `87.5%`，术语漂移 `80.0%`，Timestamp Acc `62.5%`
    - **`MVP-Full`（Hybrid RRF + 术语纠偏 + 父子片 + CitationValidator）**：Recall@5 **`100.0%`**，术语漂移 **`100.0%`**，Timestamp Acc **`75.0%`**，Citation Validity **`100.0%`**，Refusal Acc **`100.0%`**，平均耗时 **`1.83ms`**。

## 已踩坑与关键事实
1. Windows 新版 Edge/Chrome 启用 App-Bound 加密，`yt-dlp --cookies-from-browser` 报 DPAPI 错误，统一使用本地 `www.bilibili.com_cookies.txt`（已被 `.gitignore` 忽略）。
2. Windows PowerShell 5.1 中 `Get-Content` 返回的字符串带 `PSPath` 属性，会导致 `ConvertTo-Json` 序列化成对象；本地体验推荐直接走 `http://localhost:8080` Web 控制台。
3. 长查询在 BM25 `OR` 检索下容易因单个泛用词（如“如何”“系统”）误命中无关片段，引入词法覆盖率门控后，超纲题在检索层即可实现 0 Token 确定性拒答（Refusal Acc `42.9% -> 100.0%`）。

## 下一步第一件事（Phase 4）
1. 实现防假懂闭环：`weakness_memory`（薄弱点记忆表，绑定证据时间段与修订记录）+ 基于已学考点生成 2–3 道期末风小测 + 错题回跳清单；
2. 升级本地 Web 控制台（支持输入 B 站 URL 一键触发 `PythonIngestWorker` 异步入库、查看已索引课程列表、错题本与回跳）；
3. 可选：将当前干净的 Git 提交历史推送至远端 GitHub 仓库。
