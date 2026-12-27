package com.bilistudy.storage;

import com.bilistudy.model.AlignmentRecord;
import com.bilistudy.model.Chunk;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.model.WeaknessRecord;

import java.util.List;
import java.util.Optional;

/**
 * 存储与词法检索抽象接口（端口）。
 * MVP 默认由 SqliteStudyRepository 实现；后续多用户/云端扩展时可平滑切换至 PostgreSQL(pgvector) / MySQL。
 */
public interface StudyRepository {

    record ReplaceCounts(int parentCount, int childCount) {
    }

    record ChunkVectorRow(
            long chunkId,
            String bvid,
            String courseTitle,
            int partIndex,
            String videoTitle,
            double startSec,
            double endSec,
            String childText,
            String childRawText,
            String parentText,
            float[] vector
    ) {
    }

    record ChildChunkRecord(long chunkId, String rawText, String polishedText) {
    }

    record CourseSummary(
            long id,
            String bvid,
            String title,
            double totalDuration,
            int videoCount,
            int chunkCount,
            String examDate
    ) {
    }

    record IngestJobRecord(
            String jobId,
            String bvid,
            String url,
            String state,
            String message,
            int indexedParts,
            String createdAt,
            String updatedAt
    ) {
    }

    record QaMessageRecord(
            long id,
            String bvid,
            String query,
            String answer,
            boolean refused,
            boolean degraded,
            boolean citationValid,
            String citationsJson,
            String intent,
            double latencyMs,
            int tokensIn,
            int tokensOut,
            String createdAt
    ) {
    }

    record CrossCourseWeakness(
            long id,
            long courseId,
            String bvid,
            String courseTitle,
            String examDate,
            String topic,
            String question,
            String expectedPoints,
            int wrongCount,
            String jumpUrl,
            String updatedAt
    ) {
    }

    long upsertCourse(String bvid, String title, double totalDuration);

    List<CourseSummary> listCourses();

    Optional<Long> findCourseIdByBvid(String bvid);

    boolean updateCourseExamDate(String bvid, String examDate);

    boolean deleteCourse(String bvid);

    double getCourseTotalDuration(long courseId);

    long upsertVideo(long courseId, int partIndex, String title, double duration, String subSource);

    ReplaceCounts replaceVideoChunks(long videoId, List<Chunk> parents, List<Chunk> children, boolean usePolishedForFts);

    List<SearchHit> searchBm25(String query, int topK, String bvid);

    List<ChildChunkRecord> listChildChunksForVideo(long videoId);

    void saveChunkEmbedding(long chunkId, String model, float[] vector);

    List<ChunkVectorRow> loadChildEmbeddings(String bvid);

    List<SyllabusItem> replaceSyllabusItems(long courseId, String sourceFile, List<SyllabusItem> items);

    void clearSyllabusItems(long courseId);

    List<SyllabusItem> listSyllabusItems(long courseId);

    void replaceAlignments(long courseId, List<AlignmentRecord> records);

    List<AlignmentRecord> listAlignments(long courseId);

    Optional<SearchHit> findChunkHitById(long chunkId);

    void saveCourseGlossary(long courseId, String glossaryJson);

    Optional<String> loadCourseGlossary(long courseId);

    WeaknessRecord recordWeakness(
            long courseId,
            String topic,
            String question,
            String userAnswer,
            String expectedPoints,
            Long evidenceChunkId,
            String jumpUrl
    );

    List<WeaknessRecord> listWeaknesses(long courseId, String status);

    List<CrossCourseWeakness> listAllActiveWeaknesses(int limit);

    boolean updateWeaknessStatus(long weaknessId, String status);

    void upsertIngestJob(IngestJobRecord job);

    Optional<IngestJobRecord> findIngestJob(String jobId);

    List<IngestJobRecord> listIngestJobs(int limit);

    long saveQaMessage(QaMessageRecord message);

    List<QaMessageRecord> listQaMessages(String bvid, int limit);

    void logTrace(String taskType, String query, List<Long> retrievedIds, boolean degraded, boolean citationValid, double latencyMs);

    void logTrace(String taskType, String query, List<Long> retrievedIds, boolean degraded, boolean citationValid, double latencyMs, int tokensIn, int tokensOut);

    long countChunks();

    long countTraces();
}
