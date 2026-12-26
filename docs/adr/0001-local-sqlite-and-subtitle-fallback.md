# ADR 0001：本地 SQLite、字幕分层降级与薄 Agent Runtime 决策

- **日期**：2026-12-26
- **状态**：已采纳（基于 Step 0 实测结果）

## 背景

在启动 BiliStudy MVP 前，我们通过 `scripts/verify_bili.py` 和 `scripts/transcribe_local.py` 对一个真实的 42 集（580 分钟）B 站多 P 课程合集做了端到端数据验证，据此确定了以下三项基础架构决策。

## 决策 1：采用 SQLite 单库（含 FTS5 + 向量 BLOB），而非 MySQL + Elasticsearch

- **理由**：
  1. 本项目定位为本地优先工具，单门课程 10–50 小时对应的子时间片仅约 1,000–5,000 条，SQLite `FTS5` + 内存矩阵余弦相似度可在毫秒级完成混合检索；
  2. 零外部中间件依赖，Clone 仓库后无需启动 Docker/ES/MySQL 即可运行全套单元测试与离线评测；
  3. 降低运维复杂度，把精力集中在上下文工程、对齐准确率与评估体系上。
- **代价与后续演进**：不适用于多租户高并发云端检索；若未来扩展为多人在线服务，可通过 `storage` 接口层平滑替换回 PostgreSQL (`pgvector`) 或 Elasticsearch。

## 决策 2：字幕获取采用 `cookies.txt` 优先 + 本地 `faster-whisper` 自动降级，放弃 `--cookies-from-browser`

- **实测事实**：
  1. Windows 上新版 Edge/Chrome 启用了 App-Bound 加密，实测 `yt-dlp --cookies-from-browser edge` 即使完全关闭浏览器仍报错 `Failed to decrypt with DPAPI`（`yt-dlp #10927`）；
  2. 使用本地导出的 `cookies.txt` 可在数秒内拉取完整 12 分钟的 B 站 AI 字幕（`.ai-zh.srt`），中文通用词准确率明显优于本地小模型；
  3. 无字幕场景下，下载纯音频（3 分钟仅 2.47 MB）并用本地 `faster-whisper-small (int8)` 转写实测达 **4.68x 实时倍速**，完全可作为离线兜底；
  4. 无论 B 站 AI 字幕还是本地 Whisper，对中英混杂专有名词（如 `Vibe Coding`）均存在识别漂移，因此架构中必须引入基于标题/考纲词表的**术语纠偏层**。

## 决策 3：手写薄 Agent Runtime，不引入 LangChain

- **理由**：
  1. 项目核心诉求是可控的预算控制、确定性引用校验、降级兜底与细粒度 Trace；
  2. 重型框架会隐藏 Prompt 拼接与异常细节，增加排查成本；
  3. 手写 OpenAI-compatible 薄客户端约 200 行代码即可覆盖所有需求，且无框架版本绑定风险。
