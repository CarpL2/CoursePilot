package com.bilistudy.storage;

import com.bilistudy.config.StudyProperties;
import com.bilistudy.model.Chunk;
import com.bilistudy.model.SearchHit;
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
                CREATE TABLE IF NOT EXISTS agent_traces (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    task_type TEXT NOT NULL,
                    query TEXT NOT NULL,
                    retrieved_ids TEXT DEFAULT '[]',
                    degraded INTEGER DEFAULT 0,
                    citation_valid INTEGER DEFAULT 1,
                    latency_ms REAL DEFAULT 0,
                    created_at TEXT DEFAULT (datetime('now'))
                )
                """
        };
        try (Statement stmt = conn.createStatement()) {
            for (String sql : statements) {
                stmt.execute(sql);
            }
        }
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

        List<SearchHit> hits = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            int idx = 1;
            ps.setString(idx++, ftsQuery.expression());
            if (filterByBvid) {
                ps.setString(idx++, bvid);
            }
            ps.setInt(idx, topK);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long chunkId = rs.getLong("chunk_id");
                    String hitBvid = rs.getString("bvid");
                    int partIndex = rs.getInt("part_index");
                    double startSec = rs.getDouble("start_sec");
                    double endSec = rs.getDouble("end_sec");
                    String childText = rs.getString("child_text");
                    String childRawText = rs.getString("child_raw_text");
                    String parentText = rs.getString("parent_text");
                    double score = Math.round((-rs.getDouble("raw_bm25")) * 10000.0) / 10000.0;

                    String childLower = childText.toLowerCase(Locale.ROOT);
                    List<String> matched = new ArrayList<>();
                    for (String term : ftsQuery.terms()) {
                        if (childLower.contains(term.toLowerCase(Locale.ROOT))) {
                            matched.add(term);
                        }
                    }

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
    public synchronized void logTrace(
            String taskType,
            String query,
            List<Long> retrievedIds,
            boolean degraded,
            boolean citationValid,
            double latencyMs
    ) {
        String sql = """
                INSERT INTO agent_traces (task_type, query, retrieved_ids, degraded, citation_valid, latency_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, taskType);
            ps.setString(2, query);
            ps.setString(3, retrievedIds == null ? "[]" : retrievedIds.toString());
            ps.setInt(4, degraded ? 1 : 0);
            ps.setInt(5, citationValid ? 1 : 0);
            ps.setDouble(6, Math.round(latencyMs * 100.0) / 100.0);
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
