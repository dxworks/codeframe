package org.dxworks.codeframe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class AppTimeoutTest {
    private record StalledAnalysis(Path file, Thread worker) {}

    @TempDir
    Path tempDir;

    @Test
    void recordsTimeoutAndFinishesWithResultsWhileExpiredWorkerIsStillRunning() throws Exception {
        CodeframeConfig config = prepareScan(2);
        Path input = tempDir.resolve("input");
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicReference<StalledAnalysis> stalled = new AtomicReference<>();
        Path output = tempDir.resolve("results.jsonl");
        List<JsonNode> records;

        try {
            App.scan(input, output, config, copybooks -> {
                FileAnalyzer analyzer = new FileAnalyzer(config, copybooks);
                return (file, language, cancelled) -> {
                    if (stalled.compareAndSet(null, new StalledAnalysis(file, Thread.currentThread()))) {
                        waitDespiteInterrupt(release, interrupted);
                        return analyzer.analyze(file, language);
                    }
                    return analyzer.analyze(file, language, cancelled);
                };
            });

            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            assertTrue(stalled.get().worker().isAlive());
            records = readOutput(output);
            assertEquals(4, records.size());
            assertEquals("run", records.get(0).path("kind").asText());
            JsonNode error = records.get(1);
            assertEquals("error", error.path("kind").asText());
            String timedOutFile = error.path("file").asText();
            assertEquals(stalled.get().file().toString(), timedOutFile);
            assertEquals("File analysis timed out after 1s", error.path("error").asText());
            JsonNode analysis = records.get(2);
            assertEquals(Set.of(input.resolve("input-0.rb").toString(), input.resolve("input-1.rb").toString()),
                    Set.copyOf(List.of(timedOutFile, analysis.path("filePath").asText())));
            assertEquals("Example", analysis.path("types").path(0).path("name").asText());
            assertDone(records.get(3), 1, 1);
        } finally {
            release.countDown();
            StalledAnalysis stalledAnalysis = stalled.get();
            if (stalledAnalysis != null) {
                stalledAnalysis.worker().join();
            }
        }

        assertEquals(records, readOutput(output));
    }

    @Test
    void reportsUnattemptedFileWhenBothWorkerThreadsStayOccupied() throws Exception {
        CodeframeConfig config = prepareScan(3);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(2);
        AtomicInteger attempts = new AtomicInteger();
        Path output = tempDir.resolve("results.jsonl");

        try {
            App.scan(tempDir.resolve("input"), output, config, copybooks -> (file, language, cancelled) -> {
                attempts.incrementAndGet();
                waitDespiteInterrupt(release, interrupted);
                throw new IOException("Analysis returned after its deadline");
            });

            List<JsonNode> records = readOutput(output);
            assertEquals(2, attempts.get());
            assertEquals(5, records.size());
            assertEquals("run", records.get(0).path("kind").asText());
            assertEquals(3L, records.subList(1, 4).stream().map(row -> row.path("file").asText()).distinct().count());
            assertEquals("File analysis timed out after 1s", records.get(1).path("error").asText());
            assertEquals("File analysis timed out after 1s", records.get(2).path("error").asText());
            assertEquals("File analysis skipped because all workers are occupied by timed-out files",
                    records.get(3).path("error").asText());
            assertDone(records.get(4), 0, 3);
        } finally {
            release.countDown();
        }
    }

    private CodeframeConfig prepareScan(int fileCount) throws IOException {
        Path input = Files.createDirectory(tempDir.resolve("input"));
        for (int i = 0; i < fileCount; i++) {
            Files.writeString(input.resolve("input-" + i + ".rb"), "class Example\nend\n");
        }
        Path config = tempDir.resolve("codeframe-config.yml");
        Files.writeString(config, "analysisTimeoutSeconds: 1\nanalysisWorkers: 1\n");
        return CodeframeConfig.load(config);
    }

    private static void waitDespiteInterrupt(CountDownLatch release, CountDownLatch interrupted) {
        while (true) {
            try {
                release.await();
                return;
            } catch (InterruptedException ignored) {
                interrupted.countDown();
            }
        }
    }

    private static List<JsonNode> readOutput(Path output) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        List<JsonNode> records = new ArrayList<>();
        for (String line : Files.readAllLines(output)) {
            records.add(mapper.readTree(line));
        }
        return records;
    }

    private static void assertDone(JsonNode record, int successes, int errors) {
        assertEquals("done", record.path("kind").asText());
        assertEquals(successes, record.path("files_analyzed").asInt(-1));
        assertEquals(errors, record.path("files_with_errors").asInt(-1));
    }
}
