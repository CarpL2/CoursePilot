package com.bilistudy.storage;

import com.bilistudy.config.StudyProperties;
import com.bilistudy.model.AlignmentRecord;
import com.bilistudy.model.Chunk;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.retrieval.FloatVectorCodec;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * SQLite 单库存储实现（含 WAL 模式、父子时间片、FTS5 词法索引与全链路 Trace 表）。
 */
@Repository
public class SqliteStudyRepository implements StudyRepository, AutoCloseable {

    private final Path dbPath;
    private final Connection conn;

    @Autowired
    public SqliteStudyRepository(StudyProperties properties) {
        this(Path.of(properties.dbPath()));
    }

    public SqliteStudyRepository(Path dbPath) {
        this.dbPath = dbPath;
        try {
            Path parent = dbPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            this.conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            initSchema();
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Failed to initialize SQLite database at " + dbPath, e);
        }
    }

    private void initSchema() throws SQLException {
        String[] statements = {
                "PRAGMA foreign_keys = ON",
                "PRAGMA journal_mode = WAL",
                """
                CREATE TABLE IF NOT EXISTS courses (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    bvid TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL,
                    total_duration REAL DEFAULT 0,
                    exam_date TEXT DEFAULT '',
                    created_at TEXT DEFAULT (datetime('now'))
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS videos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    course_id INTEGER NOT NULL REFERENCES courses(id) ON DELETE CASCADE,
                    part_index INTEGER NOT NULL,
                    title TEXT NOT NULL,
                    duration REAL DEFAULT 0,
                    sub_source TEXT DEFAULT 'bili_ai',
                    status TEXT DEFAULT 'indexed',
                    UNIQUE(course_id, part_index)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS chunks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    video_id INTEGER NOT NULL REFERENCES videos(id) ON DELETE CASCADE,
                    role TEXT NOT NULL CHECK(role IN ('parent', 'child')),
                    parent_id INTEGER REFERENCES chunks(id) ON DELETE CASCADE,
                    start_sec REAL NOT NULL,
                    end_sec REAL NOT NULL,
                    raw_text TEXT NOT NULL,
                    polished_text TEXT NOT NULL
                )
                """,
                "CREATE INDEX IF NOT EXISTS idx_chunks_video_role ON chunks(video_id, role)",
                "CREATE INDEX IF NOT EXISTS idx_chunks_parent ON chunks(parent_id)",
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS chunks_fts USING fts5(
                    chunk_id UNINDEXED,
                    video_id UNINDEXED,
                    tokenized_text,
                    tokenize='unicode61'
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS chunk_embeddings (
                    chunk_id INTEGER PRIMARY KEY REFERENCES chunks(id) ON DELETE CASCADE,
                    model TEXT NOT NULL,
                    dim INTEGER NOT NULL,
                    vector_blob BLOB NOT NULL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS syllabus_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    course_id INTEGER NOT NULL REFERENCES courses(id) ON DELETE CASCADE,
                    source_file TEXT NOT NULL,
                    page_ref TEXT DEFAULT '',
                    topic TEXT NOT NULL,
                    detail TEXT NOT NULL
                )
                """,
                "CREATE INDEX IF NOT EXISTS idx_syllabus_course ON syllabus_items(course_id)",
                """
                CREATE TABLE IF NOT EXISTS alignments (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    syllabus_item_id INTEGER NOT NULL REFERENCES syllabus_items(id) ON DELETE CASCADE,
                    chunk_id INTEGER REFERENCES chunks(id) ON DELETE SET NULL,
                    relevance REAL DEFAULT 0,
                    verdict TEXT NOT NULL,
                    reason TEXT DEFAULT '',
                    segment_role TEXT DEFAULT 'concept'
                )
                """,
                "CREATE INDEX IF NOT EXISTS idx_alignments_syllabus ON alignments(syllabus_item_id)",
                """
                CREATE TABLE IF NOT EXISTS course_glossaries (
                    course_id INTEGER PRIMARY KEY REFERENCES courses(id) ON DELETE CASCADE,
                    glossary_json TEXT NOT NULL,
                    updated_at TEXT DEFAULT (datetime('now'))
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS weakness_memory (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    course_id INTEGER NOT NULL REFERENCES courses(id) ON DELETE CASCADE,
                    topic TEXT NOT NULL,
                    question TEXT NOT NULL,
                    user_answer TEXT DEFAULT '',
                    expected_points TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'active' CHECK(status IN ('active', 'resolved')),
                    wrong_count INTEGER NOT NULL DEFAULT 1,
                    evidence_chunk_id INTEGER REFERENCES chunks(id) ON DELETE SET NULL,
                    jump_url TEXT DEFAULT '',
                    created_at TEXT DEFAULT (datetime('now')),
                    updated_at TEXT DEFAULT (datetime('now'))
                )
                """,
                "CREATE INDEX IF NOT EXISTS idx_weakness_course_status ON weakness_memory(course_id, status)",
                """
                CREATE TABLE IF NOT EXISTS agent_traces (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    task_type TEXT NOT NULL,
                    query TEXT NOT NULL,
                    retrieved_ids TEXT DEFAULT '[]',
                    degraded INTEGER DEFAULT 0,
                    citation_valid INTEGER DEFAULT 1,
                    latency_ms REAL DEFAULT 0,
                    tokens_in INTEGER DEFAULT 0,
                    tokens_out INTEGER DEFAULT 0,
                    created_at TEXT DEFAULT (datetime('now'))
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS ingest_jobs (
                    job_id TEXT PRIMARY KEY,
                    bvid TEXT NOT NULL,
                    url TEXT NOT NULL,
                    state TEXT NOT NULL,
                    message TEXT DEFAULT '',
                    indexed_parts INTEGER DEFAULT 0,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS qa_messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    bvid TEXT NOT NULL,
                    query TEXT NOT NULL,
                    answer TEXT NOT NULL,
                    refused INTEGER DEFAULT 0,
                    degraded INTEGER DEFAULT 0,
                    citation_valid INTEGER DEFAULT 1,
                    citations_json TEXT DEFAULT '[]',
                    intent TEXT DEFAULT '',
                    latency_ms REAL DEFAULT 0,
                    tokens_in INTEGER DEFAULT 0,
                    tokens_out INTEGER DEFAULT 0,
                    created_at TEXT DEFAULT (datetime('now'))
                )
                """,
                "CREATE INDEX IF NOT EXISTS idx_qa_messages_bvid ON qa_messages(bvid, id DESC)"
        };
        try (Statement stmt = conn.createStatement()) {
            for (String sql : statements) {
                stmt.execute(sql);
            }
            ensureColumnExists(stmt, "courses", "exam_date", "TEXT DEFAULT ''");
            ensureColumnExists(stmt, "alignments", "segment_role", "TEXT DEFAULT 'concept'");
            ensureColumnExists(stmt, "agent_traces", "tokens_in", "INTEGER DEFAULT 0");
            ensureColumnExists(stmt, "agent_traces", "tokens_out", "INTEGER DEFAULT 0");
        }
    }

    private void ensureColumnExists(Statement stmt, String table, String column, String definition) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return;
                }
            }
        }
        stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    @Override
    public synchronized long upsertCourse(String bvid, String title, double totalDuration) {
        String upsertSql = """
                INSERT INTO courses (bvid, title, total_duration)
                VALUES (?, ?, ?)
                ON CONFLICT(bvid) DO UPDATE SET
                    title = excluded.title,
                    total_duration = CASE
                        WHEN excluded.total_duration > 0 THEN excluded.total_duration
                        ELSE courses.total_duration
                    END
                """;
        try (PreparedStatement ps = conn.prepareStatement(upsertSql)) {
            ps.setString(1, bvid);
            ps.setString(2, title);
            ps.setDouble(3, totalDuration);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to upsert course " + bvid, e);
        }

        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM courses WHERE bvid = ?")) {
            ps.setString(1, bvid);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong("id");
                }
            }
            throw new IllegalStateException("Course not found after upsert: " + bvid);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query course id for " + bvid, e);
        }
    }

    @Override
    public synchronized List<CourseSummary> listCourses() {
        String sql = """
                SELECT
                    c.id,
                    c.bvid,
                    c.title,
                    COALESCE(NULLIF((SELECT SUM(v.duration) FROM videos v WHERE v.course_id = c.id), 0), c.total_duration, 0) AS total_dur,
                    (SELECT COUNT(*) FROM videos v WHERE v.course_id = c.id) AS video_cnt,
                    (SELECT COUNT(*) FROM chunks ch JOIN videos v ON v.id = ch.video_id WHERE v.course_id = c.id AND ch.role = 'child') AS chunk_cnt,
                    COALESCE(c.exam_date, '') AS exam_date
                FROM courses c
                ORDER BY
                    CASE WHEN COALESCE(c.exam_date, '') = '' THEN 1 ELSE 0 END ASC,
                    c.exam_date ASC,
                    c.id DESC
                """;
        List<CourseSummary> result = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                result.add(new CourseSummary(
                        rs.getLong("id"),
                        rs.getString("bvid"),
                        rs.getString("title"),
                        rs.getDouble("total_dur"),
                        rs.getInt("video_cnt"),
                        rs.getInt("chunk_cnt"),
                        rs.getString("exam_date")
                ));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list courses", e);
        }
        return result;
    }

    @Override
    public synchronized boolean updateCourseExamDate(String bvid, String examDate) {
        String sql = "UPDATE courses SET exam_date = ? WHERE bvid = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, examDate == null ? "" : examDate.trim());
            ps.setString(2, bvid);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update exam_date for " + bvid, e);
        }
    }

    @Override
    public synchronized boolean deleteCourse(String bvid) {
        Optional<Long> courseIdOpt = findCourseIdByBvid(bvid);
        if (courseIdOpt.isEmpty()) {
            return false;
        }
        long courseId = courseIdOpt.get();
        boolean prevAutoCommit;
        try {
            prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to start transaction for deleteCourse " + bvid, e);
        }
        try {
            // FTS5 虚拟表不支持外键 ON DELETE CASCADE，必须显式先清倒排索引，防止残留幽灵片段
            try (PreparedStatement delFts = conn.prepareStatement(
                    "DELETE FROM chunks_fts WHERE video_id IN (SELECT id FROM videos WHERE course_id = ?)")) {
                delFts.setLong(1, courseId);
                delFts.executeUpdate();
            }
            try (PreparedStatement delQa = conn.prepareStatement("DELETE FROM qa_messages WHERE bvid = ?")) {
                delQa.setString(1, bvid);
                delQa.executeUpdate();
            }
            try (PreparedStatement delJobs = conn.prepareStatement("DELETE FROM ingest_jobs WHERE bvid = ?")) {
                delJobs.setString(1, bvid);
                delJobs.executeUpdate();
            }
            int affected;
            try (PreparedStatement delCourse = conn.prepareStatement("DELETE FROM courses WHERE id = ?")) {
                delCourse.setLong(1, courseId);
                affected = delCourse.executeUpdate();
            }
            conn.commit();
            return affected > 0;
        } catch (SQLException e) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                e.addSuppressed(rollbackEx);
            }
            throw new IllegalStateException("Failed to delete course " + bvid, e);
        } finally {
            try {
                conn.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
                // ignore
            }
        }
    }

    @Override
    public synchronized Optional<Long> findCourseIdByBvid(String bvid) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM courses WHERE bvid = ?")) {
            ps.setString(1, bvid);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(rs.getLong("id"));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to find course id for " + bvid, e);
        }
    }

    @Override
    public synchronized double getCourseTotalDuration(long courseId) {
        String sql = """
                SELECT COALESCE(
                    NULLIF((SELECT SUM(duration) FROM videos WHERE course_id = ?), 0),
                    (SELECT total_duration FROM courses WHERE id = ?),
                    0
                )
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, courseId);
            ps.setLong(2, courseId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDouble(1) : 0.0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to compute total duration for course " + courseId, e);
        }
    }

    @Override
    public synchronized long upsertVideo(long courseId, int partIndex, String title, double duration, String subSource) {
        String upsertSql = """
                INSERT INTO videos (course_id, part_index, title, duration, sub_source, status)
                VALUES (?, ?, ?, ?, ?, 'indexed')
                ON CONFLICT(course_id, part_index) DO UPDATE SET
                    title = excluded.title,
                    duration = excluded.duration,
                    sub_source = excluded.sub_source,
                    status = 'indexed'
                """;
        try (PreparedStatement ps = conn.prepareStatement(upsertSql)) {
            ps.setLong(1, courseId);
            ps.setInt(2, partIndex);
            ps.setString(3, title);
            ps.setDouble(4, duration);
            ps.setString(5, subSource);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to upsert video part " + partIndex, e);
        }

        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id FROM videos WHERE course_id = ? AND part_index = ?")) {
            ps.setLong(1, courseId);
            ps.setInt(2, partIndex);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong("id");
                }
            }
            throw new IllegalStateException("Video not found after upsert: part " + partIndex);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query video id for part " + partIndex, e);
        }
    }

    @Override
    public synchronized ReplaceCounts replaceVideoChunks(
            long videoId,
            List<Chunk> parents,
            List<Chunk> children,
            boolean usePolishedForFts
    ) {
        boolean previousAutoCommit;
        try {
            previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to start SQLite transaction", e);
        }

        try {
            try (PreparedStatement delFts = conn.prepareStatement("DELETE FROM chunks_fts WHERE video_id = ?");
                 PreparedStatement delChunks = conn.prepareStatement("DELETE FROM chunks WHERE video_id = ?")) {
                delFts.setLong(1, videoId);
                delFts.executeUpdate();
                delChunks.setLong(1, videoId);
                delChunks.executeUpdate();
            }

            List<Long> parentIds = new ArrayList<>(parents.size());
            String insertChunkSql = """
                    INSERT INTO chunks (video_id, role, parent_id, start_sec, end_sec, raw_text, polished_text)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """;
            String insertFtsSql = "INSERT INTO chunks_fts (chunk_id, video_id, tokenized_text) VALUES (?, ?, ?)";

            try (PreparedStatement insertChunk = conn.prepareStatement(insertChunkSql);
                 PreparedStatement insertFts = conn.prepareStatement(insertFtsSql)) {

                for (Chunk p : parents) {
                    insertChunk.setLong(1, videoId);
                    insertChunk.setString(2, Chunk.ROLE_PARENT);
                    insertChunk.setNull(3, Types.INTEGER);
                    insertChunk.setDouble(4, p.startSec());
                    insertChunk.setDouble(5, p.endSec());
                    insertChunk.setString(6, p.rawText());
                    insertChunk.setString(7, p.polishedText());
                    insertChunk.executeUpdate();
                    parentIds.add(lastInsertRowId());
                }

                int childCount = 0;
                for (Chunk c : children) {
                    insertChunk.setLong(1, videoId);
                    insertChunk.setString(2, Chunk.ROLE_CHILD);
                    Integer pIdx = c.parentIndex();
                    if (pIdx != null && pIdx >= 0 && pIdx < parentIds.size()) {
                        insertChunk.setLong(3, parentIds.get(pIdx));
                    } else {
                        insertChunk.setNull(3, Types.INTEGER);
                    }
                    insertChunk.setDouble(4, c.startSec());
                    insertChunk.setDouble(5, c.endSec());
                    insertChunk.setString(6, c.rawText());
                    insertChunk.setString(7, c.polishedText());
                    insertChunk.executeUpdate();

                    long childId = lastInsertRowId();
                    String indexSource = usePolishedForFts ? c.polishedText() : c.rawText();
                    insertFts.setLong(1, childId);
                    insertFts.setLong(2, videoId);
                    insertFts.setString(3, FtsTokenizer.tokenize(indexSource));
                    insertFts.executeUpdate();
                    childCount++;
                }

                conn.commit();
                return new ReplaceCounts(parentIds.size(), childCount);
            }
        } catch (SQLException e) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                e.addSuppressed(rollbackEx);
            }
            throw new IllegalStateException("Failed to replace chunks for video " + videoId, e);
        } finally {
            try {
                conn.setAutoCommit(previousAutoCommit);
            } catch (SQLException ignored) {
                // ignore restore error
            }
        }
    }

    @Override
    public synchronized List<SearchHit> searchBm25(String query, int topK, String bvid) {
        long startNanos = System.nanoTime();
        FtsTokenizer.FtsQuery ftsQuery = FtsTokenizer.buildFtsQuery(query);
        if (ftsQuery.isEmpty() || topK <= 0) {
            return List.of();
        }

        StringBuilder sql = new StringBuilder("""
                SELECT
                    c.id AS chunk_id,
                    co.bvid AS bvid,
                    co.title AS course_title,
                    v.part_index AS part_index,
                    v.title AS video_title,
                    c.start_sec AS start_sec,
                    c.end_sec AS end_sec,
                    c.polished_text AS child_text,
                    c.raw_text AS child_raw_text,
                    COALESCE(p.polished_text, c.polished_text) AS parent_text,
                    bm25(chunks_fts) AS raw_bm25
                FROM chunks_fts
                JOIN chunks c ON c.id = chunks_fts.chunk_id
                LEFT JOIN chunks p ON p.id = c.parent_id
                JOIN videos v ON v.id = c.video_id
                JOIN courses co ON co.id = v.course_id
                WHERE chunks_fts MATCH ?
                """);

        boolean filterByBvid = bvid != null && !bvid.isBlank();
        if (filterByBvid) {
            sql.append(" AND co.bvid = ?");
        }
        sql.append(" ORDER BY raw_bm25 ASC LIMIT ?");

        // 为避免长查询因单个泛用二元词（如“如何”“系统”）产生噪音误命中，引入词法覆盖率门控
        int totalTerms = ftsQuery.terms().size();
        int minMatchedTerms = totalTerms <= 2 ? 1 : Math.max(2, (int) Math.ceil(totalTerms * 0.25));
        int fetchLimit = Math.max(topK * 3, 15);

        List<SearchHit> hits = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            int idx = 1;
            ps.setString(idx++, ftsQuery.expression());
            if (filterByBvid) {
                ps.setString(idx++, bvid);
            }
            ps.setInt(idx, fetchLimit);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String childText = rs.getString("child_text");
                    String childRawText = rs.getString("child_raw_text");
                    String combinedLower = (childText + " " + childRawText).toLowerCase(Locale.ROOT);
                    List<String> matched = new ArrayList<>();
                    for (String term : ftsQuery.terms()) {
                        if (combinedLower.contains(term.toLowerCase(Locale.ROOT))) {
                            matched.add(term);
                        }
                    }
                    if (matched.size() < minMatchedTerms) {
                        continue;
                    }

                    long chunkId = rs.getLong("chunk_id");
                    String hitBvid = rs.getString("bvid");
                    int partIndex = rs.getInt("part_index");
                    double startSec = rs.getDouble("start_sec");
                    double endSec = rs.getDouble("end_sec");
                    String parentText = rs.getString("parent_text");
                    double score = Math.round((-rs.getDouble("raw_bm25")) * 10000.0) / 10000.0;

                    hits.add(new SearchHit(
                            chunkId,
                            hitBvid,
                            rs.getString("course_title"),
                            partIndex,
                            rs.getString("video_title"),
                            startSec,
                            endSec,
                            score,
                            childText,
                            childRawText,
                            parentText,
                            SearchHit.buildBilibiliJumpUrl(hitBvid, partIndex, startSec),
                            List.copyOf(matched)
                    ));
                    if (hits.size() >= topK) {
                        break;
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("BM25 search failed for query: " + query, e);
        }

        double latencyMs = (System.nanoTime() - startNanos) / 1_000_000.0;
        List<Long> hitIds = hits.stream().map(SearchHit::chunkId).toList();
        logTrace("bm25_search", query, hitIds, false, true, latencyMs);
        return hits;
    }

    @Override
    public synchronized List<ChildChunkRecord> listChildChunksForVideo(long videoId) {
        String sql = "SELECT id, raw_text, polished_text FROM chunks WHERE video_id = ? AND role = 'child' ORDER BY id ASC";
        List<ChildChunkRecord> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, videoId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new ChildChunkRecord(
                            rs.getLong("id"),
                            rs.getString("raw_text"),
                            rs.getString("polished_text")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list child chunks for video " + videoId, e);
        }
        return list;
    }

    @Override
    public synchronized void saveChunkEmbedding(long chunkId, String model, float[] vector) {
        String sql = """
                INSERT INTO chunk_embeddings (chunk_id, model, dim, vector_blob)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(chunk_id) DO UPDATE SET
                    model = excluded.model,
                    dim = excluded.dim,
                    vector_blob = excluded.vector_blob
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, chunkId);
            ps.setString(2, model);
            ps.setInt(3, vector.length);
            ps.setBytes(4, FloatVectorCodec.toBytes(vector));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to save embedding for chunk " + chunkId, e);
        }
    }

    @Override
    public synchronized List<ChunkVectorRow> loadChildEmbeddings(String bvid) {
        StringBuilder sql = new StringBuilder("""
                SELECT
                    c.id AS chunk_id,
                    co.bvid AS bvid,
                    co.title AS course_title,
                    v.part_index AS part_index,
                    v.title AS video_title,
                    c.start_sec AS start_sec,
                    c.end_sec AS end_sec,
                    c.polished_text AS child_text,
                    c.raw_text AS child_raw_text,
                    COALESCE(p.polished_text, c.polished_text) AS parent_text,
                    e.vector_blob AS vector_blob
                FROM chunk_embeddings e
                JOIN chunks c ON c.id = e.chunk_id
                LEFT JOIN chunks p ON p.id = c.parent_id
                JOIN videos v ON v.id = c.video_id
                JOIN courses co ON co.id = v.course_id
                WHERE c.role = 'child'
                """);
        boolean filter = bvid != null && !bvid.isBlank();
        if (filter) {
            sql.append(" AND co.bvid = ?");
        }
        List<ChunkVectorRow> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            if (filter) {
                ps.setString(1, bvid);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new ChunkVectorRow(
                            rs.getLong("chunk_id"),
                            rs.getString("bvid"),
                            rs.getString("course_title"),
                            rs.getInt("part_index"),
                            rs.getString("video_title"),
                            rs.getDouble("start_sec"),
                            rs.getDouble("end_sec"),
                            rs.getString("child_text"),
                            rs.getString("child_raw_text"),
                            rs.getString("parent_text"),
                            FloatVectorCodec.fromBytes(rs.getBytes("vector_blob"))
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load child embeddings", e);
        }
        return rows;
    }

    @Override
    public synchronized List<SyllabusItem> replaceSyllabusItems(long courseId, String sourceFile, List<SyllabusItem> items) {
        boolean prevAutoCommit;
        try {
            prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to start transaction for syllabus import", e);
        }
        try {
            try (PreparedStatement del = conn.prepareStatement(
                    "DELETE FROM syllabus_items WHERE course_id = ? AND source_file = ?")) {
                del.setLong(1, courseId);
                del.setString(2, sourceFile);
                del.executeUpdate();
            }
            List<SyllabusItem> saved = new ArrayList<>();
            String ins = """
                    INSERT INTO syllabus_items (course_id, source_file, page_ref, topic, detail)
                    VALUES (?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(ins)) {
                for (SyllabusItem item : items) {
                    ps.setLong(1, courseId);
                    ps.setString(2, sourceFile);
                    ps.setString(3, item.pageRef() == null ? "" : item.pageRef());
                    ps.setString(4, item.topic());
                    ps.setString(5, item.detail());
                    ps.executeUpdate();
                    long id = lastInsertRowId();
                    saved.add(new SyllabusItem(id, courseId, sourceFile, item.pageRef(), item.topic(), item.detail()));
                }
            }
            conn.commit();
            return saved;
        } catch (SQLException e) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                e.addSuppressed(rollbackEx);
            }
            throw new IllegalStateException("Failed to replace syllabus items", e);
        } finally {
            try {
                conn.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
                // ignore
            }
        }
    }

    @Override
    public synchronized void clearSyllabusItems(long courseId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM syllabus_items WHERE course_id = ?")) {
            ps.setLong(1, courseId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to clear syllabus items for course " + courseId, e);
        }
    }

    @Override
    public synchronized List<SyllabusItem> listSyllabusItems(long courseId) {
        String sql = "SELECT id, course_id, source_file, page_ref, topic, detail FROM syllabus_items WHERE course_id = ? ORDER BY id ASC";
        List<SyllabusItem> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, courseId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new SyllabusItem(
                            rs.getLong("id"),
                            rs.getLong("course_id"),
                            rs.getString("source_file"),
                            rs.getString("page_ref"),
                            rs.getString("topic"),
                            rs.getString("detail")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list syllabus items", e);
        }
        return result;
    }

    @Override
    public synchronized void replaceAlignments(long courseId, List<AlignmentRecord> records) {
        boolean prevAutoCommit;
        try {
            prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to start transaction for alignments", e);
        }
        try {
            String delSql = """
                    DELETE FROM alignments
                    WHERE syllabus_item_id IN (SELECT id FROM syllabus_items WHERE course_id = ?)
                    """;
            try (PreparedStatement del = conn.prepareStatement(delSql)) {
                del.setLong(1, courseId);
                del.executeUpdate();
            }
            String ins = """
                    INSERT INTO alignments (syllabus_item_id, chunk_id, relevance, verdict, reason, segment_role)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(ins)) {
                for (AlignmentRecord rec : records) {
                    ps.setLong(1, rec.syllabusItemId());
                    if (rec.chunkId() != null) {
                        ps.setLong(2, rec.chunkId());
                    } else {
                        ps.setNull(2, Types.INTEGER);
                    }
                    ps.setDouble(3, rec.relevance());
                    ps.setString(4, rec.verdict());
                    ps.setString(5, rec.reason() == null ? "" : rec.reason());
                    ps.setString(6, rec.segmentRole() == null ? AlignmentRecord.ROLE_CONCEPT : rec.segmentRole());
                    ps.executeUpdate();
                }
            }
            conn.commit();
        } catch (SQLException e) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                e.addSuppressed(rollbackEx);
            }
            throw new IllegalStateException("Failed to replace alignments", e);
        } finally {
            try {
                conn.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
                // ignore
            }
        }
    }

    @Override
    public synchronized List<AlignmentRecord> listAlignments(long courseId) {
        String sql = """
                SELECT a.id, a.syllabus_item_id, a.chunk_id, a.relevance, a.verdict, a.reason,
                       COALESCE(a.segment_role, 'concept') AS segment_role
                FROM alignments a
                JOIN syllabus_items s ON s.id = a.syllabus_item_id
                WHERE s.course_id = ?
                ORDER BY a.id ASC
                """;
        List<AlignmentRecord> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, courseId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long rawChunkId = rs.getLong("chunk_id");
                    Long chunkId = rs.wasNull() ? null : rawChunkId;
                    result.add(new AlignmentRecord(
                            rs.getLong("id"),
                            rs.getLong("syllabus_item_id"),
                            chunkId,
                            rs.getDouble("relevance"),
                            rs.getString("verdict"),
                            rs.getString("reason"),
                            rs.getString("segment_role")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list alignments", e);
        }
        return result;
    }

    @Override
    public synchronized Optional<SearchHit> findChunkHitById(long chunkId) {
        String sql = """
                SELECT
                    c.id AS chunk_id,
                    co.bvid AS bvid,
                    co.title AS course_title,
                    v.part_index AS part_index,
                    v.title AS video_title,
                    c.start_sec AS start_sec,
                    c.end_sec AS end_sec,
                    c.polished_text AS child_text,
                    c.raw_text AS child_raw_text,
                    COALESCE(p.polished_text, c.polished_text) AS parent_text
                FROM chunks c
                LEFT JOIN chunks p ON p.id = c.parent_id
                JOIN videos v ON v.id = c.video_id
                JOIN courses co ON co.id = v.course_id
                WHERE c.id = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, chunkId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String bvid = rs.getString("bvid");
                    int partIndex = rs.getInt("part_index");
                    double startSec = rs.getDouble("start_sec");
                    return Optional.of(new SearchHit(
                            rs.getLong("chunk_id"),
                            bvid,
                            rs.getString("course_title"),
                            partIndex,
                            rs.getString("video_title"),
                            startSec,
                            rs.getDouble("end_sec"),
                            1.0,
                            rs.getString("child_text"),
                            rs.getString("child_raw_text"),
                            rs.getString("parent_text"),
                            SearchHit.buildBilibiliJumpUrl(bvid, partIndex, startSec),
                            List.of()
                    ));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to find chunk by id " + chunkId, e);
        }
    }

    @Override
    public synchronized void saveCourseGlossary(long courseId, String glossaryJson) {
        String sql = """
                INSERT INTO course_glossaries (course_id, glossary_json, updated_at)
                VALUES (?, ?, datetime('now'))
                ON CONFLICT(course_id) DO UPDATE SET
                    glossary_json = excluded.glossary_json,
                    updated_at = datetime('now')
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, courseId);
            ps.setString(2, glossaryJson);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to save glossary for course " + courseId, e);
        }
    }

    @Override
    public synchronized Optional<String> loadCourseGlossary(long courseId) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT glossary_json FROM course_glossaries WHERE course_id = ?")) {
            ps.setLong(1, courseId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.ofNullable(rs.getString("glossary_json"));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load glossary for course " + courseId, e);
        }
    }

    @Override
    public synchronized WeaknessRecord recordWeakness(
            long courseId,
            String topic,
            String question,
            String userAnswer,
            String expectedPoints,
            Long evidenceChunkId,
            String jumpUrl
    ) {
        String findSql = "SELECT id, wrong_count FROM weakness_memory WHERE course_id = ? AND topic = ? AND question = ? LIMIT 1";
        try (PreparedStatement find = conn.prepareStatement(findSql)) {
            find.setLong(1, courseId);
            find.setString(2, topic);
            find.setString(3, question);
            try (ResultSet rs = find.executeQuery()) {
                if (rs.next()) {
                    long existingId = rs.getLong("id");
                    String updSql = """
                            UPDATE weakness_memory
                            SET user_answer = ?, expected_points = ?, status = 'active',
                                wrong_count = wrong_count + 1, evidence_chunk_id = COALESCE(?, evidence_chunk_id),
                                jump_url = CASE WHEN ? != '' THEN ? ELSE jump_url END,
                                updated_at = datetime('now')
                            WHERE id = ?
                            """;
                    try (PreparedStatement upd = conn.prepareStatement(updSql)) {
                        upd.setString(1, userAnswer == null ? "" : userAnswer);
                        upd.setString(2, expectedPoints);
                        if (evidenceChunkId != null) {
                            upd.setLong(3, evidenceChunkId);
                        } else {
                            upd.setNull(3, Types.INTEGER);
                        }
                        String url = jumpUrl == null ? "" : jumpUrl;
                        upd.setString(4, url);
                        upd.setString(5, url);
                        upd.setLong(6, existingId);
                        upd.executeUpdate();
                    }
                    return loadWeaknessById(existingId);
                }
            }

            String insSql = """
                    INSERT INTO weakness_memory (course_id, topic, question, user_answer, expected_points, status, wrong_count, evidence_chunk_id, jump_url)
                    VALUES (?, ?, ?, ?, ?, 'active', 1, ?, ?)
                    """;
            try (PreparedStatement ins = conn.prepareStatement(insSql)) {
                ins.setLong(1, courseId);
                ins.setString(2, topic);
                ins.setString(3, question);
                ins.setString(4, userAnswer == null ? "" : userAnswer);
                ins.setString(5, expectedPoints);
                if (evidenceChunkId != null) {
                    ins.setLong(6, evidenceChunkId);
                } else {
                    ins.setNull(6, Types.INTEGER);
                }
                ins.setString(7, jumpUrl == null ? "" : jumpUrl);
                ins.executeUpdate();
            }
            return loadWeaknessById(lastInsertRowId());
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record weakness memory", e);
        }
    }

    @Override
    public synchronized List<WeaknessRecord> listWeaknesses(long courseId, String status) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, course_id, topic, question, user_answer, expected_points, status, wrong_count, evidence_chunk_id, jump_url, updated_at
                FROM weakness_memory
                WHERE course_id = ?
                """);
        boolean filterStatus = status != null && !status.isBlank() && !"all".equalsIgnoreCase(status);
        if (filterStatus) {
            sql.append(" AND status = ?");
        }
        sql.append(" ORDER BY wrong_count DESC, updated_at DESC");

        List<WeaknessRecord> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            ps.setLong(1, courseId);
            if (filterStatus) {
                ps.setString(2, status.toLowerCase(Locale.ROOT));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapWeakness(rs));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list weaknesses", e);
        }
        return list;
    }

    @Override
    public synchronized List<CrossCourseWeakness> listAllActiveWeaknesses(int limit) {
        int lim = limit <= 0 ? 30 : limit;
        String sql = """
                SELECT
                    w.id,
                    w.course_id,
                    c.bvid,
                    c.title AS course_title,
                    COALESCE(c.exam_date, '') AS exam_date,
                    w.topic,
                    w.question,
                    w.expected_points,
                    w.wrong_count,
                    w.jump_url,
                    w.updated_at
                FROM weakness_memory w
                JOIN courses c ON c.id = w.course_id
                WHERE w.status = 'active'
                ORDER BY
                    CASE WHEN COALESCE(c.exam_date, '') = '' THEN 1 ELSE 0 END ASC,
                    c.exam_date ASC,
                    w.wrong_count DESC,
                    w.updated_at DESC
                LIMIT ?
                """;
        List<CrossCourseWeakness> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, lim);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new CrossCourseWeakness(
                            rs.getLong("id"),
                            rs.getLong("course_id"),
                            rs.getString("bvid"),
                            rs.getString("course_title"),
                            rs.getString("exam_date"),
                            rs.getString("topic"),
                            rs.getString("question"),
                            rs.getString("expected_points"),
                            rs.getInt("wrong_count"),
                            rs.getString("jump_url"),
                            rs.getString("updated_at")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list cross-course active weaknesses", e);
        }
        return list;
    }

    @Override
    public synchronized boolean updateWeaknessStatus(long weaknessId, String status) {
        String sql = "UPDATE weakness_memory SET status = ?, updated_at = datetime('now') WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setLong(2, weaknessId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update weakness status", e);
        }
    }

    @Override
    public synchronized void upsertIngestJob(IngestJobRecord job) {
        String sql = """
                INSERT INTO ingest_jobs (job_id, bvid, url, state, message, indexed_parts, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(job_id) DO UPDATE SET
                    state = excluded.state,
                    message = excluded.message,
                    indexed_parts = excluded.indexed_parts,
                    updated_at = excluded.updated_at
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, job.jobId());
            ps.setString(2, job.bvid());
            ps.setString(3, job.url());
            ps.setString(4, job.state());
            ps.setString(5, job.message() == null ? "" : job.message());
            ps.setInt(6, job.indexedParts());
            ps.setString(7, job.createdAt());
            ps.setString(8, job.updatedAt());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to upsert ingest job " + job.jobId(), e);
        }
    }

    @Override
    public synchronized Optional<IngestJobRecord> findIngestJob(String jobId) {
        String sql = "SELECT job_id, bvid, url, state, message, indexed_parts, created_at, updated_at FROM ingest_jobs WHERE job_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapIngestJob(rs));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to find ingest job " + jobId, e);
        }
    }

    @Override
    public synchronized List<IngestJobRecord> listIngestJobs(int limit) {
        int lim = limit <= 0 ? 20 : limit;
        String sql = "SELECT job_id, bvid, url, state, message, indexed_parts, created_at, updated_at FROM ingest_jobs ORDER BY created_at DESC LIMIT ?";
        List<IngestJobRecord> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, lim);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapIngestJob(rs));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list ingest jobs", e);
        }
        return list;
    }

    private static IngestJobRecord mapIngestJob(ResultSet rs) throws SQLException {
        return new IngestJobRecord(
                rs.getString("job_id"),
                rs.getString("bvid"),
                rs.getString("url"),
                rs.getString("state"),
                rs.getString("message"),
                rs.getInt("indexed_parts"),
                rs.getString("created_at"),
                rs.getString("updated_at")
        );
    }

    @Override
    public synchronized long saveQaMessage(QaMessageRecord message) {
        String sql = """
                INSERT INTO qa_messages (bvid, query, answer, refused, degraded, citation_valid, citations_json, intent, latency_ms, tokens_in, tokens_out)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, message.bvid() == null || message.bvid().isBlank() ? "ALL" : message.bvid());
            ps.setString(2, message.query());
            ps.setString(3, message.answer());
            ps.setInt(4, message.refused() ? 1 : 0);
            ps.setInt(5, message.degraded() ? 1 : 0);
            ps.setInt(6, message.citationValid() ? 1 : 0);
            ps.setString(7, message.citationsJson() == null ? "[]" : message.citationsJson());
            ps.setString(8, message.intent() == null ? "" : message.intent());
            ps.setDouble(9, message.latencyMs());
            ps.setInt(10, message.tokensIn());
            ps.setInt(11, message.tokensOut());
            ps.executeUpdate();
            return lastInsertRowId();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to save qa message", e);
        }
    }

    @Override
    public synchronized List<QaMessageRecord> listQaMessages(String bvid, int limit) {
        int lim = limit <= 0 ? 20 : limit;
        boolean filterBvid = bvid != null && !bvid.isBlank();
        String sql = filterBvid
                ? "SELECT id, bvid, query, answer, refused, degraded, citation_valid, citations_json, intent, latency_ms, tokens_in, tokens_out, created_at FROM qa_messages WHERE bvid = ? ORDER BY id DESC LIMIT ?"
                : "SELECT id, bvid, query, answer, refused, degraded, citation_valid, citations_json, intent, latency_ms, tokens_in, tokens_out, created_at FROM qa_messages ORDER BY id DESC LIMIT ?";
        List<QaMessageRecord> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (filterBvid) {
                ps.setString(1, bvid.trim());
                ps.setInt(2, lim);
            } else {
                ps.setInt(1, lim);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new QaMessageRecord(
                            rs.getLong("id"),
                            rs.getString("bvid"),
                            rs.getString("query"),
                            rs.getString("answer"),
                            rs.getInt("refused") == 1,
                            rs.getInt("degraded") == 1,
                            rs.getInt("citation_valid") == 1,
                            rs.getString("citations_json"),
                            rs.getString("intent"),
                            rs.getDouble("latency_ms"),
                            rs.getInt("tokens_in"),
                            rs.getInt("tokens_out"),
                            rs.getString("created_at")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list qa messages", e);
        }
        // 按时间正序返回，方便前端对话流从上到下展示
        java.util.Collections.reverse(list);
        return list;
    }

    private WeaknessRecord loadWeaknessById(long id) throws SQLException {
        String sql = "SELECT id, course_id, topic, question, user_answer, expected_points, status, wrong_count, evidence_chunk_id, jump_url, updated_at FROM weakness_memory WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapWeakness(rs);
                }
                throw new SQLException("Weakness record not found: " + id);
            }
        }
    }

    private static WeaknessRecord mapWeakness(ResultSet rs) throws SQLException {
        long rawChunk = rs.getLong("evidence_chunk_id");
        Long chunkId = rs.wasNull() ? null : rawChunk;
        return new WeaknessRecord(
                rs.getLong("id"),
                rs.getLong("course_id"),
                rs.getString("topic"),
                rs.getString("question"),
                rs.getString("user_answer"),
                rs.getString("expected_points"),
                rs.getString("status"),
                rs.getInt("wrong_count"),
                chunkId,
                rs.getString("jump_url"),
                rs.getString("updated_at")
        );
    }

    @Override
    public synchronized void logTrace(
            String taskType,
            String query,
            List<Long> retrievedIds,
            boolean degraded,
            boolean citationValid,
            double latencyMs
    ) {
        logTrace(taskType, query, retrievedIds, degraded, citationValid, latencyMs, 0, 0);
    }

    @Override
    public synchronized void logTrace(
            String taskType,
            String query,
            List<Long> retrievedIds,
            boolean degraded,
            boolean citationValid,
            double latencyMs,
            int tokensIn,
            int tokensOut
    ) {
        String sql = """
                INSERT INTO agent_traces (task_type, query, retrieved_ids, degraded, citation_valid, latency_ms, tokens_in, tokens_out)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, taskType);
            ps.setString(2, query);
            ps.setString(3, retrievedIds == null ? "[]" : retrievedIds.toString());
            ps.setInt(4, degraded ? 1 : 0);
            ps.setInt(5, citationValid ? 1 : 0);
            ps.setDouble(6, Math.round(latencyMs * 100.0) / 100.0);
            ps.setInt(7, tokensIn);
            ps.setInt(8, tokensOut);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to write agent trace", e);
        }
    }

    @Override
    public synchronized long countChunks() {
        return querySingleLong("SELECT COUNT(*) FROM chunks");
    }

    @Override
    public synchronized long countTraces() {
        return querySingleLong("SELECT COUNT(*) FROM agent_traces");
    }

    private long lastInsertRowId() throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT last_insert_rowid()")) {
            if (rs.next()) {
                return rs.getLong(1);
            }
            throw new SQLException("Failed to fetch last_insert_rowid()");
        }
    }

    private long querySingleLong(String sql) {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to execute count query: " + sql, e);
        }
    }

    public Path getDbPath() {
        return dbPath;
    }

    @PreDestroy
    @Override
    public synchronized void close() {
        try {
            if (conn != null && !conn.isClosed()) {
                conn.close();
            }
        } catch (SQLException ignored) {
            // ignore close error
        }
    }
}
