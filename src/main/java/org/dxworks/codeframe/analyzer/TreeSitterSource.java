package org.dxworks.codeframe.analyzer;

import java.nio.charset.StandardCharsets;

/** Source text and its UTF-8 bytes for one file analysis. */
public final class TreeSitterSource {
    private final String text;
    private final byte[] utf8;

    TreeSitterSource(String text) {
        this.text = text;
        this.utf8 = text.getBytes(StandardCharsets.UTF_8);
    }

    public String text() {
        return text;
    }

    byte[] utf8() {
        return utf8;
    }
}
