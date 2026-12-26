package com.bilistudy;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.config.StudyProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({StudyProperties.class, LlmProperties.class})
public class BiliStudyApplication {

    public static void main(String[] args) {
        SpringApplication.run(BiliStudyApplication.class, args);
    }
}
