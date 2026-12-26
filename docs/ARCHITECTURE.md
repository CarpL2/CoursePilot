# BiliStudy 系统架构设计

## 1. 整体架构概览

项目采用**本地优先（Local-first）+ 薄 Agent Runtime + SQLite 单库**架构，不依赖重型 Agent 框架（如 LangChain）和多中间件（MySQL/MongoDB/ES），保证单机秒级启动、全链路可观测、易于测试与复现。

```mermaid
flowchart TD
    subgraph Ingest["1. 数据摄取层 (Ingest Pipeline)"]
        URL["B站课程链接 / 多P合集"] --> META["yt-dlp 元数据抽取<br/>(标题 / 分P / 时长)"]
        META --> FILTER["元数据初筛 (按需索引)"]
        FILTER --> SUB{"AI字幕存在?<br/>(cookies.txt)"}
        SUB -->|是| SRT["拉取 .srt 字幕"]
        SUB -->|否| ASR["下载纯音频 + faster-whisper<br/>(自动降级)"]
        SRT --> POLISH["术语表纠偏<br/>(标题 + 考纲 + 课件词表)"]
        ASR --> POLISH
        DOC["老师考纲 / PPT / 真题"] --> PARSE["文档解析 -> 考点清单"]
    end

    subgraph Storage["2. 本地存储与索引层 (SQLite)"]
        POLISH --> CHUNK["父子时间片切分<br/>Parent: 5-10min 章节<br/>Child: 30-60s 检索片"]
        CHUNK --> DB[("SQLite 单库<br/>chunks / FTS5 / embeddings<br/>syllabus / alignments / traces")]
        PARSE --> DB
    end

    subgraph Engine["3. 检索与 Agent 层"]
        Q["用户提问 / 真题 / 考纲对齐请求"] --> ROUTE["Intent & Context Planner<br/>(失败回退确定性默认策略)"]
        ROUTE --> HYB["Hybrid Retrieval<br/>FTS5 BM25 + Vector -> RRF 融合"]
        DB --> HYB
        HYB --> EXP["Small-to-Big 扩展回 Parent<br/>+ Token 预算裁剪"]
        EXP --> LLM["薄 Agent Runtime<br/>(OpenAI-Compatible HTTP)"]
        LLM --> VAL["CitationValidator 确定性校验<br/>(拦截越界/编造时间戳)"]
        VAL --> OUT["带精确跳转链接的结果<br/>(?p=N&t=S)"]
        VAL --> TRACE["写入 agent_traces"]
    end
```

## 2. 核心模块设计

### 2.1 数据摄取与分层降级（Ingest）
- **元数据层**：`yt-dlp --dump-single-json` 一次性获取合集全部 `entries`（分 P 标题、时长、`id`），用于展示目录与按需筛选。
- **字幕主链路**：传入本地导出的 `cookies.txt`，通过 `yt-dlp --skip-download --write-auto-subs` 秒级拉取 B 站 AI 字幕（`.srt`）。
- **ASR 自动降级**：若目标分 P 无外挂字幕，自动执行 `yt-dlp -f bestaudio` 下载纯音频，调用本地 `faster-whisper-small (int8, vad_filter=True)` 生成同结构的带时间戳片段（实测 CPU 约 4.68x 实时倍速）。
- **术语表纠偏（Terminology Polish）**：
  - 痛点来源：Step 0 实测中，B 站 AI 字幕将 `Vibe Coding` 误识为 `web coding` / `外部coding`，本地 Whisper 误识为 `外部扣顶`。
  - 解法：从视频标题、分 P 标题、导入的考纲/PPT（以及 V2 关键帧 OCR）中抽取高频专业术语构建课程词表，对原始字幕做轻量纠偏，同时**保留 `raw_text` 与 `polished_text` 两列**，时间戳保持不变。

### 2.2 分层上下文漏斗与父子时间片（Parent-Child）
面对 10–50 小时（百万字级）的课程，绝不将全文塞入上下文，采用四层漏斗：
1. **L0 元数据初筛**：先按分 P 标题与时长过滤明显无关分 P。
2. **L1 检索单元（Child Chunk，30–60 秒）**：粒度小、时间锚点精准，同时写入 `FTS5` 词法索引与向量表。
3. **L2 理解单元（Parent Chunk，5–10 分钟或语义章节）**：命中 Child 后向上扩展回 Parent，附带章节摘要，解决单句缺上下文的问题。
4. **L3 预算组装（Context Assembler）**：按固定 Token 预算（如 6k–12k tokens）去重合并相邻时间段，打上统一证据编号 `[E1] (p3 14:20-15:10)`。

### 2.3 混合检索（Hybrid Retrieval）
- **词法路**：SQLite `FTS5`（中文分字/n-gram 分词 + BM25 打分），确保精确命中定理名、缩写、函数名（如 `MVCC`、`SDD`、`RRF`）。
- **语义路**：对 Child Chunk 生成 Embedding（Float32 BLOB 存 SQLite，单门课几千条片段在内存中做矩阵余弦相似度仅需毫秒级）。
- **融合与降级**：两路 Top-K 通过 **RRF（Reciprocal Rank Fusion）** 融合；若 Embedding API 不可用，自动降级为纯 BM25，并在 Trace 中标记 `degraded=true`。

### 2.4 视觉补盲流水线（V2 规划）
针对公式、代码、板书密集的视频分 P，按需触发：
1. 下载 `height<=480` 低清流；
2. `ffmpeg` 场景突变初筛（`select='gt(scene,0.25)'`）；
3. **稳定帧去抖**：突变后等待 1–2 秒画面稳定再取帧，过滤类似“误点开始菜单”的瞬时遮挡帧；
4. **pHash 感知哈希去重**：过滤鼠标划词、小幅滚动导致的重复页；
5. 提取页面标题/公式/代码文本，按时间戳挂接到对应的 Child/Parent Chunk。

### 2.5 薄 Agent Runtime 与确定性边界
- **不引入 LangChain**：手写约 200 行薄封装 `LLMClient` + `AgentExecutor`，直接调用 OpenAI-compatible HTTP API（兼容 DeepSeek / Qwen / OpenAI），统一管理：
  - 超时控制与单次任务最大调用次数预算（`max_calls` / `max_wall_time`）；
  - JSON 结构化输出校验与有限次重试；
  - 错误归一化（超时、限流、输出截断）。
- **确定性引用校验器（`CitationValidator`）**：
  - 用正则解析模型回复中的所有 `[E1]` / `[pN MM:SS]` 引用；
  - 校验引用编号是否存在于本次组装的 `EvidenceBundle` 中，时间戳是否落在该证据的 `[start_sec, end_sec]` 内；
  - 若校验失败，剔除非法引用或触发确定性兜底提示，绝不把编造的时间戳展示给用户。

## 3. SQLite 核心表结构（初稿）

| 表名 | 用途 | 关键字段 |
|---|---|---|
| `courses` | 课程合集 | `id`, `bvid`, `title`, `total_duration`, `created_at` |
| `videos` | 分 P 信息与处理状态 | `id`, `course_id`, `part_index`, `title`, `duration`, `sub_source` (`bili_ai`/`whisper`), `status` |
| `chunks` | 父子时间片（单表） | `id`, `video_id`, `role` (`parent`/`child`), `parent_id`, `start_sec`, `end_sec`, `raw_text`, `polished_text` |
| `chunks_fts` | FTS5 词法索引（仅 child） | `chunk_id`, `tokenized_text` |
| `chunk_embeddings` | 向量存储（仅 child） | `chunk_id`, `model`, `dim`, `vector_blob` |
| `syllabus_items` | 导入的考纲/PPT 考点 | `id`, `course_id`, `source_file`, `page_ref`, `topic`, `detail` |
| `alignments` | 考点 ↔ 视频片段映射 | `id`, `syllabus_item_id`, `chunk_id`, `relevance`, `verdict` (`must_watch`/`optional`/`skip`) |
| `agent_traces` | 全链路可观测日志 | `id`, `task_type`, `query`, `retrieved_ids`, `degraded`, `citation_valid`, `latency_ms`, `tokens_in`, `tokens_out` |

## 4. 代码目录规划

```text
bili-study-agent/
├── docs/
│   ├── PRD.md
│   ├── ARCHITECTURE.md
│   ├── EVAL.md
│   └── adr/
├── scripts/
│   ├── verify_bili.py          # Step 0 数据验证脚本（已完成）
│   └── transcribe_local.py     # 本地 Whisper 降级脚本（已完成）
├── src/bilistudy/
│   ├── ingest/                 # 元数据、字幕、ASR降级、术语纠偏、考纲解析
│   ├── storage/                # SQLite Schema、FTS5、向量检索
│   ├── retrieval/              # Hybrid RAG、RRF、Small-to-Big、预算组装
│   ├── runtime/                # 薄 LLMClient、预算/超时、CitationValidator、Trace
│   ├── workflows/              # 考点对齐、以题定位问答
│   └── cli.py                  # MVP 命令行入口
├── eval/
│   ├── samples/                # 15 条手工标注评测样本
│   ├── runner.py               # 批量跑分与基线对比
│   └── runs/                   # 历次基线 CSV/JSON
└── tests/                      # 单元测试与确定性边界回归测试
```
