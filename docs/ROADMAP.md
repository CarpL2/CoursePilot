# BiliStudy 全局路线图（ROADMAP）

> 定位：本地优先（Local-first）的 B 站课程/期末学习 Agent。  
> 技术栈：Java 21 / Spring Boot 3 + 自研薄 Agent Runtime + SQLite（FTS5 + 向量，端口接口隔离）+ Python 音视频摄取脚本。

## 阶段总览

| 阶段 | 名称 | 核心目标 | 状态 |
|---|---|---|---|
| **Phase 0** | 数据链路可行性验证 | 跑通多 P 元数据、AI 字幕拉取、无字幕本地 Whisper 降级、480p 抽帧 | ✅ 已完成 |
| **Phase 1** | 存储与词法检索底座（Java） | Spring Boot 3 骨架、SRT/Whisper 解析、术语纠偏、父子时间片、SQLite FTS5 + Web API | ✅ 已完成 |
| **Phase 2** | 薄 Agent Runtime 与核心工作流 | Python 摄取调度、自研薄 LLM Runtime、`CitationValidator`、以题定位与考纲对齐 | ⏳ 下一步 |
| **Phase 3** | 混合检索（Hybrid）与离线评测 | Embedding 向量 + RRF 融合 + 降级、15 条评测集、3 组消融对比报告 | ⏳ 待启动 |
| **Phase 4** | 本地 Web UI 与学习闭环 | 轻量前端界面（导入/考纲对齐/问答一键跳秒）、错题自测与薄弱点记忆 | ⏳ 待启动 |
| **Phase 5** | 视觉补盲与扩展适配（V2/V3） | 480p 稳定帧去抖 + pHash 去重 + OCR/VLM、浏览器插件推送适配、PG/MySQL 存储扩展 | ⏳ 规划中 |

---

## 各阶段详细交付物与验收标准

### Phase 0：数据链路验证（✅ 已完成）
- **交付物**：`scripts/verify_bili.py`、`scripts/transcribe_local.py`、`docs/adr/0001-*.md`。
- **验收**：42 集多 P 元数据拉取通过；`cookies.txt` 秒拉 P1 AI 字幕；本地 `faster-whisper-small` 实测 4.68x 实时倍速。

### Phase 1：Java 主服务骨架与检索底座（✅ 已完成）
- **交付物**：
  - Spring Boot 3 Maven 项目（Java 21、`sqlite-jdbc`、JUnit 5）；
  - `SrtParser`、`TerminologyPolisher`、`ParentChildChunker`、`FtsTokenizer`；
  - `StudyRepository`（接口隔离）+ `SqliteStudyRepository`（WAL + FTS5 + `agent_traces`）；
  - `StudyIndexService`、`StudyController`（`/api/health`、`/api/ingest/srt`、`/api/search`）。
- **验收**：`mvn test` 6/6 全通过；真实 P1 字幕单集纠偏 39 次 `Vibe Coding`，无纠偏搜 `Vibe` 0 命中 → 开启后精准命中并生成 `?p=1&t=S` 跳转链接。

### Phase 2：薄 Agent Runtime 与核心工作流（⏳ 下一步）
- **交付物**：
  1. `PythonIngestWorker`（Java `ProcessBuilder` 异步调用 Python 脚本，输入 B 站 URL 自动拉取元数据/字幕/Whisper 降级并入库）；
  2. 自研薄 `AgentRuntime`（Java 标准 `HttpClient` + `Jackson` 对接 OpenAI-compatible 协议，支持超时、Token 预算、错误归一化、SSE/普通输出与 `FakeLlmClient` 离线测试）；
  3. 确定性引用校验器 `CitationValidator`（正则提取 `[E1]` / `[pN MM:SS]`，100% 校验时间戳落在真实证据区间内，越界拦截或触发拒答）；
  4. 两大核心工作流与接口：
     - **以题定位问答**（`/api/qa`）：Small-to-Big 上下文组装 → LLM 生成带引用解答 → `CitationValidator` 校验 → 写入 `agent_traces`；
     - **考纲导入与考点对齐**（`/api/syllabus/import`、`/api/syllabus/align`）：解析 Markdown/TXT 考纲 → 映射到多 P 视频片段（`must_watch` / `optional` / `skip` / `not_covered`）。
- **验收**：离线 `FakeLlmClient` 覆盖正常引用、编造时间戳拦截、无证据拒答、超时兜底；接真实模型（DeepSeek/Qwen）在 P1/多 P 课程上跑通端到端问答与考点对齐。

### Phase 3：混合检索与离线评测（⏳ 待启动）
- **交付物**：
  - `EmbeddingClient` + `chunk_embeddings`（Float32 BLOB 存 SQLite，内存矩阵余弦相似度）+ **RRF 融合**（Embedding 故障自动降级纯 BM25 并记 `degraded=true`）；
  - `eval/samples/` 15 条手工标注评测集（术语漂移 5 + 考纲对齐 5 + 边界拒答 5）；
  - 评测执行器与 `eval/runs/` 3 组消融实验对比报表（纯向量 vs Hybrid 无纠偏 vs MVP-Full）。
- **验收**：Recall@5 ≥ 80%、Timestamp Accuracy ≥ 80%、Citation Validity = 100%、Refusal Accuracy ≥ 90%。

### Phase 4：本地 Web UI 与防假懂闭环（⏳ 待启动）
- **交付物**：
  - Spring Boot 托管的轻量本地 Web 前端（`http://localhost:8080`）：课程导入、考纲对齐进度表、问答聊天与 B 站秒级跳转卡片；
  - `weakness_memory` 薄弱点记忆与考前小测回跳清单。
- **验收**：浏览器完整走通“导课 → 导考纲 → 看砍时长路径 → 提问跳秒 → 做题记错”闭环。

### Phase 5：视觉补盲与架构扩展（⏳ 规划中）
- **交付物**：480p 稳定帧去抖 + pHash 去重 + OCR/VLM 板书公式提取；浏览器插件字幕直推端点；PostgreSQL (`pgvector`) 可选 `StudyRepository` 实现。

---

## Git Commit 节奏与规范
1. **原子小步提交**：每完成一个可编译通过测试的模块、Bug 修复或 Spec/文档里程碑即提交，不攒巨型提交。
2. **Conventional Commits 格式**：`feat(scope): ...`、`fix(scope): ...`、`docs(scope): ...`、`refactor(scope): ...`、`test(scope): ...`。
3. **提交前双检**：确认 `mvn test` 通过，且 `git status` 不包含 `*cookies*.txt`、`.env`、`data/`、`target/` 等忽略文件。
