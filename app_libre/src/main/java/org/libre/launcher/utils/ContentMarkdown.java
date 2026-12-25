package org.libre.launcher.utils;

import org.libre.launcher.RustManifestParser;

public final class ContentMarkdown {
    private ContentMarkdown() {}

    public static String toHtml(String markdown) {
        if (markdown == null || markdown.isEmpty()) return "";
        return RustManifestParser.markdownToHtml(markdown);
    }
}
