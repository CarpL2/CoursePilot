package com.bilistudy.eval;

import com.bilistudy.agent.ContextAssembler;
import com.bilistudy.model.SearchHit;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.runtime.CitationValidator;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * BiliStudy 离线评测执行器：计算 Recall@5、术语纠偏增益、时间戳命中率、引用合法率与拒答准确率，
 * 并输出 CSV / Markdown 消融对比报表。
 */
public final class EvalRunner {

    private static final double TIME_TOLERANCE_SEC = 30.0;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public record EvalReport(
            String experimentName,
            int totalSamples,
            double recallAt5,
            double terminologyRecallAt5,
            double timestampAccuracy,
            double citationValidity,
            double refusalAccuracy,
            double avgLatencyMs
    ) {
    }

    private EvalRunner() {
    }

    public static List<EvalSample> loadSamples(Path path) throws IOException {
        return OBJECT_MAPPER.readValue(path.toFile(), new TypeReference<List<EvalSample>>() {
        });
    }

    public static EvalReport evaluate(
            String experimentName,
            List<EvalSample> samples,
            HybridRetrievalService retrievalService,
            HybridRetrievalService.Mode mode
    ) {
        int positiveTotal = 0;
        int recallHit = 0;
        int tsHit = 0;

        int termTotal = 0;
        int termHit = 0;

        int refusalTotal = 0;
        int refusalCorrect = 0;

        int citationChecked = 0;
        int citationValidCount = 0;

        double totalLatencyMs = 0.0;

        for (EvalSample s : samples) {
            HybridRetrievalService.RetrievalResult res = retrievalService.search(s.query(), 5, s.bvid(), mode);
            totalLatencyMs += res.latencyMs();
            List<SearchHit> hits = res.hits();

            if (s.expectRefusal()) {
                refusalTotal++;
                if (hits.isEmpty()) {
                    refusalCorrect++;
                }
                continue;
            }

            positiveTotal++;
            boolean isTerm = "terminology_drift".equals(s.category());
            if (isTerm) {
                termTotal++;
            }

            boolean hitInTop5 = hits.stream().anyMatch(h -> matchesExpectedWindow(h, s));
            if (hitInTop5) {
                recallHit++;
                if (isTerm) {
                    termHit++;
                }
            }
            if (!hits.isEmpty() && matchesExpectedWindow(hits.get(0), s)) {
                tsHit++;
            }

            // 确定性验证 CitationValidator：将 Top-1 证据包装成标准引用回答并校验
            if (!hits.isEmpty()) {
                citationChecked++;
                EvidenceBundle bundle = ContextAssembler.assemble(hits, 6000);
                EvidenceItem first = bundle.items().get(0);
                String simulatedAnswer = "依据课程讲解 [E1]（P" + first.partIndex() + " "
                        + EvidenceItem.formatClock(first.startSec()) + "）";
                CitationValidator.ValidationResult validated = CitationValidator.validate(simulatedAnswer, bundle);
                if (validated.valid() && !validated.citedEvidences().isEmpty()) {
                    citationValidCount++;
                }
            }
        }

        double recallAt5 = rate(recallHit, positiveTotal);
        double termRecall = rate(termHit, termTotal);
        double tsAcc = rate(tsHit, positiveTotal);
        double citValid = citationChecked == 0 ? 1.0 : rate(citationValidCount, citationChecked);
        double refusalAcc = rate(refusalCorrect, refusalTotal);
        double avgLatency = samples.isEmpty() ? 0.0 : round2(totalLatencyMs / samples.size());

        return new EvalReport(
                experimentName,
                samples.size(),
                recallAt5,
                termRecall,
                tsAcc,
                citValid,
                refusalAcc,
                avgLatency
        );
    }

    public static void writeAblationReports(List<EvalReport> reports, Path outputDir) throws IOException {
        Files.createDirectories(outputDir);

        StringBuilder csv = new StringBuilder();
        csv.append("experiment,samples,recall_at_5,terminology_recall_at_5,timestamp_accuracy,citation_validity,refusal_accuracy,avg_latency_ms\n");
        for (EvalReport r : reports) {
            csv.append(String.format(Locale.ROOT,
                    "%s,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%.2f\n",
                    r.experimentName(), r.totalSamples(), r.recallAt5(), r.terminologyRecallAt5(),
                    r.timestampAccuracy(), r.citationValidity(), r.refusalAccuracy(), r.avgLatencyMs()));
        }
        Files.writeString(outputDir.resolve("ablation-latest.csv"), csv.toString(), StandardCharsets.UTF_8);

        StringBuilder md = new StringBuilder();
        md.append("# BiliStudy 离线评测消融对比报告\n\n");
        md.append("| 实验组 | 样本数 | Recall@5 | 术语漂移 Recall@5 | Timestamp Acc | Citation Validity | Refusal Acc | 平均耗时 (ms) |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|---:|\n");
        for (EvalReport r : reports) {
            md.append(String.format(Locale.ROOT,
                    "| %s | %d | %.1f%% | %.1f%% | %.1f%% | %.1f%% | %.1f%% | %.2f |\n",
                    r.experimentName(),
                    r.totalSamples(),
                    r.recallAt5() * 100.0,
                    r.terminologyRecallAt5() * 100.0,
                    r.timestampAccuracy() * 100.0,
                    r.citationValidity() * 100.0,
                    r.refusalAccuracy() * 100.0,
                    r.avgLatencyMs()));
        }
        Files.writeString(outputDir.resolve("ablation-latest.md"), md.toString(), StandardCharsets.UTF_8);
    }

    private static boolean matchesExpectedWindow(SearchHit hit, EvalSample s) {
        if (hit.partIndex() != s.expectedPart()) {
            return false;
        }
        double low = s.expectedStartSec() - TIME_TOLERANCE_SEC;
        double high = s.expectedEndSec() + TIME_TOLERANCE_SEC;
        return hit.endSec() >= low && hit.startSec() <= high;
    }

    private static double rate(int num, int den) {
        if (den <= 0) {
            return 1.0;
        }
        return Math.round(((double) num / den) * 10000.0) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
