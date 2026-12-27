package com.bilistudy.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 离线评测回归对比器（对标 BenchCompare）：
 * 对比两次评测报告（baseline vs candidate）的各实验组指标 Δ 变化，并确定性检测质量退步。
 */
public final class BenchCompare {

    private static final double REGRESSION_EPSILON = -0.0001;

    public record ComparisonRow(
            String experimentName,
            double deltaRecallAt5,
            double deltaTerminologyRecallAt5,
            double deltaTimestampAccuracy,
            double deltaCitationValidity,
            double deltaRefusalAccuracy,
            double deltaLatencyMs,
            boolean regressed,
            List<String> regressionReasons
    ) {
    }

    public record ComparisonSummary(
            List<ComparisonRow> rows,
            boolean hasAnyRegression
    ) {
    }

    private BenchCompare() {
    }

    public static List<EvalRunner.EvalReport> readCsv(Path csvPath) throws IOException {
        List<String> lines = Files.readAllLines(csvPath, StandardCharsets.UTF_8);
        List<EvalRunner.EvalReport> reports = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split(",");
            if (cols.length < 8) {
                continue;
            }
            reports.add(new EvalRunner.EvalReport(
                    cols[0].trim(),
                    Integer.parseInt(cols[1].trim()),
                    Double.parseDouble(cols[2].trim()),
                    Double.parseDouble(cols[3].trim()),
                    Double.parseDouble(cols[4].trim()),
                    Double.parseDouble(cols[5].trim()),
                    Double.parseDouble(cols[6].trim()),
                    Double.parseDouble(cols[7].trim())
            ));
        }
        return reports;
    }

    public static ComparisonSummary compareCsv(Path baselineCsv, Path candidateCsv) throws IOException {
        return compare(readCsv(baselineCsv), readCsv(candidateCsv));
    }

    public static ComparisonSummary compare(
            List<EvalRunner.EvalReport> baseline,
            List<EvalRunner.EvalReport> candidate
    ) {
        Map<String, EvalRunner.EvalReport> baseByExp = new LinkedHashMap<>();
        for (EvalRunner.EvalReport r : baseline) {
            baseByExp.put(r.experimentName(), r);
        }

        List<ComparisonRow> rows = new ArrayList<>();
        boolean anyRegressed = false;

        for (EvalRunner.EvalReport cand : candidate) {
            EvalRunner.EvalReport base = baseByExp.get(cand.experimentName());
            if (base == null) {
                continue;
            }
            double dRecall = round4(cand.recallAt5() - base.recallAt5());
            double dTerm = round4(cand.terminologyRecallAt5() - base.terminologyRecallAt5());
            double dTs = round4(cand.timestampAccuracy() - base.timestampAccuracy());
            double dCit = round4(cand.citationValidity() - base.citationValidity());
            double dRef = round4(cand.refusalAccuracy() - base.refusalAccuracy());
            double dLat = round2(cand.avgLatencyMs() - base.avgLatencyMs());

            List<String> reasons = new ArrayList<>();
            if (dRecall < REGRESSION_EPSILON) {
                reasons.add(String.format(Locale.ROOT, "Recall@5 下降 %.1f%%", dRecall * 100.0));
            }
            if (dTerm < REGRESSION_EPSILON) {
                reasons.add(String.format(Locale.ROOT, "术语 Recall@5 下降 %.1f%%", dTerm * 100.0));
            }
            if (dTs < REGRESSION_EPSILON) {
                reasons.add(String.format(Locale.ROOT, "Timestamp Acc 下降 %.1f%%", dTs * 100.0));
            }
            if (dCit < REGRESSION_EPSILON) {
                reasons.add(String.format(Locale.ROOT, "Citation Validity 下降 %.1f%%", dCit * 100.0));
            }
            if (dRef < REGRESSION_EPSILON) {
                reasons.add(String.format(Locale.ROOT, "Refusal Acc 下降 %.1f%%", dRef * 100.0));
            }

            boolean regressed = !reasons.isEmpty();
            if (regressed) {
                anyRegressed = true;
            }
            rows.add(new ComparisonRow(
                    cand.experimentName(), dRecall, dTerm, dTs, dCit, dRef, dLat, regressed, List.copyOf(reasons)
            ));
        }
        return new ComparisonSummary(List.copyOf(rows), anyRegressed);
    }

    public static String formatMarkdown(ComparisonSummary summary) {
        StringBuilder md = new StringBuilder();
        md.append("# CoursePilot 离线评测回归对比（BenchCompare）\n\n");
        md.append("状态：").append(summary.hasAnyRegression() ? "⚠️ 检测到指标退步" : "✅ 无退步").append("\n\n");
        md.append("| 实验组 | Δ Recall@5 | Δ 术语 Recall@5 | Δ Timestamp | Δ Citation | Δ Refusal | Δ Latency (ms) | 判定 |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|---|\n");
        for (ComparisonRow r : summary.rows()) {
            md.append(String.format(Locale.ROOT,
                    "| %s | %s | %s | %s | %s | %s | %+.2f | %s |\n",
                    r.experimentName(),
                    fmtPctDelta(r.deltaRecallAt5()),
                    fmtPctDelta(r.deltaTerminologyRecallAt5()),
                    fmtPctDelta(r.deltaTimestampAccuracy()),
                    fmtPctDelta(r.deltaCitationValidity()),
                    fmtPctDelta(r.deltaRefusalAccuracy()),
                    r.deltaLatencyMs(),
                    r.regressed() ? "REGRESSED: " + String.join("; ", r.regressionReasons()) : "PASS"
            ));
        }
        return md.toString();
    }

    private static String fmtPctDelta(double d) {
        return String.format(Locale.ROOT, "%+.1f%%", d * 100.0);
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
