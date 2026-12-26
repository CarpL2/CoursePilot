# BiliStudy 项目当前状态（STATE）

> 最后更新：2026-12-26

## 当前阶段
**Java（Spring Boot 3）主服务骨架与 Phase 1 核心链路已全部落地并通过 6/6 JUnit 5 测试 → 准备进入 Phase 2（Python 摄取调度 + 自研薄 Agent Runtime + `CitationValidator` + 考纲对齐）**

## 已完成
- **Step 0 数据验证（Python 摄取脚本已跑通）**：
  - `scripts/verify_bili.py`：42 集（580 分钟）多 P 元数据拉取、`cookies.txt` 秒拉 B 站 AI 字幕（`BV1vcSczNEGb_p1.ai-zh.srt`）以及 480p 翻页抽帧。
  - `scripts/transcribe_local.py`：无字幕自动降级本地 `faster-whisper-small (int8)`，CPU 实测 4.68x 实时倍速。
- **项目知识库与 ADR**：
  - `AGENTS.md`、`README.md`、`docs/PRD.md`、`docs/ARCHITECTURE.md`、`docs/EVAL.md`
  - `docs/adr/0001-local-sqlite-and-subtitle-fallback.md`
  - `docs/adr/0002-java-spring-boot-with-python-ingest.md`
- **Spring Boot 3（Java 21 + Maven）Phase 1 落地（`mvn test` 6/6 通过）**：
  - 项目配置：`pom.xml`（Spring Boot 3.3.5 + `sqlite-jdbc` 3.46.1.3 + JUnit 5）、`src/main/resources/application.yml`、`StudyProperties.java`。
  - 摄取与纠偏：`SrtParser.java`（支持 `.srt` 与 Whisper `.json`）、`TerminologyPolisher.java`（保留 `rawText` 不变）、`ParentChildChunker.java`（Parent 300s / Child 45s）。
  - 存储与检索（端口隔离）：`StudyRepository.java` 接口 + `SqliteStudyRepository.java`（WAL + FTS5 + `agent_traces`）+ `FtsTokenizer.java`（中英混合单字+二元分词）。
  - 服务与 Web API：`StudyIndexService.java`、`StudyController.java`（`GET /api/health`、`POST /api/ingest/srt`、`GET /api/search`）。
  - 单元测试与端到端验收：`Phase1CoreTest.java`（5 个用例，含真实 P1 字幕 322 段 → 3 Parent / 17 Child、单集纠偏 39 次 `Vibe Coding` 的消融验证）与 `StudyControllerTest.java`（Spring Boot Web 集成测试）。
- **Python 参考原型（已保留作对照基线）**：`src/bilistudy/` 与 `tests/test_phase1.py`（4/4 `pytest`）。

## 已踩坑与关键事实
1. Windows 新版 Edge/Chrome 启用 App-Bound 加密，`yt-dlp --cookies-from-browser` 报 DPAPI 错误，统一使用本地 `www.bilibili.com_cookies.txt`（已被 `.gitignore` 忽略）。
2. B 站 AI 字幕存在 `Vibe Coding -> web coding / 外部coding`、`Claude Code -> cloud code` 等术语漂移，必须保留 `raw_text` / `polished_text` 分离的术语纠偏层。
3. Windows 下 `@SpringBootTest` 结合 SQLite `@TempDir` 时，需标注 `@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)` 以确保 `@PreDestroy` 先关闭 SQLite 连接再清理临时目录。

## 下一步第一件事（Phase 2）
1. 实现 Java 异步调度 Python 摄取脚本的 `IngestWorker`（通过 `ProcessBuilder` 调用 `verify_bili.py` / `transcribe_local.py`，支持 B 站 URL 一键入库与多 P 按需索引）；
2. 实现自研薄 `AgentRuntime`（基于 Java 标准 `HttpClient` + `Jackson` 对接 OpenAI-compatible 协议，支持超时、Token 预算、降级与 `FakeLlmClient` 离线单测）；
3. 实现确定性引用校验器 `CitationValidator`（100% 校验 `[E1]` 与 `[pN MM:SS]` 时间戳合法性）；
4. 落地“以题定位问答”与“考纲对齐”两个核心工作流及对应 REST API。
