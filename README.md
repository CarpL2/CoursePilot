# BiliStudy · 期末/课程 B 站学习 Agent

> **用你自己的考纲、PPT 和真题，把几十小时的 B 站课程压缩成精准到秒的学习路径。**  
> Local-first · Python + SQLite · Bring Your Own AI Key

## 为什么做这个项目

期末周或突击一门技术课时，B 站速成课往往是“通用版”，而考试/面试按**你自己的考纲、老师 PPT 和往年真题**来考：

- 不知道几十小时课程里哪些章节会考、哪些可以跳过；
- 碰到不会的真题，不知道在合集第几 P、第几分钟讲过同类题型；
- B 站自带的 AI 总结只看单个视频，不知道你的考纲，也无法跨分 P/跨视频对齐。

## 核心能力（规划）

- **考纲/PPT 对齐与砍时长**：输入考纲或 PPT，将多 P 课程按考点切分，标出必看时间段与可跳过内容。
- **以题定位到秒**：输入一道真题或疑问，混合检索定位到精确视频分 P 与时间戳，点击直达对应秒数。
- **分层降级的数据摄取**：优先拉取 B 站 AI 字幕，缺失时自动降级到本地 `faster-whisper` 转写，并结合标题/考纲/课件术语表做专有名词纠偏。
- **视觉补盲（V2）**：针对公式与板书场景，通过 480p 翻页抽帧 + 稳定帧去抖 + pHash 去重 + OCR/VLM 补全字幕盲区。
- **确定性边界与评估**：所有时间戳引用经确定性校验防幻觉；配套离线评估集与基线回归记录。

## 文档导航

- [产品需求与设计原则（PRD）](docs/PRD.md)
- [系统架构与数据流（ARCHITECTURE）](docs/ARCHITECTURE.md)
- [离线评估方案（EVAL）](docs/EVAL.md)
- [ADR 0001：本地 SQLite、字幕降级与薄 Runtime 决策](docs/adr/0001-local-sqlite-and-subtitle-fallback.md)

## 当前进展

- [x] **Step 0 数据验证**：完成 `yt-dlp` 42 集多 P 元数据拉取、`cookies.txt` 秒拉 B 站 AI 字幕、无字幕降级本地 `faster-whisper`（CPU 4.68x 实时倍速）以及 480p `ffmpeg` 翻页抽帧验证。
- [ ] **Phase 1（MVP 数据与索引层）**：SQLite 存储、SRT 解析、术语纠偏、父子时间片与混合检索。
- [ ] **Phase 2（MVP Agent 与考点对齐）**：薄 Agent Runtime、考点对齐、以题定位、确定性引用校验。
- [ ] **Phase 3（评估与测试）**：15 条离线评估样本、基线跑分与单元测试覆盖。
- [ ] **Phase 4（视觉补盲与交互）**：稳定帧去重抽帧 + 公式/板书解析 + 轻量 Web 界面。

## 快速运行 Step 0 验证脚本

```bash
# 拉取元数据与 AI 字幕（需本地准备 B 站 cookies.txt，已在 .gitignore 中忽略）
.venv\Scripts\python.exe scripts\verify_bili.py "https://www.bilibili.com/video/BV1vcSczNEGb/" --cookies cookies.txt

# 无字幕时本地 Whisper 转写验证
d:\last-interview\.tools\interview-asr\Scripts\python.exe scripts\transcribe_local.py data\verify_BV1vcSczNEGb\audio_3min.m4a
```
