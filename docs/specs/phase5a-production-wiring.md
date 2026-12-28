# Spec: Phase 5A — 实战闭环打通（Hybrid 接入、全自动摄取、概念/例题多段对齐、按需前置追溯与多轮追问）

## 背景与目标
在完成 Phase 0–4.5 的核心底座之后，通过代码审计与真实备考场景复盘，发现以下直接影响日常实用性的关键断层：
1. `HybridRetrievalService` 已验证通过，但线上问答/考纲对齐/出题仍直调纯 BM25，且入库未触发向量写入；
2. 新课摄取仍硬编码分 P 标题与 SDD 词表，且无 B 站 AI 字幕时未自动降级调用 `scripts/transcribe_local.py`（Whisper）；
3. 考纲对齐目前串行执行较慢、每个考点仅绑单片段（无法同时覆盖“概念讲解”与“例题演练”），且缺少“看不懂当前段时追溯前面分 P 首次定义”的轻量前置机制；
4. 问答页尚不支持结合最近历史轮次的多轮追问，且缺少开箱即用的一键启动脚本。

Phase 5A 严格遵循**简单、可控、可评测**原则，不引入重型知识图谱或重型框架，逐项打通上述闭环。

---

## 里程碑拆解

### Milestone 5A.1：全链路接入 `HybridRetrievalService`
- `StudyIndexService` 注入 `HybridRetrievalService`：字幕入库后自动尝试为该分 P 生成并写入 `chunk_embeddings`（未配 Embedding Key 或失败时静默降级，不阻断入库），`search()` 走混合检索。
- `StudyQaService`、`SyllabusAlignmentService`、`QuizAndMemoryService` 全部切入 `HybridRetrievalService`（保留原有单测构造器兼容）。
- `HybridRetrievalService` 新增 `searchBeforePart(query, topK, bvid, beforePartIndex)`，服务于前置概念追溯。

### Milestone 5A.2：全自动课程摄取闭环
- `AsyncIngestService` 解析 `metadata.json`（由 `verify_bili.py` 写出），为多 P 合集自动回填**真实分 P 标题**（以及无标题时的回退）。
- 首次导入新课程时，基于课程标题与前若干集真实分 P 标题，自动调用 `GlossaryGeneratorService.generateAndCache(...)` 生成课程专属术语表（替代硬编码 SDD 词表）；已有缓存直接复用。
- `PythonIngestWorker` 新增 `transcribeWithWhisperFallback(url, cookiesPath, outDir, timeout)`；当 `AsyncIngestService` 发现 B 站未返回 `.srt/.json` 字幕时，自动降级调用 `scripts/transcribe_local.py` 生成 Whisper JSON 字幕并继续入库。

### Milestone 5A.3：并发考纲对齐 + `概念段 / 例题段` 多片段输出 + 按需前置追溯
- `SyllabusAlignmentService.alignCourse` 改为有界线程池（4 并发）并行对齐考点，保持原始考纲顺序。
- 每个考点支持识别并返回多段证据（`concept` 概念讲解 + `example` 例题/真题演练），数据库 `alignments` 表新增 `segment_role`（`concept` / `example`）兼容存储多条对齐记录，避免只绑 1 段漏掉例题或原理。
- 新增克制的**按需前置追溯**服务方法与接口 `POST /api/prereq/trace`：
  - 仅分析当前必看片段的真实字幕原文（绝不凭空脑补），提取未在当前段解释的 1~2 个关键前置术语；
  - 用该术语在 `part_index < currentPartIndex` 的前序分 P 中通过 `HybridRetrievalService.searchBeforePart` 校验检索；
  - 命中前序分 P → 返回精确跳转卡片（`in_course`）；未命中 → 返回 2~3 句极简文字背景速补且绝不编造视频时间戳（`external`）。

### Milestone 5A.4：多轮上下文追问 + 前端交互升级 + 一键启动脚本
- `StudyQaService` 支持携带最近 2 轮同作用域对话历史，对指代/追问型短句（如“它”“那个算法”“怎么解决”等）结合上轮主题改写检索词并在 Prompt 中提供精简历史上下文。
- 前端 `SyllabusView` 支持展示每个考点的多个 `概念 / 例题` 跳转标签，并在每条命中考点上提供按需「查前置概念」按钮与内联可折叠前置卡片。
- 提供根目录 `start.bat`（自动加载 `.env` 环境变量，启动 Spring Boot 并打开浏览器）与 `.env.example`。
- 补全对应 JUnit 5 测试，跑通 `npm run build` + `mvn test` 全绿，更新 `docs/STATE.md` / `docs/ROADMAP.md` 并推送。
