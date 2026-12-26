package com.bilistudy.web;

import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.model.SearchHit;
import com.bilistudy.service.StudyIndexService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 本地 Web API 入口（同时兼容前端页面上传与未来浏览器插件直接推送字幕）。
 */
@RestController
@RequestMapping("/api")
public class StudyController {

    private final StudyIndexService indexService;

    public StudyController(StudyIndexService indexService) {
        this.indexService = indexService;
    }

    public record IngestSrtRequest(
            String bvid,
            String courseTitle,
            int partIndex,
            String videoTitle,
            String subSource,
            String srtContent,
            Boolean usePolish
    ) {
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "service", "bili-study-agent");
    }

    @PostMapping("/ingest/srt")
    public IngestResult ingestSrt(@RequestBody IngestSrtRequest req) throws IOException {
        boolean polish = req.usePolish() == null || req.usePolish();
        TerminologyPolisher polisher = polish ? indexService.loadDefaultPolisher() : TerminologyPolisher.empty();
        String source = (req.subSource() == null || req.subSource().isBlank()) ? "bili_ai" : req.subSource();
        return indexService.ingestSrtText(
                req.bvid(),
                req.courseTitle(),
                req.partIndex() <= 0 ? 1 : req.partIndex(),
                req.videoTitle(),
                source,
                req.srtContent(),
                polisher,
                polish
        );
    }

    @GetMapping("/search")
    public List<SearchHit> search(
            @RequestParam("q") String query,
            @RequestParam(value = "topK", defaultValue = "5") int topK,
            @RequestParam(value = "bvid", required = false) String bvid
    ) {
        return indexService.search(query, topK, bvid);
    }
}
