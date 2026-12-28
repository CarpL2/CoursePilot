package com.bilistudy;

import com.bilistudy.agent.GlossaryGeneratorService;
import com.bilistudy.agent.StudyQaService;
import com.bilistudy.agent.SyllabusAlignmentService;
import com.bilistudy.config.EmbeddingProperties;
import com.bilistudy.config.LlmProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.eval.HashingEmbeddingClient;
import com.bilistudy.ingest.PythonIngestWorker;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.AlignmentRecord;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.runtime.FakeLlmClient;
import com.bilistudy.service.AsyncIngestService;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.SqliteStudyRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Phase5aProductionWiringTest {

    private static LlmProperties testLlmProps() {
        return new LlmProperties("deepseek", "https://api.deepseek.com/v1", "sk-test", "deepseek-chat", 15, 0, 8000);
    }

    @Test
    void testHybridWiringAutoIndexesEmbeddingsAndMultiTurnFollowUp(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("hybrid_qa.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        EmbeddingProperties embedProps = new EmbeddingProperties("http://fake", "sk-embed", "hashing-test", 10, 0.05, 60);

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            HybridRetrievalService hybrid = new HybridRetrievalService(repo, new HashingEmbeddingClient(), embedProps);
            StudyIndexService indexService = new StudyIndexService(repo, studyProps, hybrid);

            indexService.ingestSrtText("BV1OS5A", "操作系统冲刺", 1, "P1 死锁", "bili_ai", """
                    1
                    00:00:10,000 --> 00:00:40,000
                    死锁产生需要互斥、占有且等待、不可剥夺和循环等待四个必要条件。

                    2
                    00:02:00,000 --> 00:02:35,000
                    银行家算法通过安全性检查来避免死锁，解决死锁问题还可以采用破坏循环等待的有序资源分配法。
                    """, TerminologyPolisher.empty(), true);

            // 1. 验证入库自动写入了 chunk_embeddings
            assertThat(repo.loadChildEmbeddings("BV1OS5A")).isNotEmpty();

            FakeLlmClient fakeLlm = new FakeLlmClient();
            StudyQaService qaService = new StudyQaService(repo, fakeLlm, testLlmProps(), hybrid);

            // 2. 第一轮提问：死锁必要条件
            fakeLlm.enqueueText("死锁产生需要互斥、占有且等待、不可剥夺和循环等待四个必要条件 [E1]。");
            StudyQaService.QaResponse r1 = qaService.answer("死锁的四个必要条件是什么？", "BV1OS5A", 3);
            assertThat(r1.refused()).isFalse();
            assertThat(r1.citations()).isNotEmpty();

            // 3. 第二轮追问：使用指代词“那它怎么解决？” -> 自动携带第一轮主题“死锁”展开检索并附带对话历史
            fakeLlm.enqueueText("可以通过银行家算法做安全性检查或有序资源分配法解决死锁 [E1]。");
            StudyQaService.QaResponse r2 = qaService.answer("那它怎么解决？", "BV1OS5A", 3);
            assertThat(r2.refused()).isFalse();
            assertThat(r2.citations()).isNotEmpty();
            String secondPrompt = fakeLlm.getRecordedRequests().get(1).messages().get(1).content();
            assertThat(secondPrompt).contains("最近对话历史").contains("死锁");
        }
    }

    @Test
    void testConceptAndExampleMultiSegmentAlignmentAndPrereqTrace(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("align_prereq.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        EmbeddingProperties embedProps = new EmbeddingProperties("http://fake", "", "bge-m3", 10, 0.2, 60);
        ObjectMapper mapper = new ObjectMapper();

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            HybridRetrievalService hybrid = new HybridRetrievalService(repo, new HashingEmbeddingClient(), embedProps);
            StudyIndexService indexService = new StudyIndexService(repo, studyProps, hybrid);

            // P1: 基础页表定义（前序课程）
            indexService.ingestSrtText("BV1MEM", "操作系统内存管理", 1, "P1 基本分页与页表", "bili_ai", """
                    1
                    00:01:00,000 --> 00:01:40,000
                    页表是操作系统记录逻辑页号与物理块号映射关系的核心数据结构。
                    """, TerminologyPolisher.empty(), true);

            // P2: 多级页表（概念段 + 例题段）
            indexService.ingestSrtText("BV1MEM", "操作系统内存管理", 2, "P2 多级页表与真题", "bili_ai", """
                    1
                    00:00:20,000 --> 00:00:55,000
                    多级页表把顶级页表常驻内存，解决单级页表占用连续内存过大的问题，查询时依赖基础页表与二级索引。

                    2
                    00:03:10,000 --> 00:03:50,000
                    下面我们来看一道期末真题例题，算一遍 32 位系统下二级页表的逻辑地址转换过程。
                    """, TerminologyPolisher.empty(), true);

            FakeLlmClient fakeLlm = new FakeLlmClient();
            SyllabusAlignmentService alignService = new SyllabusAlignmentService(
                    repo, fakeLlm, testLlmProps(), mapper, hybrid, 4
            );
            alignService.importTextSyllabus("BV1MEM", "操作系统内存管理", "os.md", """
                    # 内存管理考纲
                    - 多级页表：掌握多级页表结构与地址转换计算
                    """);

            // LLM 只返回 concept E1，系统应自动补全同考点的例题段 E2（或显式返回 example_evidence_id）
            fakeLlm.enqueueText("""
                    {"verdict":"must_watch","evidence_id":"E1","example_evidence_id":"E2","relevance":0.95,"reason":"包含多级页表原理与例题"}
                    """);

            SyllabusAlignmentService.AlignmentReport report = alignService.alignCourse("BV1MEM");
            assertThat(report.mustWatchCount()).isEqualTo(1);
            SyllabusAlignmentService.AlignedTopicView topicView = report.items().get(0);
            assertThat(topicView.matchedSegments()).hasSize(2);
            assertThat(topicView.matchedSegments().stream().map(SyllabusAlignmentService.AlignedSegment::role))
                    .containsExactlyInAnyOrder(AlignmentRecord.ROLE_CONCEPT, AlignmentRecord.ROLE_EXAMPLE);

            // 验证刷新后从 SQLite 重建也保留 2 个片段（concept + example）
            SyllabusAlignmentService.SyllabusState reloaded = alignService.getCourseSyllabusState("BV1MEM");
            assertThat(reloaded.lastReport()).isNotNull();
            assertThat(reloaded.lastReport().items().get(0).matchedSegments()).hasSize(2);

            // 验证按需前置概念追溯：P2 中引用了“页表”（P1讲过 -> in_course）和“补码”（全课未讲 -> external，绝无虚假证据）
            long p2ChunkId = topicView.matchedSegments().stream()
                    .filter(s -> s.evidence().partIndex() == 2)
                    .findFirst().orElseThrow().evidence().chunkId();

            fakeLlm.enqueueText("""
                    {
                      "prerequisites": [
                        {"term": "页表", "brief_explanation": "逻辑页到物理块的映射表"},
                        {"term": "补码", "brief_explanation": "计算机表示有符号整数的编码方式"}
                      ]
                    }
                    """);
            SyllabusAlignmentService.PrereqTraceResult trace = alignService.tracePrerequisites("BV1MEM", p2ChunkId);
            assertThat(trace.currentPartIndex()).isEqualTo(2);
            assertThat(trace.prerequisites()).hasSize(2);

            SyllabusAlignmentService.PrereqItem inCourse = trace.prerequisites().get(0);
            assertThat(inCourse.term()).isEqualTo("页表");
            assertThat(inCourse.sourceType()).isEqualTo("in_course");
            assertThat(inCourse.evidence()).isNotNull();
            assertThat(inCourse.evidence().partIndex()).isEqualTo(1);

            SyllabusAlignmentService.PrereqItem external = trace.prerequisites().get(1);
            assertThat(external.term()).isEqualTo("补码");
            assertThat(external.sourceType()).isEqualTo("external");
            assertThat(external.evidence()).isNull();
        }
    }

    @Test
    void testAsyncIngestMetadataTitlesAutoGlossaryAndWhisperFallback(@TempDir Path tempDir) throws Exception {
        Path dbPath = tempDir.resolve("auto_ingest.db");
        Path outDir = tempDir.resolve("verify_BV1WHISP1234");
        Path subsDir = outDir.resolve("subs");
        Files.createDirectories(subsDir);

        // 模拟 verify_bili.py 产出的 metadata.json（含真实分 P 标题）
        Files.writeString(outDir.resolve("metadata.json"), """
                {
                  "title": "计算机网络精讲",
                  "entries": [
                    {"title": "第1讲 TCP 三次握手与拥塞控制"}
                  ]
                }
                """, StandardCharsets.UTF_8);

        // 模拟 B 站无 AI 字幕 -> 自动降级调用 Whisper Fallback 写出 .whisper.json
        PythonIngestWorker workerWithWhisperFallback = new PythonIngestWorker() {
            @Override
            public WorkerResult fetchBilibiliMetadataAndSubs(String url, Path cookiesPath, Path dir, Duration timeout) {
                return new WorkerResult(0, "no ai subs", false);
            }

            @Override
            public WorkerResult transcribeWithWhisperFallback(String url, Path cookiesPath, Path dir, Duration timeout) {
                try {
                    Files.writeString(subsDir.resolve("BV1WHISP1234_p1.whisper.json"), """
                            {
                              "segments": [
                                {"start": 5.0, "end": 30.0, "text": "本节讲解提西皮三次握手建立连接的过程"}
                              ]
                            }
                            """, StandardCharsets.UTF_8);
                    return new WorkerResult(0, "whisper ok", false);
                } catch (Exception e) {
                    return new WorkerResult(1, e.getMessage(), false);
                }
            }
        };

        FakeLlmClient fakeLlm = new FakeLlmClient();
        fakeLlm.enqueueText("{\"TCP\": [\"提西皮\"]}");
        ObjectMapper mapper = new ObjectMapper();

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService indexService = new StudyIndexService(repo, new StudyProperties(dbPath.toString(), 45.0, 300.0, ""));
            GlossaryGeneratorService glossaryService = new GlossaryGeneratorService(repo, fakeLlm, mapper);
            AsyncIngestService asyncService = new AsyncIngestService(
                    workerWithWhisperFallback, indexService, repo, glossaryService, mapper
            );
            try {
                AsyncIngestService.IngestJob job = asyncService.submitBilibiliUrl(
                        "https://www.bilibili.com/video/BV1WHISP1234/", "", null, subsDir
                );
                AsyncIngestService.IngestJob cur = job;
                long deadline = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < deadline
                        && cur.state() != AsyncIngestService.JobState.DONE
                        && cur.state() != AsyncIngestService.JobState.FAILED) {
                    Thread.sleep(50);
                    cur = asyncService.getJob(job.jobId()).orElseThrow();
                }

                assertThat(cur.state()).isEqualTo(AsyncIngestService.JobState.DONE);
                assertThat(cur.indexedParts()).isEqualTo(1);
                // 验证 metadata.json 真实课程名、真实分 P 标题与自动生成的术语纠偏（提西皮 -> TCP）全生效！
                assertThat(repo.listCourses().get(0).title()).isEqualTo("计算机网络精讲");
                var hits = repo.searchBm25("TCP", 3, "BV1WHISP1234");
                assertThat(hits).hasSize(1);
                assertThat(hits.get(0).videoTitle()).isEqualTo("第1讲 TCP 三次握手与拥塞控制");
                assertThat(hits.get(0).childText()).contains("TCP");
            } finally {
                asyncService.shutdown();
            }
        }
    }
}
