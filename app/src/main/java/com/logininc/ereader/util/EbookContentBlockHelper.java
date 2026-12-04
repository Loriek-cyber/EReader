package com.logininc.ereader.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Encodes and decodes structured EPUB chapter blocks (prose text, inline illustrations,
 * and clickable internal chapter links) inside Chapter content strings, and normalizes ZIP paths.
 */
public final class EbookContentBlockHelper {

    public static final String IMG_PREFIX = "[[ER_IMG:";
    public static final String LINK_PREFIX = "[[ER_LINK:";
    public static final String TOKEN_SUFFIX = "]]";

    public static final class Block {
        public enum Type {
            TEXT,
            IMAGE,
            CHAPTER_LINK
        }

        @NonNull
        public final Type type;
        @NonNull
        public final String primary;
        @NonNull
        public final String secondary;
        public final int startCharOffset;

        public Block(
                @NonNull Type type,
                @NonNull String primary,
                @NonNull String secondary,
                int startCharOffset
        ) {
            this.type = type;
            this.primary = primary;
            this.secondary = secondary;
            this.startCharOffset = Math.max(0, startCharOffset);
        }
    }

    private EbookContentBlockHelper() {
    }

    public static boolean hasRichBlocks(@Nullable String contentText) {
        return contentText != null
                && (contentText.contains(IMG_PREFIX) || contentText.contains(LINK_PREFIX));
    }

    @NonNull
    public static List<Block> parseBlocks(@Nullable String contentText) {
        List<Block> blocks = new ArrayList<>();
        if (contentText == null || contentText.isEmpty()) {
            return blocks;
        }
        int len = contentText.length();
        int cursor = 0;
        StringBuilder textBuf = new StringBuilder();
        int pendingTextStart = -1;
        boolean pendingEmptyLine = false;

        while (cursor <= len) {
            int nl = contentText.indexOf('\n', cursor);
            int lineEnd = nl >= 0 ? nl : len;
            String trimmed = contentText.substring(cursor, lineEnd).trim();

            if (trimmed.startsWith(IMG_PREFIX)
                    && trimmed.endsWith(TOKEN_SUFFIX)
                    && trimmed.length() > IMG_PREFIX.length() + TOKEN_SUFFIX.length()) {
                if (textBuf.length() > 0) {
                    blocks.add(new Block(Block.Type.TEXT, textBuf.toString(), "", Math.max(0, pendingTextStart)));
                    textBuf.setLength(0);
                }
                pendingTextStart = -1;
                pendingEmptyLine = false;
                String key = trimmed.substring(IMG_PREFIX.length(), trimmed.length() - TOKEN_SUFFIX.length()).trim();
                if (!key.isEmpty()) {
                    blocks.add(new Block(Block.Type.IMAGE, key, "", cursor));
                }
            } else if (trimmed.startsWith(LINK_PREFIX)
                    && trimmed.endsWith(TOKEN_SUFFIX)
                    && trimmed.length() > LINK_PREFIX.length() + TOKEN_SUFFIX.length()) {
                if (textBuf.length() > 0) {
                    blocks.add(new Block(Block.Type.TEXT, textBuf.toString(), "", Math.max(0, pendingTextStart)));
                    textBuf.setLength(0);
                }
                pendingTextStart = -1;
                pendingEmptyLine = false;
                String payload = trimmed.substring(LINK_PREFIX.length(), trimmed.length() - TOKEN_SUFFIX.length());
                int pipe = payload.indexOf('|');
                if (pipe > 0) {
                    String href = payload.substring(0, pipe).trim();
                    String label = payload.substring(pipe + 1).trim();
                    if (label.isEmpty()) {
                        label = href;
                    }
                    if (!href.isEmpty()) {
                        blocks.add(new Block(Block.Type.CHAPTER_LINK, href, label, cursor));
                    }
                }
            } else if (trimmed.isEmpty()) {
                if (textBuf.length() > 0) {
                    pendingEmptyLine = true;
                }
            } else {
                if (pendingTextStart < 0) {
                    pendingTextStart = cursor;
                } else if (pendingEmptyLine) {
                    textBuf.append("\n\n");
                } else {
                    textBuf.append('\n');
                }
                pendingEmptyLine = false;
                textBuf.append(trimmed);
            }

            if (nl < 0) {
                break;
            }
            cursor = nl + 1;
        }

        if (textBuf.length() > 0) {
            blocks.add(new Block(Block.Type.TEXT, textBuf.toString(), "", Math.max(0, pendingTextStart)));
        }
        return blocks;
    }

    public static int estimateReadableUnits(@Nullable String contentText) {
        if (contentText == null || contentText.isEmpty()) {
            return 0;
        }
        if (!hasRichBlocks(contentText)) {
            return contentText.length();
        }
        int units = 0;
        for (Block block : parseBlocks(contentText)) {
            if (block.type == Block.Type.IMAGE) {
                units += 1800;
            } else if (block.type == Block.Type.CHAPTER_LINK) {
                units += block.secondary.length();
            } else {
                units += block.primary.length();
            }
        }
        return units;
    }

    @NonNull
    public static String normalizeZipPath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "";
        }
        String decoded = decodePercentUtf8(rawPath).replace('\\', '/').trim();
        Deque<String> stack = new ArrayDeque<>();
        int start = 0;
        int len = decoded.length();
        while (start <= len) {
            int slash = decoded.indexOf('/', start);
            int end = slash >= 0 ? slash : len;
            String seg = decoded.substring(start, end);
            if (!seg.isEmpty() && !".".equals(seg)) {
                if ("..".equals(seg)) {
                    if (!stack.isEmpty()) {
                        stack.removeLast();
                    }
                } else {
                    stack.addLast(seg);
                }
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        if (stack.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String seg : stack) {
            if (out.length() > 0) {
                out.append('/');
            }
            out.append(seg);
        }
        return out.toString();
    }

    @NonNull
    public static String resolveRelativePath(@Nullable String baseFileOrDir, @Nullable String relativeHref) {
        String rel = relativeHref != null ? relativeHref.trim() : "";
        if (rel.isEmpty()) {
            return normalizeZipPath(baseFileOrDir);
        }
        if (rel.startsWith("/")) {
            return normalizeZipPath(rel);
        }
        String normBase = normalizeZipPath(baseFileOrDir);
        if (normBase.isEmpty()) {
            return normalizeZipPath(rel);
        }
        String baseDir;
        if (baseFileOrDir != null && baseFileOrDir.trim().endsWith("/")) {
            baseDir = normBase + "/";
        } else {
            int lastSlash = normBase.lastIndexOf('/');
            baseDir = lastSlash >= 0 ? normBase.substring(0, lastSlash + 1) : "";
        }
        return normalizeZipPath(baseDir + rel);
    }

    @NonNull
    private static String decodePercentUtf8(@NonNull String input) {
        if (input.indexOf('%') < 0) {
            return input;
        }
        ByteArrayOutputStream raw = new ByteArrayOutputStream(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '%' && i + 2 < input.length()) {
                int hi = Character.digit(input.charAt(i + 1), 16);
                int lo = Character.digit(input.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    raw.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            raw.write(utf8, 0, utf8.length);
        }
        return raw.toString(StandardCharsets.UTF_8);
    }
}
