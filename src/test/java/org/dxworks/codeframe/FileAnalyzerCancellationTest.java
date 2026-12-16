package org.dxworks.codeframe;

import org.dxworks.codeframe.model.FileAnalysis;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.treesitter.TSParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileAnalyzerCancellationTest {
    @TempDir
    Path input;

    @Test
    @Timeout(15)
    void cancelsRubyAtNativeProgressAndAnalyzesNextFile() throws IOException {
        FileAnalyzer analyzer = TestUtils.defaultFileAnalyzer();
        Path slow = Files.writeString(input.resolve("slow.rb"), "example_call(1)\n".repeat(4_000));
        AtomicBoolean sawNativeProgress = new AtomicBoolean();

        assertThrows(CancellationException.class, () -> analyzer.analyze(slow, Language.RUBY,
                () -> cancelDuringNativeParse(sawNativeProgress)));
        assertTrue(sawNativeProgress.get());

        // Verify byte offsets across reader chunks in the next parse.
        String nextSource = "# Client: 𠮷田\n".repeat(1_024) + "class Example\nend\n";
        Path next = Files.writeString(input.resolve("next.rb"), nextSource);
        FileAnalysis result = (FileAnalysis) analyzer.analyze(next, Language.RUBY);
        assertEquals("Example", result.types.get(0).name);
    }

    private static boolean cancelDuringNativeParse(AtomicBoolean sawNativeProgress) {
        // Request cancellation only inside the JNI callback so Java preflight or cleanup checks cannot satisfy this test.
        boolean inNativeParser = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.isNativeMethod() && frame.getClassName().equals(TSParser.class.getName())));
        if (inNativeParser) {
            sawNativeProgress.set(true);
        }
        return inNativeParser;
    }
}
