package com.bilistudy.agent;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.model.SearchHit;
import com.bilistudy.runtime.CitationValidator;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.storage.StudyRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 以题定位到秒（跨分 P 问答）Agent 工作流。
 * 全链路：BM25/混合检索 → Small-to-Big 预算组装 → 薄 LlmClient 生成 → CitationValidator 确定性校验 → Trace 落表。
 */
@Service
public class StudyQaService {

    private static final String REFUSAL_NO_EVIDENCE =
            "未在已索引的课程字幕中找到与该问题直接相关的讲解片段，为避免编造时间戳，暂时无法给出课程定位回答。";

    private static final String SYSTEM_PROMPT = """
            你是 BiliStudy 课程学习助手。请严格遵循以下规则回答用户问题：
            1. 只能依据下方提供的课程证据 [E1]..[En] 作答，严禁引入课程中未提及的时间点或编造出处。
            2. 每个核心结论后必须标注对应的证据编号，例如 [E1] 或 [E2]。
            3. 如果提供的证据不足以回答该问题，请明确说明“当前课程证据不足”，不要猜测或硬凑。
            4. 回答要简洁、结构化，突出考点与做题要点。
            """;

    private final StudyRepository repository;
    private final LlmClient llmClient;
    private final LlmProperties llmProperties;

    public StudyQaService(StudyRepository repository, LlmClient llmClient, LlmProperties llmProperties) {
        this.repository = repository;
        this.llmClient = llmClient;
        this.llmProperties = llmProperties;
    }

    public record QaResponse(
            String query,
            String answer,
            boolean refused,
            boolean degraded,
            boolean citationValid,
            List<EvidenceItem> citations,
            List<String> invalidCitations,
            int tokensIn,
            int tokensOut,
            double latencyMs
    ) {
    }

    public QaResponse answer(String query, String bvid, int topK) {
        long t0 = System.nanoTime();
        int k = topK <= 0 ? 5 : topK;
        List<SearchHit> hits = repository.searchBm25(query, k, bvid);

        if (hits.isEmpty()) {
            double latencyMs = elapsedMs(t0);
            repository.logTrace("qa_refusal", query, List.of(), false, true, latencyMs, 0, 0);
            return new QaResponse(query, REFUSAL_NO_EVIDENCE, true, false, true, List.of(), List.of(), 0, 0, latencyMs);
        }

        EvidenceBundle bundle = ContextAssembler.assemble(hits, llmProperties.maxContextChars());
        List<Long> retrievedIds = bundle.items().stream().map(EvidenceItem::chunkId).toList();

        String userPrompt = "用户问题/真题：\n" + query + "\n\n可用课程证据：\n" + bundle.toPromptContext();
        LlmClient.Request req = LlmClient.Request.text(
                List.of(LlmClient.Message.system(SYSTEM_PROMPT), LlmClient.Message.user(userPrompt)),
                0.2,
                800
        );

        try {
            LlmClient.Response llmResp = llmClient.chat(req);
            CitationValidator.ValidationResult validated = CitationValidator.validate(llmResp.content(), bundle);

            String finalAnswer = validated.sanitizedAnswer();
            boolean refused = finalAnswer.contains("证据不足") || finalAnswer.contains("无法回答");
            List<EvidenceItem> effectiveCitations = refused ? List.of() : validated.citedEvidences();
            double latencyMs = elapsedMs(t0);

            repository.logTrace(
                    "qa_answer",
                    query,
                    retrievedIds,
                    false,
                    validated.valid(),
                    latencyMs,
                    llmResp.tokensIn(),
                    llmResp.tokensOut()
            );

            return new QaResponse(
                    query,
                    finalAnswer,
                    refused,
                    false,
                    validated.valid(),
                    effectiveCitations,
                    validated.invalidCitations(),
                    llmResp.tokensIn(),
                    llmResp.tokensOut(),
                    latencyMs
            );
        } catch (LlmClient.LlmException e) {
            // 可靠性不押在 LLM 上：模型不可用时确定性降级，直接返回检索命中的精确跳转片段
            StringBuilder fallback = new StringBuilder("模型服务暂不可用（已自动降级为确定性检索定位）：\n");
            for (EvidenceItem item : bundle.items()) {
                fallback.append("- [").append(item.id()).append("] ")
                        .append(item.formatRange()).append("：")
                        .append(snippet(item.childText(), 90))
                        .append("\n");
            }
            double latencyMs = elapsedMs(t0);
            repository.logTrace("qa_degraded", query, retrievedIds, true, true, latencyMs, 0, 0);

            return new QaResponse(
                    query,
                    fallback.toString().trim(),
                    false,
                    true,
                    true,
                    bundle.items(),
                    List.of(),
                    0,
                    0,
                    latencyMs
            );
        }
    }

    private static double elapsedMs(long startNanos) {
        return Math.round(((System.nanoTime() - startNanos) / 1_000_000.0) * 100.0) / 100.0;
    }

    private static String snippet(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }
}
