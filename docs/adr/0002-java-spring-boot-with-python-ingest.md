# ADR 0002：采用 Spring Boot 3（Java）+ 自研薄 Agent Runtime + Python 摄取脚本

- **日期**：2026-12-26
- **状态**：已采纳

## 背景

在 Phase 1 用 Python 快速验证了字幕解析、术语纠偏与 SQLite FTS5 混合检索雏形后，结合工程生态与个人技术栈定位，正式确定项目主体的技术栈选型。

## 决策

1. **主服务与 Agent 编排使用 Java（Spring Boot 3）**
   - 负责 Web API、SSE 流式输出、SQLite 存储与检索、异步任务编排、考纲对齐与 Agent 执行引擎。
   - 充分发挥 Java 在服务端工程化、并发控制、类型安全与单元测试上的优势。
2. **不引入 Spring AI / LangChain4j，自研薄 Agent Runtime**
   - 直接基于 Java 标准 `HttpClient` + `Jackson` 对接 OpenAI-compatible 协议（兼容 DeepSeek / Qwen / OpenAI 等）。
   - 核心封装约 200–300 行，换取对超时、Token 预算、SSE 流式解析、Tool Calling 循环、确定性时间戳校验（`CitationValidator`）与 Trace 落表的 100% 透明控制。
3. **音视频与字幕摄取保留 Python 轻量脚本（Sidecar / CLI）**
   - `scripts/verify_bili.py`（`yt-dlp` + `ffmpeg`）与 `scripts/transcribe_local.py`（`faster-whisper`）天然属于 Python 多媒体生态。
   - Java 主服务通过 `ProcessBuilder` 异步调度 Python 脚本，仅通过标准 JSON / SRT 文件交换数据，避免重复造轮子。

## 演进说明

Phase 1 已验证的 Python 原型（`src/bilistudy/` 与 `tests/test_phase1.py`）作为参考实现与算法基线保留，待 Java 版本完全覆盖并测试通过后再归档或移除。
