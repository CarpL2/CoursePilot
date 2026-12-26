# CoursePilot · 课航

> **用你自己的考纲、PPT 和真题，把几十小时的课程压缩成精准到秒的学习路径。**  
> Local-first · Java 21 / Spring Boot 3 + SQLite FTS5 + Thin Agent Runtime + Python Ingest · Bring Your Own AI Key

*(注：仓库内部工程包名沿用早期代号 `com.bilistudy` / `bilistudy`。)*

## 为什么做这个项目

期末周或突击一门技术课时，通用网课往往 10–50 小时，而考试/面试按**你自己的考纲、老师 PPT 和往年真题**来考：

- 不知道几十小时课程里哪些章节会考、哪些可以跳过；
- 碰到不会的真题，不知道在合集第几 P、第几分钟讲过同类题型；
- 视频平台自带 AI 总结只看单个视频，不知道你的考纲，也无法跨分 P 对齐或保证时间戳零幻觉。

## 核心架构与能力

- **分层降级摄取（Python Sidecar）**：Java 通过 `ProcessBuilder` 调度 Python 脚本——优先拉取 B 站 AI 字幕（`cookies.txt`），缺失自动降级本地 `faster-whisper`（实测 CPU 4.68x 实时倍速），并支持 Web 端直接上传 `.srt` 字幕。
- **术语纠偏与原始事实不可覆写**：支持手工词表与自动 LLM 术语表生成（SQLite 缓存），`raw_text` 与 `polished_text` 永远分离存储，单集实测修复 39 次 `Vibe Coding` 漂移。
- **父子时间片 + 混合检索（SQLite 单库，接口隔离）**：Child（45s 精准锚点）+ Parent（5min 上下文理解）；FTS5 BM25（中英混合单字+二元分词 + 词法覆盖率门控）+ Float32 向量余弦相似度 **RRF 融合**，Embedding 故障自动降级纯 BM25 并记录 `degraded=true`。存储层通过 `StudyRepository` 端口接口隔离，可平滑切换 PostgreSQL (`pgvector`) / MySQL。
- **自研薄 Agent Runtime + 零幻觉时间戳校验**：不引入 Spring AI / LangChain4j，基于 Java 21 标准 `HttpClient` + `Jackson` 直连 OpenAI-compatible 协议（默认 DeepSeek）；所有回复经 `CitationValidator` 确定性校验 `[E#]` 与 `[pN MM:SS]` 时间戳，越界自动拦截、无证据确定性拒答。
- **考纲/PPT 对齐与砍时长**：基于 `Apache PDFBox` 支持 PDF / Markdown / TXT 考纲导入，逐考点映射 `must_watch` / `optional` / `not_covered` 并计算压缩后学习时长。

## 离线消融评测结果（15 条标注样本，真实 P1 字幕）

| 实验组 | 样本数 | Recall@5 | 术语漂移 Recall@5 | Timestamp Acc | Citation Validity | Refusal Acc | 平均耗时 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| Baseline-1 (Vector Only, No Polish) | 15 | 37.5% | 20.0% | 37.5% | 100.0% | 100.0% | 1.16 |
| Baseline-2 (Hybrid RRF, No Polish) | 15 | 87.5% | 80.0% | 62.5% | 100.0% | 100.0% | 2.22 |
| **MVP-Full (Hybrid RRF + Polish + Validator)** | **15** | **100.0%** | **100.0%** | **75.0%** | **100.0%** | **100.0%** | **1.83** |

详见 [eval/runs/ablation-latest.md](eval/runs/ablation-latest.md) 与 [docs/EVAL.md](docs/EVAL.md)。

## 快速启动（本地 Web 控制台）

环境要求：JDK 21+、Maven 3.9+（无需安装 MySQL / Docker / Elasticsearch）。

```powershell
# 1. 运行全套离线单元测试与消融评测（无需 API Key）
mvn test

# 2. 启动本地 Web 服务（配置 DeepSeek API Key）
$env:DEEPSEEK_API_KEY="sk-your-deepseek-key"
mvn spring-boot:run
```

启动后浏览器打开 **http://localhost:8080** 即可体验字幕导入、以题定位到秒、PDF/Markdown 考纲导入与砍时长对齐。

## 文档导航

- [全局路线图（ROADMAP）](docs/ROADMAP.md)
- [当前进度交接单（STATE）](docs/STATE.md)
- [产品需求与不变量（PRD）](docs/PRD.md)
- [系统架构与数据流（ARCHITECTURE）](docs/ARCHITECTURE.md)
- [离线评估方案（EVAL）](docs/EVAL.md)
- [ADR 0001：本地 SQLite、字幕降级与薄 Runtime](docs/adr/0001-local-sqlite-and-subtitle-fallback.md)
- [ADR 0002：Spring Boot 3 主服务 + Python 摄取脚本](docs/adr/0002-java-spring-boot-with-python-ingest.md)
