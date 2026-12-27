# CoursePilot（原 BiliStudy）全局路线图（ROADMAP）

> 定位：本地优先（Local-first）的多课程期末备考与 B 站视频学习 Agent。  
> 技术栈：Java 21 / Spring Boot 3 + 自研薄 Agent Runtime（OpenAI / Anthropic / Gemini 多协议）+ SQLite（12 表，FTS5 + Float32 向量，端口接口隔离）+ React 19 独立前端 + Python 音视频摄取脚本。

## 阶段总览

| 阶段 | 名称 | 核心目标 | 状态 |
|---|---|---|---|
| **Phase 0** | 数据链路可行性验证 | 跑通多 P 元数据、AI 字幕拉取、无字幕本地 Whisper 降级、480p 抽帧 | ✅ 已完成 |
| **Phase 1** | 存储与词法检索底座（Java） | Spring Boot 3 骨架、SRT/Whisper 解析、术语纠偏、父子时间片、SQLite FTS5 + Web API | ✅ 已完成 |
| **Phase 2** | 薄 Agent Runtime 与核心工作流 | Python 摄取调度、自研薄 LLM Runtime、`CitationValidator`、以题定位与考纲对齐 | ✅ 已完成 |
| **Phase 3** | 混合检索（Hybrid）与离线评测 | Embedding 向量 + RRF 融合 + 降级、15 条评测集、3 组消融对比报告 | ✅ 已完成 |
| **Phase 4** | 本地 Web UI 与学习闭环 | 独立 React 19 桌面工作台（导入/考纲砍时长时间轴/问答跳秒）、错题自测与薄弱点记忆 | ✅ 已完成 |
| **Phase 4.5** | 多协议适配、上下文工程与期末总控 | OpenAI/Anthropic/Gemini 路由、`ContextPlanner`+`PlanValidator`+对称窗口、多科期末总览与级联删除、`BenchCompare` | ✅ 已完成 |
| **Phase 5** | 视觉补盲与扩展适配（V2/V3） | 480p 稳定帧去抖 + pHash 去重 + OCR/VLM、浏览器插件推送适配、PG/MySQL 存储扩展 | ⏳ 下一步 |

---

## 各阶段详细交付物与验收标准

### Phase 0：数据链路验证（✅ 已完成）
- **交付物**：`scripts/verify_bili.py`、`scripts/transcribe_local.py`、`docs/adr/0001-*.md`。
- **验收**：42 集多 P 元数据拉取通过；`cookies.txt` 秒拉 P1 AI 字幕；本地 `faster-whisper-small` 实测 4.68x 实时倍速。

### Phase 1：Java 主服务骨架与检索底座（✅ 已完成）
- **交付物**：Spring Boot 3 Maven 项目（Java 21、`sqlite-jdbc`、JUnit 5）；`SrtParser`、`TerminologyPolisher`、`ParentChildChunker`、`FtsTokenizer`；`StudyRepository` + `SqliteStudyRepository`；`StudyIndexService`、`StudyController`。
- **验收**：真实 P1 字幕单集纠偏 39 次 `Vibe Coding`，无纠偏搜 `Vibe` 0 命中 → 开启后精准命中并生成 `?p=1&t=S` 跳转链接。

### Phase 2：薄 Agent Runtime 与核心工作流（✅ 已完成）
- **交付物**：`PythonIngestWorker`、`OpenAiCompatibleLlmClient` / `FakeLlmClient`、`CitationValidator`、`SyllabusParser`（PDFBox 3）、`StudyQaService`、`SyllabusAlignmentService`、`GlossaryGeneratorService`。
- **验收**：正常引用、编造时间戳拦截、无证据拒答、模型故障降级全部通过离线测试与真实 DeepSeek 联调。

### Phase 3：混合检索与离线评测（✅ 已完成）
- **交付物**：`EmbeddingClient` + `chunk_embeddings`（Float32 BLOB）+ `HybridRetrievalService`（RRF 融合与故障降级）；15 条标注评测集与 `eval/runs/ablation-latest.md` 3 组消融报表。
- **验收**：`MVP-Full` Recall@5 `100.0%`、术语漂移 `100.0%`、Citation Validity `100.0%`、Refusal Accuracy `100.0%`。

### Phase 4：本地 Web UI 与防假懂闭环（✅ 已完成）
- **交付物**：`AsyncIngestService`、`weakness_memory` + `QuizAndMemoryService`、`frontend/`（React 19 + TypeScript + Vite 6 + Tailwind v4）。
- **验收**：浏览器完整走通“导课 → 导考纲 → 看砍时长时间轴 → 提问跳秒 → 做题记错”闭环。

### Phase 4.5：多协议 LLM 适配器、上下文工程与多课程期末总控（✅ 已完成）
- **交付物**：
  - `AnthropicMessagesLlmClient`、`GeminiGenerateContentLlmClient`、`RoutingLlmClient`；
  - `ContextPlan`、`ContextPlanner` + `PlanValidator`、`ContextAssembler` 对称窗口与多源隔离编排；
  - SQLite 12 表（增 `courses.exam_date`、`ingest_jobs`、`qa_messages`）与事务级 `deleteCourse`（先清 FTS5 再级联）；
  - `scripts/verify_bili.py --max-parts N` 多 P 批量断点续传、`BenchCompare` 回归对比器；
  - 前端 `ExamOverviewView`（多科倒计时总览、全科错题清单、删除课程）与 `QaView` 跨科检索 + 历史记录回显。
- **验收**：`npm run build` 与 `mvn test`（31/31）全绿。

### Phase 5：视觉补盲与架构扩展（⏳ 下一步）
- **交付物**：480p 稳定帧去抖 + pHash 去重 + OCR/VLM 板书公式提取；多课程评测样本扩充；PostgreSQL (`pgvector`) 可选 `StudyRepository` 实现。

---

## Git Commit 节奏与规范
1. **原子小步提交**：每完成一个可编译通过测试的模块、Bug 修复或 Spec/文档里程碑即提交，不攒巨型提交。
2. **Conventional Commits 格式**：`feat(scope): ...`、`fix(scope): ...`、`docs(scope): ...`、`refactor(scope): ...`、`test(scope): ...`。
3. **提交前双检**：确认 `mvn test` 通过，且 `git status` 不包含 `*cookies*.txt`、`.env`、`data/`、`target/` 等忽略文件。
