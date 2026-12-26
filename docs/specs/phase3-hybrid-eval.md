# Spec: Phase 3 — Embedding 混合检索（RRF + 降级）与多课程离线评测消融

## 目标
把检索层从“纯 BM25”升级为真正的 **Hybrid Retrieval（FTS5 BM25 + 向量语义 + RRF 融合 + 自动降级）**，并落地可复现的 **离线评测器与 3 组消融对比报表**，用量化指标证明每一层设计的正增益。

---

## 模块拆解与原子提交计划

### Milestone 3.1：Embedding 向量存储 + RRF 混合检索 + 自动降级
1. **配置与薄客户端**：
   - `EmbeddingProperties`（`bilistudy.embedding.*`：`baseUrl`、`apiKey`、`model`、`timeoutSec`、`minCosineSimilarity`、`rrfK`）。
   - `EmbeddingClient`（接口）：`embed(List<String> texts)` 返回 `List<float[]>`；提供 `OpenAiCompatibleEmbeddingClient`（Java 21 `HttpClient` + `Jackson`，兼容 DashScope / SiliconFlow / OpenAI / Ollama）与离线确定性 `HashingEmbeddingClient`（用于无外网/无 Key 场景及离线评测的确定性特征向量）。
2. **SQLite 向量持久化（Float32 BLOB）**：
   - `StudyRepository` & `SqliteStudyRepository` 新增 `chunk_embeddings(chunk_id PRIMARY KEY, model, dim, vector_blob)` 表与读写方法；
   - 提供 `FloatVectorCodec`（`float[] <-> byte[]` 零拷贝 ByteBuffer 编解码）与 `cosineSimilarity(float[], float[])`；
   - 单门 20 小时课程约 1,600 条 Child Chunk（~10MB），内存中余弦相似度全量扫仅需毫秒级。
3. **混合检索与降级（`HybridRetrievalService`）**：
   - 词法路：SQLite FTS5 BM25 Top-K；
   - 语义路：查 `chunk_embeddings` 算余弦相似度，过滤低于 `minCosineSimilarity` 的噪音；
   - **RRF（Reciprocal Rank Fusion）**：`score(d) = sum(1.0 / (k + rank))`（默认 `k = 60`）；
   - **故障自动降级**：若 `EmbeddingClient` 未配置或抛异常，自动回退纯 BM25，并在结果与 `agent_traces` 中标记 `degraded = true`；
   - 将 `StudyQaService` 接入 `HybridRetrievalService`，使问答链路同时具备混合检索与降级可观测性。
4. **测试**：`HybridRetrievalTest`（验证 Float32 BLOB 存取、RRF 融合排名提升、语义路召回纯 BM25 漏召回的同义表达、Embedding 故障自动降级纯 BM25 且 `degraded=true`）。

### Milestone 3.2：多课程离线评测器 + 15 条样本 + 3 组消融实验报表
1. **评测样本格式（支持多课程）**：
   - `eval/samples/sdd_p1_samples.json`：基于真实 P1 字幕构造 15 条手工标注样本：
     - **A 类（5 条）**：术语漂移与精确检索（`Vibe Coding`、`SDD`、`规范驱动编程`、`Claude Code`、口语提问）；
     - **B 类（5 条）**：考纲对齐与砍时长（3 条课内重点 `must_watch` + 2 条超纲 `not_covered`）；
     - **C 类（5 条）**：边界与防幻觉拒答（超纲题拒答、诱导错误前提、越界引用拦截、Embedding 故障降级、Token 预算截断不破环 `[E#]` 配对）。
2. **评测执行器（`com.bilistudy.eval`）**：
   - `EvalSample`、`EvalMetrics`、`EvalRunner`：
     - 确定性计算 **Recall@5**（±30s 容差）、**Timestamp Accuracy**、**Citation Validity**（目标 100%）、**Refusal Accuracy**、**Degraded Rate** 与平均耗时；
     - 固定跑 **3 组消融实验**：
       1. `Baseline-1`：纯向量检索 + 无术语纠偏
       2. `Baseline-2`：Hybrid（BM25 + 向量 + RRF）+ 无术语纠偏
       3. `MVP-Full`：Hybrid + 术语纠偏 + 父子时间片 + `CitationValidator`
     - 将对比结果自动落盘为 `eval/runs/ablation-latest.csv` 与 `eval/runs/ablation-latest.md`。
3. **测试**：`Phase3EvalAblationTest`（在真实 P1 字幕上运行完整 3 组消融对比，验证 `MVP-Full` 的 Recall@5 ≥ 80%、Citation Validity = 100%、Refusal Accuracy ≥ 90%，且术语纠偏带来明确正增益）。

---

## 验收标准
- `mvn test` 全部通过（离线可 100% 复现）；
- `eval/runs/ablation-latest.csv` 与 `ablation-latest.md` 自动生成并可直接在简历/面试中引用；
- 每个 Milestone 独立原子提交。
