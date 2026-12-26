# BiliStudy 离线评测消融对比报告

| 实验组 | 样本数 | Recall@5 | 术语漂移 Recall@5 | Timestamp Acc | Citation Validity | Refusal Acc | 平均耗时 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| Baseline-1 (Vector Only, No Polish) | 15 | 37.5% | 20.0% | 37.5% | 100.0% | 100.0% | 1.97 |
| Baseline-2 (Hybrid RRF, No Polish) | 15 | 87.5% | 80.0% | 62.5% | 100.0% | 100.0% | 2.04 |
| MVP-Full (Hybrid RRF + Polish + Validator) | 15 | 100.0% | 100.0% | 75.0% | 100.0% | 100.0% | 1.97 |
