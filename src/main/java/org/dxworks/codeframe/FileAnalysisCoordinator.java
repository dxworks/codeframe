package org.dxworks.codeframe;

import org.dxworks.codeframe.model.Analysis;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class FileAnalysisCoordinator {
    private static final long WORKER_EXIT_GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    @FunctionalInterface
    interface Analyzer {
        Analysis analyze(Path file, Language language, BooleanSupplier cancelled) throws IOException;
    }

    private record FileTask(Path file, Language language, long deadline) {
        long remainingNanos() {
            return deadline - System.nanoTime();
        }
    }

    private record Outcome(Analysis analysis, Exception error, long finishedAt) {}

    static int analyze(List<Path> files, CodeframeConfig config, Analyzer analyzer, JsonlSink sink)
            throws IOException, InterruptedException {
        if (files.isEmpty()) {
            return 0;
        }
        int workerCount = Math.min(config.getAnalysisWorkers(), files.size());
        int threadLimit = workerCount < files.size() ? workerCount + 1 : workerCount;
        ExecutorService workers = Executors.newFixedThreadPool(threadLimit, task -> {
            Thread thread = new Thread(task, "codeframe-analysis");
            thread.setDaemon(true);
            return thread;
        });
        ExecutorCompletionService<Outcome> completed = new ExecutorCompletionService<>(workers);
        Map<Future<Outcome>, FileTask> active = new LinkedHashMap<>();
        // The completion service enqueues a cancelled task only after its worker returns.
        Set<Future<Outcome>> waitingForExit = new HashSet<>();
        long budgetNanos = TimeUnit.SECONDS.toNanos(config.getAnalysisTimeoutSeconds());
        String timeoutMessage = "File analysis timed out after " + config.getAnalysisTimeoutSeconds() + "s";
        int nextFile = 0;
        int successes = 0;

        try {
            while (nextFile < files.size() || !active.isEmpty()) {
                while (nextFile < files.size() && active.size() < workerCount
                        && active.size() + waitingForExit.size() < threadLimit) {
                    Path file = files.get(nextFile++);
                    Language language = Language.detectFor(file).orElseThrow();
                    System.out.println("[" + nextFile + "/" + files.size() + "] Analyzing "
                            + language.getName() + ": " + file.getFileName());
                    FileTask task = new FileTask(file, language, System.nanoTime() + budgetNanos);
                    active.put(completed.submit(() -> runAnalysis(analyzer, task)), task);
                }

                if (active.isEmpty()) {
                    if (awaitWorkerExit(completed, waitingForExit)) {
                        continue;
                    }
                    for (Path file : files.subList(nextFile, files.size())) {
                        writeError(sink, file, Language.detectFor(file).orElseThrow(),
                                "File analysis skipped because all workers are occupied by timed-out files");
                    }
                    break;
                }

                // Every task has the same budget, so submission order is deadline order.
                Map.Entry<Future<Outcome>, FileTask> oldest = active.entrySet().iterator().next();
                long remaining = oldest.getValue().remainingNanos();
                Future<Outcome> finished = remaining > 0 ? completed.poll(remaining, TimeUnit.NANOSECONDS) : null;
                if (finished != null) {
                    FileTask task = active.remove(finished);
                    if (task != null) {
                        successes += writeOutcome(sink, task, finished, timeoutMessage);
                    } else {
                        waitingForExit.remove(finished);
                    }
                    continue;
                }

                Future<Outcome> expired = oldest.getKey();
                FileTask task = active.remove(expired);
                if (expired.cancel(true)) {
                    waitingForExit.add(expired);
                    writeError(sink, task.file(), task.language(), timeoutMessage);
                } else {
                    successes += writeOutcome(sink, task, expired, timeoutMessage);
                }
            }
            return successes;
        } finally {
            workers.shutdownNow();
        }
    }

    private static boolean awaitWorkerExit(ExecutorCompletionService<Outcome> completed,
                                           Set<Future<Outcome>> waitingForExit) throws InterruptedException {
        // Give interrupted workers a brief chance to return before skipping pending files.
        long deadline = System.nanoTime() + WORKER_EXIT_GRACE_NANOS;
        Future<Outcome> exited;
        while ((exited = completed.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) != null) {
            if (waitingForExit.remove(exited)) {
                return true;
            }
        }
        return false;
    }

    private static Outcome runAnalysis(Analyzer analyzer, FileTask task) {
        try {
            Analysis analysis = analyzer.analyze(task.file(), task.language(),
                    () -> Thread.currentThread().isInterrupted() || task.remainingNanos() <= 0);
            return new Outcome(analysis, null, System.nanoTime());
        } catch (Exception e) {
            return new Outcome(null, e, System.nanoTime());
        }
    }

    private static int writeOutcome(JsonlSink sink, FileTask task, Future<Outcome> finished, String timeoutMessage)
            throws IOException, InterruptedException {
        Outcome outcome;
        try {
            outcome = finished.get();
        } catch (ExecutionException e) {
            writeError(sink, task.file(), task.language(), errorMessage(e.getCause()));
            return 0;
        }
        if (outcome.finishedAt() - task.deadline() >= 0) {
            writeError(sink, task.file(), task.language(), timeoutMessage);
            return 0;
        }
        if (outcome.error() != null) {
            writeError(sink, task.file(), task.language(), errorMessage(outcome.error()));
            return 0;
        }
        sink.writeAnalysis(outcome.analysis());
        return 1;
    }

    private static String errorMessage(Throwable error) {
        return Objects.toString(error.getMessage(), error.getClass().getSimpleName());
    }

    private static void writeError(JsonlSink sink, Path file, Language language, String message) throws IOException {
        sink.writeError(file, language.getName(), message);
        System.err.println("  Error analyzing " + file.getFileName() + ": " + message);
    }
}
