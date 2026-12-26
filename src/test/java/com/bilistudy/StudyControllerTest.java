package com.bilistudy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StudyControllerTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("bilistudy.db-path", () -> tempDir.resolve("web-test.db").toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void testHealthIngestAndSearchFlow() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ok")));

        String body = """
                {
                  "bvid": "BV1WEBTEST",
                  "courseTitle": "SDD 实战",
                  "partIndex": 1,
                  "videoTitle": "P1 概念介绍",
                  "srtContent": "1\\n00:00:10,000 --> 00:00:20,000\\n每天都在使用 web coding 来写代码\\n",
                  "usePolish": true
                }
                """;

        mockMvc.perform(post("/api/ingest/srt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawSegmentCount", is(1)))
                .andExpect(jsonPath("$.polishReplacements['Vibe Coding']", is(1)));

        mockMvc.perform(get("/api/search")
                        .param("q", "Vibe Coding")
                        .param("bvid", "BV1WEBTEST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].jumpUrl", is("https://www.bilibili.com/video/BV1WEBTEST?p=1&t=10")))
                .andExpect(jsonPath("$[0].childText", containsString("Vibe Coding")))
                .andExpect(jsonPath("$[0].childRawText", containsString("web coding")));

        mockMvc.perform(get("/api/courses"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].bvid", is("BV1WEBTEST")));

        mockMvc.perform(get("/api/weaknesses").param("bvid", "BV1WEBTEST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }
}
