package com.bilistudy;

import com.bilistudy.ingest.SyllabusParser;
import com.bilistudy.model.AlignmentRecord;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.storage.SqliteStudyRepository;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SyllabusParserAndStorageTest {

    @Test
    void testParseMarkdownSyllabusPreservesSections() {
        String md = """
                # 第一章 软件工程范式
                - **Vibe Coding**：凭感觉与大模型对话式编程的局限性
                - **SDD**：规范驱动编程的核心流程

                ## 第二章 持久化
                1. Redis RDB 与 AOF 对比
                """;
        List<SyllabusItem> items = SyllabusParser.parseMarkdownOrText(md, "exam.md");
        assertThat(items).hasSize(3);
        assertThat(items.get(0).pageRef()).isEqualTo("第一章 软件工程范式");
        assertThat(items.get(0).topic()).isEqualTo("Vibe Coding");
        assertThat(items.get(0).detail()).contains("局限性");
        assertThat(items.get(2).pageRef()).isEqualTo("第二章 持久化");
        assertThat(items.get(2).topic()).contains("Redis RDB");
    }

    @Test
    void testParseRealPdfBytesPreservesPageRefs() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

            PDPage p1 = new PDPage();
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(font, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("1. SDD: Spec Driven Development fundamentals");
                cs.endText();
            }

            PDPage p2 = new PDPage();
            doc.addPage(p2);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p2)) {
                cs.beginText();
                cs.setFont(font, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("2. MVCC: Snapshot isolation and undo logs");
                cs.endText();
            }

            doc.save(out);
            pdfBytes = out.toByteArray();
        }

        List<SyllabusItem> items = SyllabusParser.parsePdfBytes(pdfBytes, "os-syllabus.pdf");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).pageRef()).isEqualTo("P1");
        assertThat(items.get(0).topic()).isEqualTo("SDD");
        assertThat(items.get(1).pageRef()).isEqualTo("P2");
        assertThat(items.get(1).topic()).isEqualTo("MVCC");
    }

    @Test
    void testSyllabusAlignmentAndGlossaryPersistence(@TempDir Path tempDir) {
        try (SqliteStudyRepository repo = new SqliteStudyRepository(tempDir.resolve("syllabus.db"))) {
            long cid = repo.upsertCourse("BV1SYL", "测试课程", 3600.0);
            List<SyllabusItem> saved = repo.replaceSyllabusItems(cid, "exam.md", List.of(
                    SyllabusItem.of("exam.md", "P1", "SDD", "规范驱动编程"),
                    SyllabusItem.of("exam.md", "P2", "MVCC", "多版本并发控制")
            ));
            assertThat(saved).hasSize(2);
            assertThat(repo.listSyllabusItems(cid)).hasSize(2);

            repo.replaceAlignments(cid, List.of(
                    new AlignmentRecord(null, saved.get(0).id(), null, 0.95, AlignmentRecord.VERDICT_MUST_WATCH, "重点讲解"),
                    new AlignmentRecord(null, saved.get(1).id(), null, 0.0, AlignmentRecord.VERDICT_NOT_COVERED, "本课未涉及")
            ));
            List<AlignmentRecord> alignments = repo.listAlignments(cid);
            assertThat(alignments).hasSize(2);
            assertThat(alignments.get(0).verdict()).isEqualTo(AlignmentRecord.VERDICT_MUST_WATCH);
            assertThat(alignments.get(1).verdict()).isEqualTo(AlignmentRecord.VERDICT_NOT_COVERED);

            repo.saveCourseGlossary(cid, "{\"Vibe Coding\":[\"web coding\"]}");
            assertThat(repo.loadCourseGlossary(cid)).contains("{\"Vibe Coding\":[\"web coding\"]}");
        }
    }
}
