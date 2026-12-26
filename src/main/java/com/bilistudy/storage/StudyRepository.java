package com.bilistudy.storage;

import com.bilistudy.model.Chunk;
import com.bilistudy.model.SearchHit;

import java.util.List;

/**
 * 存储与词法检索抽象接口（端口）。
 * MVP 默认由 SqliteStudyRepository 实现；后续多用户/云端扩展时可平滑切换至 PostgreSQL(pgvector) / MySQL。
 */
public interface StudyRepository {

    record ReplaceCounts(int parentCount, int childCount) {
    }

    long upsertCourse(String bvid, String title, double totalDuration);

    long upsertVideo(long courseId, int partIndex, String title, double duration, String subSource);

    ReplaceCounts replaceVideoChunks(long videoId, List<Chunk> parents, List<Chunk> children, boolean usePolishedForFts);

    List<SearchHit> searchBm25(String query, int topK, String bvid);

    void logTrace(String taskType, String query, List<Long> retrievedIds, boolean degraded, boolean citationValid, double latencyMs);

    long countChunks();

    long countTraces();
}
