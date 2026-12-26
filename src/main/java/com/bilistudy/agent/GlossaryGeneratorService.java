package com.bilistudy.agent;

import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.storage.StudyRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 课程自动术语纠偏表生成与 SQLite 缓存服务。
 * 从课程标题、分 P 标题与考纲文本中提取专业术语，单次调用 LLM 生成常见 ASR 误识别别名表并持久化。
 */
@Service
public class GlossaryGeneratorService {

    private static final String SYSTEM_PROMPT = """
            你是中文视频字幕 ASR 术语纠偏词表生成器。
            根据输入的课程标题、分P标题或考纲关键词，找出其中最容易被中文语音识别听错的专业术语（特别是英文术语、缩写、技术名词），
            仅返回一个 JSON 对象，格式为：
            {"标准术语": ["常见误识别1", "常见误识别2"]}
            例如：{"Vibe Coding": ["web coding", "外部coding"], "Claude Code": ["cloud code"]}
            """;

    private final StudyRepository repository;
    private final LlmClient llmClient;
    private final ObjectMapper objectMapper;

    public GlossaryGeneratorService(StudyRepository repository, LlmClient llmClient, ObjectMapper objectMapper) {
        this.repository = repository;
        this.llmClient = llmClient;
        this.objectMapper = objectMapper;
    }

    public TerminologyPolisher generateAndCache(String bvid, List<String> contextHints) {
        long courseId = repository.findCourseIdByBvid(bvid)
                .orElseGet(() -> repository.upsertCourse(bvid, bvid, 0.0));

        String userPrompt = "请根据以下课程信息生成术语纠偏 JSON：\n" + String.join("\n", contextHints);
        try {
            LlmClient.Response resp = llmClient.chat(LlmClient.Request.json(
                    List.of(LlmClient.Message.system(SYSTEM_PROMPT), LlmClient.Message.user(userPrompt)),
                    0.1,
                    500
            ));
            String json = SyllabusAlignmentService.extractJson(resp.content());
            Map<String, List<String>> parsed = objectMapper.readValue(
                    json, new TypeReference<Map<String, List<String>>>() {
                    }
            );
            String normalizedJson = objectMapper.writeValueAsString(parsed);
            repository.saveCourseGlossary(courseId, normalizedJson);
            return new TerminologyPolisher(parsed);
        } catch (Exception e) {
            // 失败时安全回退已缓存词表或空词表
            return loadCached(courseId);
        }
    }

    public TerminologyPolisher loadCached(long courseId) {
        Optional<String> cached = repository.loadCourseGlossary(courseId);
        if (cached.isEmpty()) {
            return TerminologyPolisher.empty();
        }
        try {
            Map<String, List<String>> parsed = objectMapper.readValue(
                    cached.get(), new TypeReference<Map<String, List<String>>>() {
                    }
            );
            return new TerminologyPolisher(parsed);
        } catch (Exception e) {
            return TerminologyPolisher.empty();
        }
    }
}
