# Spec: Phase 1 — 本地存储、字幕解析、术语纠偏与父子时间片检索

## 目标
在不依赖任何外部 LLM API Key 的前提下，打通单门多 P 课程的本地入库与精确到秒的词法检索闭环，并用真实 B 站 P1 字幕验证术语纠偏带来的检索增益。

## 范围与模块
1. **`src/bilistudy/ingest/srt_parser.py`**
   - 解析标准 `.srt` 字幕与本地 Whisper `.json` 转写，输出统一的 `SubtitleSegment(start_sec, end_sec, text)` 列表。
2. **`src/bilistudy/ingest/polish.py`**
   - 基于确定性术语映射规则（支持从课程标题/用户词表生成别名映射，如 `web coding`、`外部coding`、`外部扣顶` -> `Vibe Coding`）生成 `polished_text`，**保留原始 `raw_text` 不变**。
3. **`src/bilistudy/ingest/chunker.py`**
   - 将细粒度字幕合并为两层结构：
     - **Child Chunk**：默认 45 秒窗口（可配置），附带精确 `start_sec` / `end_sec`，作为检索单元；
     - **Parent Chunk**：默认 300 秒（5 分钟）窗口，聚合其下 Child 文本，作为上下文理解单元。
4. **`src/bilistudy/storage/db.py`**
   - SQLite Schema 初始化（`courses`, `videos`, `chunks`, `chunks_fts`, `agent_traces`）。
   - 支持重复导入同一分 P 时的幂等覆盖（先清理旧 chunks 再写入）。
   - 提供中文友好的 FTS5 分词器（英文单词保留完整词元，中文按单字 + 二元切分，确保 `BM25` 同时支持中文概念和英文缩写）。
5. **`src/bilistudy/retrieval/search.py`**
   - 基于 `chunks_fts` 的 BM25 Top-K 检索；
   - Small-to-Big：命中 Child 后关联其所属 Parent 文本与精确 B 站跳转链接 `https://www.bilibili.com/video/{bvid}?p={part_index}&t={int(start_sec)}`。
6. **`src/bilistudy/cli.py`**
   - `ingest-srt`：导入一个分 P 的 SRT 字幕并建索引；
   - `search`：输入查询词，输出 Top-K 命中结果、时间戳跳转链接及所属父章节预览。

## 验收标准
- `pytest` 覆盖：SRT 解析、术语纠偏（含原始文本保留）、父子时间片归属关系、FTS5 中英混合检索、幂等重导。
- 实测 P1 字幕：开启术语纠偏后，查询 `Vibe Coding SDD` 能稳定命中 `00:25-00:35` 附近片段并生成正确跳转 URL；对比未纠偏前无法命中 `Vibe Coding`。
