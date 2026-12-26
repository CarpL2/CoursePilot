# BiliStudy Agent 工作指南

> 新会话接手本项目时，**第一步先读本文件和 `docs/STATE.md`**。

## 项目定位与最终技术栈
本地优先（Local-first）的 B 站课程/期末学习 Agent：结合用户考纲、PPT 与真题，对多 P B 站课程做分层索引、考点对齐与精确到秒的跨分 P 问答。

- **主服务与 Agent 引擎**：Java 17+ / Spring Boot 3 + 自研薄 Agent Runtime（`HttpClient` + `Jackson`）+ SQLite（含 FTS5）
- **音视频摄取 Worker**：Python 轻量脚本（`yt-dlp`、`ffmpeg`、`faster-whisper`），由 Java 通过 `ProcessBuilder` 调用并交换 JSON/SRT

## 硬性规则（Rules — 不要做什么）
1. **不引入重型 AI 框架**：不使用 Spring AI / LangChain4j / LangChain，保持自研薄 Runtime 与确定性控制。
2. **不引入外部重中间件**：MVP 阶段使用单机 SQLite（含 FTS5），不引入 MySQL / MongoDB / Elasticsearch。
3. **严禁提交隐私与缓存文件**：`*cookies*.txt`、`.env`、`data/`、`*.mp4`、`*.m4a`、`*.srt` 已在 `.gitignore` 中忽略，严禁提交到 Git 或在日志中打印 Cookie/API Key。
4. **原始数据不可覆写**：`raw_text` 与 `polished_text` 必须分离存储，确保可追溯、可重算。
5. **零幻觉时间戳**：所有返回给用户的时间戳与跳转链接必须来源于真实检索证据并通过 `CitationValidator` 确定性校验。
6. **改动必测与小步提交**：修改代码后必须运行对应测试（Java `mvn test` / Python `pytest`）确认全部通过；按 Conventional Commits（`feat/fix/docs/test(scope): ...`）原子小步提交，阶段结束时同步更新 `docs/STATE.md` 与 `docs/ROADMAP.md`。

## 按场景读文档路由
| 当前任务 | 必读文档 |
|---|---|
| 查看全局计划与里程碑 | `docs/ROADMAP.md` |
| 接手上次进度 / 了解下一步 | `docs/STATE.md` |
| 确认产品边界与不变量 | `docs/PRD.md` |
| 修改表结构 / 检索 / Runtime 架构 | `docs/ARCHITECTURE.md` |
| 设计或运行离线评测 | `docs/EVAL.md` |
| 了解历史技术选型原因 | `docs/adr/0001-*.md`, `docs/adr/0002-*.md` |
| 开发具体 Phase 功能 | `docs/specs/` 对应 Spec 文件 |
