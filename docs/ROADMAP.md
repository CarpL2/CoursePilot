# CoursePilot（原 BiliStudy）全局路线图（ROADMAP）

> 定位：本地优先（Local-first）的多课程期末备考与 B 站长视频学习工作台。  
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
| **Phase 5A** | 实战闭环打通 | 全链路接通 Hybrid 检索、真实分 P 标题/自动术语表/Whisper 降级、并发考纲对齐（概念+例题多段）、按需前置追溯、多轮追问、`start.bat` | ✅ 已完成 |
| **Phase 5B** | 真实长课实战与多课评测 | 20~40 集真实大学课程全链路实战 + 第 2 门课离线评测集与 `BenchCompare` 报告 + 视觉补盲（可选） | ⏳ 下一步 |

---

## 各阶段详细交付物与验收标准

### Phase 0–4.5（✅ 已全部完成）
- 详见各阶段 Spec 文档与 `docs/STATE.md`。

### Phase 5A：实战闭环打通（✅ 已完成）
- **交付物**：
  - `StudyIndexService` / `StudyQaService` / `SyllabusAlignmentService` / `QuizAndMemoryService` 全链路接入 `HybridRetrievalService`（入库自动向量化，无 Key 静默降级）；
  - `AsyncIngestService` 解析 `metadata.json` 回填真实分 P 标题 + 自动生成课程专属术语表 + 无 AI 字幕自动降级本地 Whisper；
  - `SyllabusAlignmentService` 4 并发对齐提速 + `concept`/`example` 多片段输出与存储 + `POST /api/prereq/trace` 按需前置概念追溯（`part < current` 校验，课内跳秒 / 课外纯文字速补）；
  - `StudyQaService` 多轮指代追问改写与历史上下文注入；前端 `SyllabusView` 概念/例题多标签与内联前置抽屉；`start.bat` 与 `.env.example`。
- **验收**：`npm run build`、Python `py_compile` 与 `mvn test`（34/34）全绿。

### Phase 5B：真实长课实战、多课评测与视觉补盲（⏳ 下一步）
- **交付物**：真实 20~40 集课程实战跑通、第 2 门课评测样本集与回归对比报告；按需接入 480p 稳定帧去抖 + pHash 去重 + OCR/VLM 板书公式补盲。

---

## Git Commit 节奏与规范
1. **原子小步提交**：每完成一个可编译通过测试的模块、Bug 修复或 Spec/文档里程碑即提交，不攒巨型提交。
2. **Conventional Commits 格式**：`feat(scope): ...`、`fix(scope): ...`、`docs(scope): ...`、`refactor(scope): ...`、`test(scope): ...`。
3. **提交前双检**：确认 `mvn test` 通过，且 `git status` 不包含 `*cookies*.txt`、`.env`、`data/`、`target/` 等忽略文件。
