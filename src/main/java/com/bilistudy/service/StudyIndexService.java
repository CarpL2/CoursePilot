package com.bilistudy.service;

import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.ParentChildChunker;
import com.bilistudy.ingest.SrtParser;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SubtitleSegment;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.storage.StudyRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 课程字幕摄取与检索核心编排服务。
 */
@Service
public class StudyIndexService {

    private final StudyRepository repository;
    private final StudyProperties properties;
    private final HybridRetrievalService hybridRetrievalService;

    @Autowired
    public StudyIndexService(
            StudyRepository repository,
            StudyProperties properties,
            HybridRetrievalService hybridRetrievalService
    ) {
        this.repository = repository;
        this.properties = properties;
        this.hybridRetrievalService = hybridRetrievalService;
    }

    public StudyIndexService(StudyRepository repository, StudyProperties properties) {
        this(repository, properties, null);
    }

    public IngestResult ingestSrtText(
            String bvid,
            String courseTitle,
            int partIndex,
            String videoTitle,
            String subSource,
            String srtContent,
            TerminologyPolisher polisher,
            boolean usePolishedForFts
    ) {
        List<SubtitleSegment> segments = SrtParser.parseSrtText(srtContent);
        return ingestSegments(bvid, courseTitle, partIndex, videoTitle, subSource, segments, polisher, usePolishedForFts);
    }

    public IngestResult ingestSubtitleFile(
            String bvid,
            String courseTitle,
            int partIndex,
            String videoTitle,
            Path subtitlePath,
            TerminologyPolisher polisher,
            boolean usePolishedForFts
    ) throws IOException {
        String filename = subtitlePath.getFileName().toString().toLowerCase();
        List<SubtitleSegment> segments;
        String subSource;
        if (filename.endsWith(".json")) {
            segments = SrtParser.parseWhisperJson(subtitlePath);
            subSource = "whisper";
        } else {
            segments = SrtParser.parseSrtFile(subtitlePath);
            subSource = "bili_ai";
        }
        return ingestSegments(bvid, courseTitle, partIndex, videoTitle, subSource, segments, polisher, usePolishedForFts);
    }

    public IngestResult ingestSegments(
            String bvid,
            String courseTitle,
            int partIndex,
            String videoTitle,
            String subSource,
            List<SubtitleSegment> segments,
            TerminologyPolisher polisher,
            boolean usePolishedForFts
    ) {
        double duration = segments.isEmpty() ? 0.0 : segments.get(segments.size() - 1).endSec();
        ParentChildChunker.ChunkBundle bundle = ParentChildChunker.build(
                segments,
                polisher,
                properties.childWindowSec(),
                properties.parentWindowSec()
        );

        long courseId = repository.upsertCourse(bvid, courseTitle, duration);
        long videoId = repository.upsertVideo(courseId, partIndex, videoTitle, duration, subSource);
        StudyRepository.ReplaceCounts counts = repository.replaceVideoChunks(
                videoId, bundle.parents(), bundle.children(), usePolishedForFts
        );
        if (hybridRetrievalService != null) {
            try {
                hybridRetrievalService.indexVideoEmbeddings(videoId, usePolishedForFts);
            } catch (Exception ignored) {
                // Embedding API 不可用时静默降级为 BM25，不阻断字幕入库主链路
            }
        }

        return new IngestResult(
                courseId,
                videoId,
                bvid,
                partIndex,
                segments.size(),
                counts.parentCount(),
                counts.childCount(),
                bundle.totalPolishCounts()
        );
    }

    public List<SearchHit> search(String query, int topK, String bvid) {
        if (hybridRetrievalService != null) {
            return hybridRetrievalService.search(query, topK, bvid).hits();
        }
        return repository.searchBm25(query, topK, bvid);
    }

    public TerminologyPolisher loadDefaultPolisher() throws IOException {
        String glossaryPath = properties.defaultGlossaryPath();
        if (glossaryPath != null && !glossaryPath.isBlank()) {
            Path p = Path.of(glossaryPath);
            if (Files.exists(p)) {
                return TerminologyPolisher.fromJson(p);
            }
        }
        return TerminologyPolisher.empty();
    }
}
