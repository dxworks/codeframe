package org.dxworks.codeframe.analyzer;

import org.dxworks.codeframe.model.Analysis;
import org.treesitter.TSInputEncoding;
import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

public abstract class TreeSitterAnalyzer implements LanguageAnalyzer {
    private final TSLanguage tsLanguage;

    protected TreeSitterAnalyzer(TSLanguage tsLanguage) {
        this.tsLanguage = tsLanguage;
    }

    @Override
    public final Analysis analyze(String filePath, String sourceCode) {
        return analyze(filePath, sourceCode, () -> false);
    }

    public final Analysis analyze(String filePath, String sourceCode, BooleanSupplier cancelled) {
        checkCancellation(cancelled);
        return analyzeWithCancellation(filePath, new TreeSitterSource(sourceCode), cancelled);
    }

    protected Analysis analyzeWithCancellation(String filePath, TreeSitterSource source, BooleanSupplier cancelled) {
        return analyze(filePath, source, parse(source, cancelled));
    }

    protected abstract Analysis analyze(String filePath, TreeSitterSource source, TSNode rootNode);

    protected final TSNode parse(TreeSitterSource source, BooleanSupplier cancelled) {
        TSParser parser = new TSParser();
        if (!parser.setLanguage(tsLanguage)) {
            throw new IllegalStateException("Tree-sitter rejected the language");
        }
        checkCancellation(cancelled);
        byte[] sourceBytes = source.utf8();
        byte[] buffer = new byte[4096];
        TSTree tree = parser.parseWithOptions(buffer, null, (target, offset, position) -> {
            int length = Math.min(target.length, sourceBytes.length - offset);
            if (length <= 0) {
                return 0;
            }
            System.arraycopy(sourceBytes, offset, target, 0, length);
            return length;
        }, TSInputEncoding.TSInputEncodingUTF8, state -> cancelled.getAsBoolean());
        if (tree == null) {
            parser.reset();
            throw new CancellationException("Tree-sitter parse cancelled");
        }
        checkCancellation(cancelled);
        return tree.getRootNode();
    }

    private static void checkCancellation(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("Tree-sitter parse cancelled");
        }
    }

    protected static int countErrorNodes(TSNode node) {
        if (node == null || node.isNull()) {
            return 0;
        }
        int errors = ("ERROR".equals(node.getType()) || "MISSING".equals(node.getType())) ? 1 : 0;
        for (int i = 0; i < node.getChildCount(); i++) {
            errors += countErrorNodes(node.getChild(i));
        }
        return errors;
    }
}
