package com.logininc.ereader.tts;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.logininc.ereader.util.EbookContentBlockHelper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java intelligent text preprocessor that converts EPUB/book chapter content into speakable
 * {@link TtsSegment}s with dialogue detection, Italian &amp; English abbreviation handling,
 * prosodic pause estimation, and exact character-offset mapping for reader highlighting and
 * tap-to-read.
 */
public final class BookTtsPreprocessor {

    /** Short pause after a clause boundary (comma, semicolon, colon, or mid-sentence attribution). */
    public static final long PAUSE_CLAUSE_MS = 180L;
    /** Standard pause after a sentence-ending punctuation mark. */
    public static final long PAUSE_SENTENCE_MS = 400L;
    /** Longer pause at the end of a paragraph. */
    public static final long PAUSE_PARAGRAPH_MS = 700L;
    /** Longest pause after a chapter title or standalone section heading. */
    public static final long PAUSE_HEADING_MS = 1000L;

    /** Soft ceiling for a single TTS segment before splitting on clause punctuation. */
    public static final int MAX_SEGMENT_CHARS = 260;

    private static final Pattern ISOLATED_PAGE_NUMBER_PATTERN = Pattern.compile(
            "^[\\s\\-—–•*·\\[\\(]*(?:(?:p|pp|pag|pagg|page|pages)\\.?\\s*)?\\d{1,5}[\\s\\-—–•*·\\]\\)]*$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern INLINE_FOOTNOTE_PATTERN = Pattern.compile(
            "\\[\\d{1,4}\\]|[\\u00B9\\u00B2\\u00B3\\u2070-\\u2079]+"
    );

    private static final Pattern HEADING_PREFIX_PATTERN = Pattern.compile(
            "^(?:capitolo|chapter|parte|part|prologo|prologue|epilogo|epilogue|sezione|section|"
                    + "libro|book|atto|act|scena|scene|prefazione|preface|introduzione|introduction)\\b.*",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern SPACE_BEFORE_PUNCT_PATTERN = Pattern.compile("\\s+([,.;:!?])");

    private static final Set<String> ABBREVIATIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            // Italian titles, references & common abbreviations (never split even before uppercase)
            "sig", "sigg", "sigra", "sig.ra", "dr", "dott", "dott.ssa", "prof", "prof.ssa",
            "ing", "avv", "arch", "rag", "geom", "on", "sen", "gen", "col", "cap", "ten", "magg",
            "p", "pp", "pag", "pagg", "fig", "vol", "voll", "n", "nn", "nr",
            "es", "esemp", "cfr", "vd", "v", "s", "ss", "st", "san", "ca", "ovv", "lett",
            "art", "artt", "par", "segg", "tel", "cell", "max", "min", "a.c", "d.c", "s.r.l", "s.p.a",
            // English titles, references & common abbreviations
            "mr", "mrs", "ms", "miss", "sr", "jr", "mt", "ft", "vs", "eg", "e.g", "ie", "i.e",
            "al", "et", "no", "nos", "ch", "chap", "ed", "eds", "rev", "hon", "pres", "gov",
            "rep", "lt", "sgt", "capt", "cmdr", "adm", "jan", "feb", "mar", "apr", "jun", "jul",
            "aug", "sep", "sept", "oct", "nov", "dec", "inc", "ltd", "corp", "co", "dept",
            "est", "approx", "misc", "oz", "lb", "lbs", "sq"
    )));

    /** Abbreviations that may end a sentence when followed by an uppercase new sentence. */
    private static final Set<String> SENTENCE_FINAL_ABBREVIATIONS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("ecc", "etc"))
    );

    private BookTtsPreprocessor() {
    }

    /**
     * Preprocesses chapter content without a separate chapter title heading segment.
     */
    @NonNull
    public static List<TtsSegment> preprocess(@Nullable String contentText) {
        return preprocess(null, contentText);
    }

    /**
     * Preprocesses chapter content into ordered speakable {@link TtsSegment}s.
     *
     * <p>When {@code chapterTitle} is non-blank, emits a heading segment at index {@code 0} with
     * {@link TtsSegment#isHeading} {@code == true}, {@link TtsSegment#pauseAfterMs}
     * {@code == PAUSE_HEADING_MS}, and {@link TtsSegment#blockIndex}
     * {@code == TtsSegment.BLOCK_INDEX_HEADING}.
     *
     * <p>When {@link EbookContentBlockHelper#hasRichBlocks(String)} is {@code true}, parses blocks
     * via {@link EbookContentBlockHelper#parseBlocks(String)}, skips {@code IMAGE} and
     * {@code CHAPTER_LINK} blocks, and indexes only {@code TEXT} blocks as {@code 0, 1, 2, ...}
     * with character offsets relative to each block's {@code block.primary}. When
     * {@code hasRichBlocks} is {@code false}, processes {@code contentText} directly as
     * {@code blockIndex == 0} with character offsets relative to {@code contentText}.
     */
    @NonNull
    public static List<TtsSegment> preprocess(@Nullable String chapterTitle, @Nullable String contentText) {
        List<TtsSegment> result = new ArrayList<>();

        if (chapterTitle != null) {
            String trimmedTitle = chapterTitle.trim();
            String cleanedTitle = cleanForSpeech(trimmedTitle, false);
            if (hasSpeakableContent(cleanedTitle)) {
                result.add(new TtsSegment(
                        cleanedTitle,
                        0,
                        trimmedTitle.length(),
                        false,
                        PAUSE_HEADING_MS,
                        true,
                        TtsSegment.BLOCK_INDEX_HEADING
                ));
            }
        }

        if (contentText == null || contentText.isEmpty()) {
            return result;
        }

        if (EbookContentBlockHelper.hasRichBlocks(contentText)) {
            List<EbookContentBlockHelper.Block> blocks = EbookContentBlockHelper.parseBlocks(contentText);
            int proseBlockIndex = 0;
            for (EbookContentBlockHelper.Block block : blocks) {
                if (block.type == EbookContentBlockHelper.Block.Type.TEXT) {
                    processProseBlock(block.primary, proseBlockIndex, result);
                    proseBlockIndex++;
                }
            }
        } else {
            processProseBlock(contentText, 0, result);
        }

        return result;
    }

    /**
     * Finds the segment index in {@code segments} that best corresponds to a tap at
     * {@code (blockIndex, charOffset)} in the reader.
     *
     * @return 0-based index into {@code segments}, or {@code -1} if {@code segments} is null/empty.
     */
    public static int findSegmentIndexForOffset(
            @Nullable List<TtsSegment> segments,
            int blockIndex,
            int charOffset
    ) {
        if (segments == null || segments.isEmpty()) {
            return -1;
        }
        int clampedOffset = Math.max(0, charOffset);

        int bestInBlock = -1;
        int bestDistance = Integer.MAX_VALUE;
        boolean bestIsForward = false;

        for (int i = 0; i < segments.size(); i++) {
            TtsSegment seg = segments.get(i);
            if (seg.blockIndex != blockIndex) {
                continue;
            }
            if (clampedOffset >= seg.startCharOffset && clampedOffset < seg.endCharOffset) {
                return i;
            }
            boolean isForward = seg.startCharOffset >= clampedOffset;
            int dist = isForward
                    ? (seg.startCharOffset - clampedOffset)
                    : (clampedOffset - seg.endCharOffset + 1);
            if (dist < bestDistance || (dist == bestDistance && isForward && !bestIsForward)) {
                bestDistance = dist;
                bestInBlock = i;
                bestIsForward = isForward;
            }
        }

        if (bestInBlock >= 0) {
            return bestInBlock;
        }

        // Fallback if the tapped block produced no speakable segments (e.g. only a page number):
        // prefer the first segment in a subsequent block, otherwise the last prose segment.
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i).blockIndex > blockIndex) {
                return i;
            }
        }
        return segments.size() - 1;
    }

    private static void processProseBlock(
            @NonNull String blockText,
            int blockIndex,
            @NonNull List<TtsSegment> out
    ) {
        List<Range> paragraphs = splitParagraphRanges(blockText);
        for (int p = 0; p < paragraphs.size(); p++) {
            Range para = paragraphs.get(p);
            processParagraph(blockText, para.start, para.end, blockIndex, out);
        }
    }

    private static void processParagraph(
            @NonNull String text,
            int paraStart,
            int paraEnd,
            int blockIndex,
            @NonNull List<TtsSegment> out
    ) {
        List<Range> lines = splitLineRanges(text, paraStart, paraEnd);
        List<Range> speakableLines = new ArrayList<>();
        for (Range line : lines) {
            String rawLine = text.substring(line.start, line.end).trim();
            if (!shouldSkipLine(rawLine)) {
                speakableLines.add(line);
            }
        }
        if (speakableLines.isEmpty()) {
            return;
        }

        // Check for a standalone inline heading (single speakable line in this paragraph).
        if (speakableLines.size() == 1) {
            Range single = trimRange(text, speakableLines.get(0).start, speakableLines.get(0).end);
            if (single.start < single.end) {
                String raw = text.substring(single.start, single.end);
                if (isInlineHeading(raw)) {
                    String cleaned = cleanForSpeech(raw, false);
                    if (hasSpeakableContent(cleaned)) {
                        out.add(new TtsSegment(
                                cleaned,
                                single.start,
                                single.end,
                                false,
                                PAUSE_HEADING_MS,
                                true,
                                blockIndex
                        ));
                    }
                    return;
                }
            }
        }

        // Group consecutive lines so hard-wrapped prose stays continuous while dash-dialogue
        // lines remain distinct turns.
        List<Range> groups = groupLines(text, speakableLines);

        List<RawPiece> paraPieces = new ArrayList<>();
        for (Range group : groups) {
            List<DialogueSpan> spans = splitDialogueSpans(text, group.start, group.end);
            for (DialogueSpan span : spans) {
                splitSentencesAndClauses(text, span.start, span.end, span.isDialogue, paraPieces);
            }
        }

        if (paraPieces.isEmpty()) {
            return;
        }

        for (int i = 0; i < paraPieces.size(); i++) {
            RawPiece piece = paraPieces.get(i);
            boolean isLastInPara = (i == paraPieces.size() - 1);
            RawPiece next = isLastInPara ? null : paraPieces.get(i + 1);
            long pauseMs = computePauseMs(piece, next, isLastInPara);
            out.add(new TtsSegment(
                    piece.spokenText,
                    piece.start,
                    piece.end,
                    piece.isDialogue,
                    pauseMs,
                    false,
                    blockIndex
            ));
        }
    }

    private static long computePauseMs(
            @NonNull RawPiece piece,
            @Nullable RawPiece next,
            boolean isLastInParagraph
    ) {
        if (isLastInParagraph) {
            return PAUSE_PARAGRAPH_MS;
        }
        if (piece.fromClauseSplit) {
            return PAUSE_CLAUSE_MS;
        }
        char lastChar = lastNonSpaceChar(piece.spokenText);
        if (lastChar == ',' || lastChar == ';' || lastChar == ':') {
            return PAUSE_CLAUSE_MS;
        }
        // Dialogue immediately followed by a lowercase narrator attribution tag
        // (e.g. «Buongiorno!» disse Anna.) flows best with a short clause pause.
        if (piece.isDialogue && next != null && !next.isDialogue && startsWithLowercaseLetter(next.spokenText)) {
            return PAUSE_CLAUSE_MS;
        }
        if (!isSentenceEndChar(lastChar)) {
            return PAUSE_CLAUSE_MS;
        }
        return PAUSE_SENTENCE_MS;
    }

    @NonNull
    private static List<Range> splitParagraphRanges(@NonNull String text) {
        List<Range> result = new ArrayList<>();
        int len = text.length();
        int cursor = 0;
        int paraStart = -1;
        int paraEnd = -1;

        while (cursor <= len) {
            int nl = text.indexOf('\n', cursor);
            int lineEnd = nl >= 0 ? nl : len;
            int contentEnd = lineEnd;
            if (contentEnd > cursor && text.charAt(contentEnd - 1) == '\r') {
                contentEnd--;
            }
            boolean isBlank = isBlankRange(text, cursor, contentEnd);
            if (isBlank) {
                if (paraStart >= 0) {
                    result.add(new Range(paraStart, paraEnd));
                    paraStart = -1;
                    paraEnd = -1;
                }
            } else {
                if (paraStart < 0) {
                    paraStart = cursor;
                }
                paraEnd = contentEnd;
            }
            if (nl < 0) {
                break;
            }
            cursor = nl + 1;
        }
        if (paraStart >= 0) {
            result.add(new Range(paraStart, paraEnd));
        }
        return result;
    }

    @NonNull
    private static List<Range> splitLineRanges(@NonNull String text, int start, int end) {
        List<Range> lines = new ArrayList<>();
        int cursor = start;
        while (cursor <= end) {
            int nl = text.indexOf('\n', cursor);
            int lineEnd = (nl >= 0 && nl < end) ? nl : end;
            int contentEnd = lineEnd;
            if (contentEnd > cursor && text.charAt(contentEnd - 1) == '\r') {
                contentEnd--;
            }
            if (!isBlankRange(text, cursor, contentEnd)) {
                lines.add(new Range(cursor, contentEnd));
            }
            if (nl < 0 || nl >= end) {
                break;
            }
            cursor = nl + 1;
        }
        return lines;
    }

    @NonNull
    private static List<Range> groupLines(@NonNull String text, @NonNull List<Range> lines) {
        List<Range> groups = new ArrayList<>();
        if (lines.isEmpty()) {
            return groups;
        }
        int groupStart = lines.get(0).start;
        int groupEnd = lines.get(0).end;
        boolean prevWasDash = startsWithDialogueDash(text, lines.get(0).start, lines.get(0).end);

        for (int i = 1; i < lines.size(); i++) {
            Range cur = lines.get(i);
            boolean curIsDash = startsWithDialogueDash(text, cur.start, cur.end);
            // Break group if there was a skipped line between them, or either line is dash-dialogue.
            boolean hasGap = hasNonNewlineTextBetween(text, groupEnd, cur.start);
            if (curIsDash || prevWasDash || hasGap) {
                groups.add(new Range(groupStart, groupEnd));
                groupStart = cur.start;
                groupEnd = cur.end;
            } else {
                groupEnd = cur.end;
            }
            prevWasDash = curIsDash;
        }
        groups.add(new Range(groupStart, groupEnd));
        return groups;
    }

    private static boolean hasNonNewlineTextBetween(@NonNull String text, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static List<DialogueSpan> splitDialogueSpans(@NonNull String text, int start, int end) {
        Range trimmed = trimRange(text, start, end);
        if (trimmed.start >= trimmed.end) {
            return Collections.emptyList();
        }
        if (startsWithDialogueDash(text, trimmed.start, trimmed.end)) {
            return splitDashDialogue(text, trimmed.start, trimmed.end);
        }
        return splitQuotedDialogue(text, trimmed.start, trimmed.end);
    }

    @NonNull
    private static List<DialogueSpan> splitDashDialogue(@NonNull String text, int start, int end) {
        List<DialogueSpan> spans = new ArrayList<>();
        int cursor = start;
        boolean currentDialogue = true;

        // Advance past the opening dash so we only look for subsequent transition dashes.
        int scan = start + 1;
        while (scan < end) {
            char c = text.charAt(scan);
            if (isDialogueDash(c) && isInlineDashTransition(text, start, end, scan)) {
                Range piece = trimRange(text, cursor, scan);
                if (piece.start < piece.end) {
                    spans.add(new DialogueSpan(piece.start, piece.end, currentDialogue));
                }
                cursor = scan;
                currentDialogue = !currentDialogue;
                scan++;
                continue;
            }
            scan++;
        }

        Range tail = trimRange(text, cursor, end);
        if (tail.start < tail.end) {
            // Avoid emitting an orphan trailing dash like "— Silenzio —" as a narrator span.
            String tailClean = cleanForSpeech(text.substring(tail.start, tail.end), currentDialogue);
            if (hasSpeakableContent(tailClean)) {
                spans.add(new DialogueSpan(tail.start, tail.end, currentDialogue));
            }
        }
        return spans;
    }

    private static boolean isInlineDashTransition(@NonNull String text, int start, int end, int pos) {
        if (pos <= start) {
            return false;
        }
        char prev = text.charAt(pos - 1);
        boolean prevOk = Character.isWhitespace(prev) || prev == ',' || prev == '.' || prev == '!'
                || prev == '?' || prev == ';' || prev == ':' || prev == '…';
        if (!prevOk) {
            return false;
        }
        if (pos + 1 >= end) {
            return true;
        }
        char next = text.charAt(pos + 1);
        return Character.isWhitespace(next) || Character.isLetter(next);
    }

    @NonNull
    private static List<DialogueSpan> splitQuotedDialogue(@NonNull String text, int start, int end) {
        List<DialogueSpan> spans = new ArrayList<>();
        int cursor = start;
        int i = start;

        while (i < end) {
            char c = text.charAt(i);
            char closing = matchingClosingQuote(c);
            if (closing != 0 && isValidOpeningQuote(text, start, end, i, c)) {
                int closeIdx = findClosingQuote(text, i + 1, end, c, closing);
                if (closeIdx > i) {
                    if (i > cursor) {
                        Range before = trimRange(text, cursor, i);
                        if (before.start < before.end) {
                            spans.add(new DialogueSpan(before.start, before.end, false));
                        }
                    }
                    int quoteEnd = closeIdx + 1;
                    // Include immediately attached trailing punctuation (e.g. «Ciao».)
                    if (quoteEnd < end && isTrailingQuotePunct(text.charAt(quoteEnd))) {
                        quoteEnd++;
                    }
                    spans.add(new DialogueSpan(i, quoteEnd, true));
                    cursor = quoteEnd;
                    i = quoteEnd;
                    continue;
                } else if (i == start) {
                    // Multi-paragraph literary dialogue opening without a closing quote on this paragraph.
                    spans.add(new DialogueSpan(start, end, true));
                    return spans;
                }
            }
            i++;
        }

        if (cursor < end) {
            Range tail = trimRange(text, cursor, end);
            if (tail.start < tail.end) {
                spans.add(new DialogueSpan(tail.start, tail.end, false));
            }
        }
        return spans;
    }

    private static char matchingClosingQuote(char open) {
        if (open == '«') {
            return '»';
        }
        if (open == '“') {
            return '”';
        }
        if (open == '"') {
            return '"';
        }
        return 0;
    }

    private static boolean isValidOpeningQuote(
            @NonNull String text,
            int start,
            int end,
            int pos,
            char quote
    ) {
        if (quote != '"') {
            return true;
        }
        // For straight quotes, avoid treating inch marks like 5"2 or mid-word quotes as dialogue.
        boolean prevIsWord = pos > start && Character.isLetterOrDigit(text.charAt(pos - 1));
        boolean nextIsSpace = pos + 1 >= end || Character.isWhitespace(text.charAt(pos + 1));
        return !prevIsWord && !nextIsSpace;
    }

    private static int findClosingQuote(
            @NonNull String text,
            int from,
            int end,
            char open,
            char close
    ) {
        for (int i = from; i < end; i++) {
            char c = text.charAt(i);
            if (c == close) {
                if (open == '"' && i + 1 < end && Character.isLetterOrDigit(text.charAt(i + 1))) {
                    continue;
                }
                return i;
            }
        }
        return -1;
    }

    private static boolean isTrailingQuotePunct(char c) {
        return c == ',' || c == '.' || c == ';' || c == ':' || c == '!' || c == '?';
    }

    private static void splitSentencesAndClauses(
            @NonNull String text,
            int spanStart,
            int spanEnd,
            boolean isDialogue,
            @NonNull List<RawPiece> out
    ) {
        int segStart = spanStart;
        int i = spanStart;

        while (i < spanEnd) {
            char c = text.charAt(i);
            int boundaryEnd = -1;

            if (c == '.' && i + 2 < spanEnd && text.charAt(i + 1) == '.' && text.charAt(i + 2) == '.') {
                // Three-dot ellipsis
                int endDots = i + 3;
                while (endDots < spanEnd && text.charAt(endDots) == '.') {
                    endDots++;
                }
                int afterClosing = consumeTrailingClosers(text, endDots, spanEnd);
                if (shouldSplitAfterEllipsis(text, afterClosing, spanEnd)) {
                    boundaryEnd = afterClosing;
                } else {
                    i = endDots;
                    continue;
                }
            } else if (c == '…') {
                int afterClosing = consumeTrailingClosers(text, i + 1, spanEnd);
                if (shouldSplitAfterEllipsis(text, afterClosing, spanEnd)) {
                    boundaryEnd = afterClosing;
                }
            } else if (c == '!' || c == '?') {
                int endPunct = i + 1;
                while (endPunct < spanEnd && (text.charAt(endPunct) == '!' || text.charAt(endPunct) == '?')) {
                    endPunct++;
                }
                int afterClosing = consumeTrailingClosers(text, endPunct, spanEnd);
                if (afterClosing >= spanEnd || Character.isWhitespace(text.charAt(afterClosing))) {
                    boundaryEnd = afterClosing;
                }
            } else if (c == '.') {
                if (isSentenceEndingPeriod(text, segStart, spanEnd, i)) {
                    boundaryEnd = consumeTrailingClosers(text, i + 1, spanEnd);
                }
            }

            if (boundaryEnd > segStart) {
                emitWithClauseSplitting(text, segStart, boundaryEnd, isDialogue, out);
                segStart = skipWhitespace(text, boundaryEnd, spanEnd);
                i = segStart;
            } else {
                i++;
            }
        }

        if (segStart < spanEnd) {
            emitWithClauseSplitting(text, segStart, spanEnd, isDialogue, out);
        }
    }

    private static int consumeTrailingClosers(@NonNull String text, int pos, int end) {
        int p = pos;
        while (p < end) {
            char c = text.charAt(p);
            if (c == ')' || c == ']' || c == '»' || c == '”' || c == '"' || c == '’' || c == '\'') {
                p++;
            } else if (c == '[') {
                // Consume trailing inline footnote marker like "fine.[1]"
                int closeBracket = text.indexOf(']', p + 1);
                if (closeBracket > p + 1 && closeBracket < end && isDigitsOnly(text, p + 1, closeBracket)) {
                    p = closeBracket + 1;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        return p;
    }

    private static boolean shouldSplitAfterEllipsis(@NonNull String text, int afterPos, int end) {
        if (afterPos >= end) {
            return true;
        }
        if (!Character.isWhitespace(text.charAt(afterPos))) {
            return false;
        }
        int nextNonWs = skipWhitespace(text, afterPos, end);
        if (nextNonWs >= end) {
            return true;
        }
        char next = text.charAt(nextNonWs);
        // Split ellipsis when a new sentence clearly begins (uppercase or quote/dash),
        // keep together for mid-sentence hesitation ("Non so... forse domani.").
        return Character.isUpperCase(next) || next == '«' || next == '“' || next == '"' || isDialogueDash(next);
    }

    private static boolean isSentenceEndingPeriod(
            @NonNull String text,
            int segStart,
            int spanEnd,
            int dotPos
    ) {
        // Decimal or dotted compound like 3.14, Sig.ra, e.g., U.S.A.
        if (dotPos + 1 < spanEnd) {
            char next = text.charAt(dotPos + 1);
            if (Character.isLetterOrDigit(next)) {
                return false;
            }
            int afterClosing = consumeTrailingClosers(text, dotPos + 1, spanEnd);
            if (afterClosing < spanEnd && !Character.isWhitespace(text.charAt(afterClosing))) {
                return false;
            }
        }

        // Extract the token immediately preceding the dot.
        int tokenStart = dotPos;
        while (tokenStart > segStart) {
            char prev = text.charAt(tokenStart - 1);
            if (Character.isLetterOrDigit(prev) || prev == '.') {
                tokenStart--;
            } else {
                break;
            }
        }
        if (tokenStart == dotPos) {
            return false;
        }

        String token = text.substring(tokenStart, dotPos);

        // Leading numbered item like "1. Prima cosa" -> do not split right after "1."
        if (isDigitsOnly(text, tokenStart, dotPos) && isBlankRange(text, segStart, tokenStart)) {
            return false;
        }

        // Single-letter initial or abbreviation (e.g. "J. K.", "p. 12", "e.g.")
        if (token.length() == 1 && Character.isLetter(token.charAt(0))) {
            return false;
        }

        String lower = token.toLowerCase(Locale.ROOT);
        if (ABBREVIATIONS.contains(lower)) {
            return false;
        }
        if (SENTENCE_FINAL_ABBREVIATIONS.contains(lower)) {
            int afterClosing = consumeTrailingClosers(text, dotPos + 1, spanEnd);
            int nextNonWs = skipWhitespace(text, afterClosing, spanEnd);
            if (nextNonWs >= spanEnd) {
                return true;
            }
            char nextChar = text.charAt(nextNonWs);
            return Character.isUpperCase(nextChar) || nextChar == '«' || nextChar == '“' || nextChar == '"';
        }

        // Also check the last component after any internal dot (e.g. "dott.ssa")
        int lastInternalDot = lower.lastIndexOf('.');
        if (lastInternalDot >= 0 && lastInternalDot + 1 < lower.length()) {
            String suffix = lower.substring(lastInternalDot + 1);
            if (suffix.length() == 1 || ABBREVIATIONS.contains(suffix)) {
                return false;
            }
        }

        return true;
    }

    private static void emitWithClauseSplitting(
            @NonNull String text,
            int rawStart,
            int rawEnd,
            boolean isDialogue,
            @NonNull List<RawPiece> out
    ) {
        Range trimmed = trimRange(text, rawStart, rawEnd);
        if (trimmed.start >= trimmed.end) {
            return;
        }
        String raw = text.substring(trimmed.start, trimmed.end);
        String cleaned = cleanForSpeech(raw, isDialogue);
        if (!hasSpeakableContent(cleaned)) {
            return;
        }

        if (cleaned.length() <= MAX_SEGMENT_CHARS) {
            out.add(new RawPiece(cleaned, trimmed.start, trimmed.end, isDialogue, false));
            return;
        }

        // Split long sentence at natural clause punctuation (;, :, ,, —, –), or whitespace fallback.
        int cursor = trimmed.start;
        while (cursor < trimmed.end) {
            Range rem = trimRange(text, cursor, trimmed.end);
            if (rem.start >= rem.end) {
                break;
            }
            String remClean = cleanForSpeech(text.substring(rem.start, rem.end), isDialogue);
            if (remClean.length() <= MAX_SEGMENT_CHARS) {
                if (hasSpeakableContent(remClean)) {
                    out.add(new RawPiece(remClean, rem.start, rem.end, isDialogue, false));
                }
                break;
            }

            int splitPos = findClauseSplitPoint(text, rem.start, rem.end);
            if (splitPos <= rem.start || splitPos >= rem.end) {
                if (hasSpeakableContent(remClean)) {
                    out.add(new RawPiece(remClean, rem.start, rem.end, isDialogue, false));
                }
                break;
            }

            Range chunk = trimRange(text, rem.start, splitPos);
            if (chunk.start < chunk.end) {
                String chunkClean = cleanForSpeech(text.substring(chunk.start, chunk.end), isDialogue);
                if (hasSpeakableContent(chunkClean)) {
                    out.add(new RawPiece(chunkClean, chunk.start, chunk.end, isDialogue, true));
                }
            }
            cursor = skipWhitespace(text, splitPos, trimmed.end);
        }
    }

    private static int findClauseSplitPoint(@NonNull String text, int start, int end) {
        int limit = Math.min(end, start + MAX_SEGMENT_CHARS);
        int minPreferred = start + (MAX_SEGMENT_CHARS / 3);

        // Prefer semicolon or colon first, then comma or dash.
        int bestStrong = -1;
        int bestWeak = -1;
        int lastSpace = -1;

        for (int i = start; i < limit; i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) && i >= minPreferred) {
                lastSpace = i;
            }
            if (i < minPreferred) {
                continue;
            }
            boolean followedBySpace = (i + 1 < end) && Character.isWhitespace(text.charAt(i + 1));
            if ((c == ';' || c == ':') && followedBySpace) {
                bestStrong = i + 1;
            } else if ((c == ',' || isDialogueDash(c)) && followedBySpace) {
                bestWeak = i + 1;
            }
        }

        if (bestStrong > start) {
            return bestStrong;
        }
        if (bestWeak > start) {
            return bestWeak;
        }
        if (lastSpace > start) {
            return lastSpace;
        }
        // Fallback: first whitespace at or after limit
        for (int i = limit; i < end; i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean shouldSkipLine(@NonNull String trimmedLine) {
        if (trimmedLine.isEmpty()) {
            return true;
        }
        if (ISOLATED_PAGE_NUMBER_PATTERN.matcher(trimmedLine).matches()) {
            return true;
        }
        return !hasSpeakableContent(trimmedLine);
    }

    private static boolean isInlineHeading(@NonNull String rawLine) {
        if (rawLine.length() > 80 || rawLine.isEmpty()) {
            return false;
        }
        if (startsWithDialogueDash(rawLine, 0, rawLine.length())) {
            return false;
        }
        char first = rawLine.charAt(0);
        if (first == '«' || first == '“' || first == '"') {
            return false;
        }
        if (HEADING_PREFIX_PATTERN.matcher(rawLine).matches()) {
            return true;
        }
        // Short ALL-CAPS heading without terminal sentence punctuation (e.g. "PARTE PRIMA")
        char last = rawLine.charAt(rawLine.length() - 1);
        if (isSentenceEndChar(last)) {
            return false;
        }
        int letterCount = 0;
        for (int i = 0; i < rawLine.length(); i++) {
            char c = rawLine.charAt(i);
            if (Character.isLetter(c)) {
                letterCount++;
                if (Character.isLowerCase(c)) {
                    return false;
                }
            }
        }
        return letterCount >= 3;
    }

    @NonNull
    static String cleanForSpeech(@NonNull String raw, boolean isDialogue) {
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }

        // Remove inline numeric footnotes like [1] or superscript digits.
        s = INLINE_FOOTNOTE_PATTERN.matcher(s).replaceAll("");

        if (isDialogue) {
            // Strip outer quote delimiters while keeping inner punctuation intact.
            if (s.startsWith("«")) {
                s = s.substring(1).trim();
            } else if (s.startsWith("“")) {
                s = s.substring(1).trim();
            } else if (s.startsWith("\"")) {
                s = s.substring(1).trim();
            } else if (!s.isEmpty() && isDialogueDash(s.charAt(0))) {
                s = s.substring(1).trim();
            }

            s = stripClosingQuotePreservingTrailingPunct(s, '»');
            s = stripClosingQuotePreservingTrailingPunct(s, '”');
            s = stripClosingQuotePreservingTrailingPunct(s, '"');

            if (!s.isEmpty() && isDialogueDash(s.charAt(s.length() - 1))) {
                s = s.substring(0, s.length() - 1).trim();
            }
        } else {
            // Narrator attribution after a dash dialogue (e.g. "— disse Maria.")
            if (!s.isEmpty() && isDialogueDash(s.charAt(0))) {
                s = s.substring(1).trim();
            }
        }

        s = MULTI_SPACE_PATTERN.matcher(s).replaceAll(" ").trim();
        s = SPACE_BEFORE_PUNCT_PATTERN.matcher(s).replaceAll("$1");
        return s;
    }

    @NonNull
    private static String stripClosingQuotePreservingTrailingPunct(@NonNull String s, char closeQuote) {
        if (s.isEmpty()) {
            return s;
        }
        int len = s.length();
        if (s.charAt(len - 1) == closeQuote) {
            return s.substring(0, len - 1).trim();
        }
        if (len >= 2 && s.charAt(len - 2) == closeQuote && isTrailingQuotePunct(s.charAt(len - 1))) {
            char punct = s.charAt(len - 1);
            String body = s.substring(0, len - 2).trim();
            if (!body.isEmpty() && isSentenceEndChar(body.charAt(body.length() - 1)) && punct == '.') {
                return body;
            }
            return body + punct;
        }
        return s;
    }

    private static boolean hasSpeakableContent(@NonNull String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithDialogueDash(@NonNull String text, int start, int end) {
        int p = skipWhitespace(text, start, end);
        return p < end && isDialogueDash(text.charAt(p));
    }

    private static boolean isDialogueDash(char c) {
        return c == '—' || c == '–';
    }

    private static boolean isSentenceEndChar(char c) {
        return c == '.' || c == '!' || c == '?' || c == '…';
    }

    private static char lastNonSpaceChar(@NonNull String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c;
            }
        }
        return 0;
    }

    private static boolean startsWithLowercaseLetter(@NonNull String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) {
                return Character.isLowerCase(c);
            }
        }
        return false;
    }

    private static boolean isBlankRange(@NonNull String text, int start, int end) {
        for (int i = start; i < end; i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDigitsOnly(@NonNull String text, int start, int end) {
        if (start >= end) {
            return false;
        }
        for (int i = start; i < end; i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static int skipWhitespace(@NonNull String text, int pos, int end) {
        int p = pos;
        while (p < end && Character.isWhitespace(text.charAt(p))) {
            p++;
        }
        return p;
    }

    @NonNull
    private static Range trimRange(@NonNull String text, int start, int end) {
        int s = start;
        int e = end;
        while (s < e && Character.isWhitespace(text.charAt(s))) {
            s++;
        }
        while (e > s && Character.isWhitespace(text.charAt(e - 1))) {
            e--;
        }
        return new Range(s, e);
    }

    private static final class Range {
        final int start;
        final int end;

        Range(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

    private static final class DialogueSpan {
        final int start;
        final int end;
        final boolean isDialogue;

        DialogueSpan(int start, int end, boolean isDialogue) {
            this.start = start;
            this.end = end;
            this.isDialogue = isDialogue;
        }
    }

    private static final class RawPiece {
        final String spokenText;
        final int start;
        final int end;
        final boolean isDialogue;
        final boolean fromClauseSplit;

        RawPiece(String spokenText, int start, int end, boolean isDialogue, boolean fromClauseSplit) {
            this.spokenText = spokenText;
            this.start = start;
            this.end = end;
            this.isDialogue = isDialogue;
            this.fromClauseSplit = fromClauseSplit;
        }
    }
}
