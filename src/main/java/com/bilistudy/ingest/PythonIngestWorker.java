package com.bilistudy.ingest;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Python 音视频摄取 Sidecar 调度器（基于 ProcessBuilder）。
 * 负责调用 scripts/verify_bili.py（yt-dlp 元数据/AI 字幕）与 scripts/transcribe_local.py（Whisper 降级），
 * 与 Java 主服务仅通过标准 JSON/SRT 文件交换数据。
 */
@Component
public class PythonIngestWorker {

    public record WorkerResult(int exitCode, String output, boolean timedOut) {
        public boolean isSuccess() {
            return !timedOut && exitCode == 0;
        }
    }

    public WorkerResult fetchBilibiliMetadataAndSubs(String url, Path cookiesPath, Duration timeout) {
        return fetchBilibiliMetadataAndSubs(url, cookiesPath, null, timeout);
    }

    public WorkerResult fetchBilibiliMetadataAndSubs(String url, Path cookiesPath, Path outDir, Duration timeout) {
        return fetchBilibiliMetadataAndSubs(url, cookiesPath, outDir, 1, timeout);
    }

    public WorkerResult fetchBilibiliMetadataAndSubs(
            String url,
            Path cookiesPath,
            Path outDir,
            int maxParts,
            Duration timeout
    ) {
        Path pythonExe = resolvePythonExecutable();
        List<String> cmd = new ArrayList<>();
        cmd.add(pythonExe.toString());
        cmd.add("scripts/verify_bili.py");
        cmd.add(url);
        if (cookiesPath != null && Files.exists(cookiesPath)) {
            cmd.add("--cookies");
            cmd.add(cookiesPath.toString());
        }
        if (outDir != null) {
            cmd.add("--out");
            cmd.add(outDir.toString());
        }
        if (maxParts != 1) {
            cmd.add("--max-parts");
            cmd.add(String.valueOf(Math.max(0, maxParts)));
        }
        return execute(cmd, timeout != null ? timeout : Duration.ofMinutes(3));
    }

    /**
     * 当 B 站课程无 AI 字幕时，降级下载音频并调用本地 faster-whisper 生成 JSON 字幕。
     */
    public WorkerResult transcribeWithWhisperFallback(String url, Path cookiesPath, Path outDir, Duration timeout) {
        Path pythonExe = resolvePythonExecutable();
        List<String> cmd = new ArrayList<>();
        cmd.add(pythonExe.toString());
        cmd.add("scripts/verify_bili.py");
        cmd.add(url);
        cmd.add("--whisper-only");
        if (cookiesPath != null && Files.exists(cookiesPath)) {
            cmd.add("--cookies");
            cmd.add(cookiesPath.toString());
        }
        if (outDir != null) {
            cmd.add("--out");
            cmd.add(outDir.toString());
        }
        return execute(cmd, timeout != null ? timeout : Duration.ofMinutes(10));
    }

    public WorkerResult execute(List<String> command, Duration timeout) {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.environment().put("PYTHONUTF8", "1");
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        pb.redirectErrorStream(true);
        try {
            Process proc = pb.start();
            StringBuilder output = new StringBuilder();
            Thread reader = Thread.ofVirtual().start(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        output.append(line).append('\n');
                    }
                } catch (IOException ignored) {
                    // ignore stream close
                }
            });

            boolean finished = proc.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(1000);
                return new WorkerResult(-1, output.toString(), true);
            }
            reader.join(2000);
            return new WorkerResult(proc.exitValue(), output.toString(), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new WorkerResult(-1, "Interrupted: " + e.getMessage(), true);
        } catch (IOException e) {
            return new WorkerResult(-1, "Failed to start worker process: " + e.getMessage(), false);
        }
    }

    static Path resolvePythonExecutable() {
        Path winVenv = Path.of(".venv", "Scripts", "python.exe");
        if (Files.exists(winVenv)) {
            return winVenv;
        }
        Path unixVenv = Path.of(".venv", "bin", "python");
        if (Files.exists(unixVenv)) {
            return unixVenv;
        }
        return Path.of("python");
    }
}
