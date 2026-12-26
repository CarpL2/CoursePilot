package com.bilistudy.ingest;

import com.bilistudy.model.SyllabusItem;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 考纲与 PPT 讲义解析器：支持 PDF（逐页保留 P{page} 页码）及 Markdown / TXT。
 */
public final class SyllabusParser {

    private static final Pattern MD_HEADING_PATTERN = Pattern.compile("^#{1,6}\\s+(.+)$");
    private static final Pattern LIST_ITEM_PATTERN = Pattern.compile("^(?:[-*+]|\\d+[.)、])\\s+(.+)$");

    private SyllabusParser() {
    }

    public static List<SyllabusItem> parseFile(Path path) throws IOException {
        String name = path.getFileName().toString();
        if (name.toLowerCase().endsWith(".pdf")) {
            return parsePdfBytes(Files.readAllBytes(path), name);
        }
        String text = Files.readString(path, StandardCharsets.UTF_8);
        return parseMarkdownOrText(text, name);
    }

    public static List<SyllabusItem> parsePdfBytes(byte[] pdfBytes, String sourceFile) throws IOException {
        if (pdfBytes == null || pdfBytes.length == 0) {
            return List.of();
        }
        List<SyllabusItem> items = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            int totalPages = doc.getNumberOfPages();
            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(doc);
                if (pageText == null || pageText.isBlank()) {
                    continue;
                }
                String pageRef = "P" + page;
                List<SyllabusItem> pageItems = extractItemsFromBlock(pageText, sourceFile, pageRef);
                items.addAll(pageItems);
            }
        }
        return items;
    }

    public static List<SyllabusItem> parseMarkdownOrText(String content, String sourceFile) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String normalized = content.startsWith("\uFEFF") ? content.substring(1) : content;
        String[] lines = normalized.split("\\r?\\n");
        List<SyllabusItem> items = new ArrayList<>();
        String currentSection = "全文";

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith(">") || line.equals("---")) {
                continue;
            }
            Matcher heading = MD_HEADING_PATTERN.matcher(line);
            if (heading.matches()) {
                currentSection = heading.group(1).trim();
                continue;
            }
            Matcher listMatcher = LIST_ITEM_PATTERN.matcher(line);
            String cleaned = listMatcher.matches() ? listMatcher.group(1).trim() : line;
            SyllabusItem item = splitTopicAndDetail(cleaned, sourceFile, currentSection);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    private static List<SyllabusItem> extractItemsFromBlock(String pageText, String sourceFile, String pageRef) {
        String[] lines = pageText.split("\\r?\\n");
        List<SyllabusItem> items = new ArrayList<>();
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.length() < 2) {
                continue;
            }
            Matcher listMatcher = LIST_ITEM_PATTERN.matcher(line);
            String cleaned = listMatcher.matches() ? listMatcher.group(1).trim() : line;
            SyllabusItem item = splitTopicAndDetail(cleaned, sourceFile, pageRef);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    private static SyllabusItem splitTopicAndDetail(String text, String sourceFile, String pageRef) {
        String clean = text.replaceAll("\\*\\*", "").trim();
        if (clean.length() < 2) {
            return null;
        }
        int colonIdx = clean.indexOf('：');
        if (colonIdx < 0) {
            colonIdx = clean.indexOf(':');
        }
        if (colonIdx > 1 && colonIdx < Math.min(clean.length() - 1, 40)) {
            String topic = clean.substring(0, colonIdx).trim();
            String detail = clean.substring(colonIdx + 1).trim();
            return SyllabusItem.of(sourceFile, pageRef, topic, detail);
        }
        return SyllabusItem.of(sourceFile, pageRef, clean, clean);
    }
}
