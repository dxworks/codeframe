package org.dxworks.codeframe;

import org.dxworks.codeframe.analyzer.*;
import org.dxworks.codeframe.analyzer.cobol.COBOLAnalyzer;
import org.dxworks.codeframe.analyzer.cobol.CobolCopybookRepository;
import org.dxworks.codeframe.analyzer.markdown.MarkdownAnalyzer;
import org.dxworks.codeframe.analyzer.sql.SQLAnalyzer;
import org.dxworks.codeframe.analyzer.xml.XmlAnalyzer;
import org.dxworks.codeframe.analyzer.yaml.YamlAnalyzer;
import org.dxworks.codeframe.model.Analysis;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

public final class FileAnalyzer {

    private final Map<Language, LanguageAnalyzer> analyzers;

    public FileAnalyzer(CodeframeConfig config, CobolCopybookRepository cobolCopybooks) {
        Collection<File> copybooks = cobolCopybooks == null ? List.of() : cobolCopybooks.copyFiles();
        Map<Language, LanguageAnalyzer> analyzers = new EnumMap<>(Language.class);
        for (Language language : config.enabledLanguages()) {
            analyzers.put(language, createAnalyzer(language, config.isHideSqlTableColumns(), copybooks));
        }
        this.analyzers = Collections.unmodifiableMap(analyzers);
    }

    public Analysis analyze(Path filePath, Language language) throws IOException {
        return analyze(filePath, language, () -> false);
    }

    Analysis analyze(Path filePath, Language language, BooleanSupplier cancelled) throws IOException {
        LanguageAnalyzer analyzer = analyzers.get(language);
        if (analyzer == null) {
            throw new IllegalStateException("No analyzer available for: " + language);
        }

        checkCancellation(cancelled);
        String sourceCode = SourceCodeReader.read(filePath);
        checkCancellation(cancelled);
        if (analyzer instanceof TreeSitterAnalyzer treeSitter) {
            return treeSitter.analyze(filePath.toString(), sourceCode, cancelled);
        }
        return analyzer.analyze(filePath.toString(), sourceCode);
    }

    private static void checkCancellation(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("File analysis cancelled");
        }
    }

    private static LanguageAnalyzer createAnalyzer(
            Language lang,
            boolean hideSqlTableColumns,
            Collection<File> cobolCopybooks) {
        return switch (lang) {
            case JAVA -> new JavaAnalyzer();
            case JAVASCRIPT -> new JavaScriptAnalyzer();
            case TYPESCRIPT -> new TypeScriptAnalyzer();
            case PYTHON -> new PythonAnalyzer();
            case CSHARP -> new CSharpAnalyzer();
            case C -> new CAnalyzer();
            case CPP -> new CppAnalyzer();
            case PHP -> new PHPAnalyzer();
            case SQL -> new SQLAnalyzer(hideSqlTableColumns);
            case COBOL -> new COBOLAnalyzer(cobolCopybooks);
            case RUBY -> new RubyAnalyzer();
            case RUST -> new RustAnalyzer();
            case MARKDOWN -> new MarkdownAnalyzer();
            case XML -> new XmlAnalyzer();
            case YAML -> new YamlAnalyzer();
        };
    }

    public Map<Language, LanguageAnalyzer> enabledAnalyzers() {
        return analyzers;
    }
}
