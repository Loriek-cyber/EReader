package com.logininc.ereader.tts;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * Immutable speakable text segment produced by {@link BookTtsPreprocessor} for neural TTS playback
 * and synchronized reader highlighting.
 *
 * <p><b>Character offset &amp; block index convention:</b>
 * <ul>
 *   <li>{@link #blockIndex} == {@link #BLOCK_INDEX_HEADING} ({@code -1}): optional chapter title
 *       heading segment (rendered in the reader's chapter title header, not in a prose block).
 *       {@link #startCharOffset} is {@code 0} and {@link #endCharOffset} is {@code text.length()}.</li>
 *   <li>{@link #blockIndex} &gt;= {@code 0}: 0-based index of the prose {@code Block.Type.TEXT}
 *       block (ignoring {@code IMAGE} and {@code CHAPTER_LINK} blocks), matching
 *       {@code EbookReaderActivity.activeProseSegments.get(blockIndex)} directly:
 *       <ul>
 *         <li>When {@code EbookContentBlockHelper.hasRichBlocks(contentText)} is {@code false},
 *             all prose segments have {@code blockIndex == 0} and {@code [startCharOffset, endCharOffset)}
 *             are exact character indices into the raw {@code contentText} displayed in {@code tvProseBody}.</li>
 *         <li>When {@code EbookContentBlockHelper.hasRichBlocks(contentText)} is {@code true},
 *             {@code blockIndex} counts only {@code Block.Type.TEXT} blocks in order ({@code 0, 1, 2, ...}),
 *             and {@code [startCharOffset, endCharOffset)} are exact character indices into that block's
 *             {@code block.primary} string displayed in the corresponding prose {@code TextView}.</li>
 *       </ul>
 *   </li>
 * </ul>
 */
public final class TtsSegment {

    /** Block index used for the optional chapter title heading segment (outside prose blocks). */
    public static final int BLOCK_INDEX_HEADING = -1;

    @NonNull
    public final String text;
    public final int startCharOffset;
    public final int endCharOffset;
    public final boolean isDialogue;
    public final long pauseAfterMs;
    public final boolean isHeading;
    public final int blockIndex;

    public TtsSegment(
            @NonNull String text,
            int startCharOffset,
            int endCharOffset,
            boolean isDialogue,
            long pauseAfterMs,
            boolean isHeading,
            int blockIndex
    ) {
        this.text = Objects.requireNonNull(text, "text == null");
        this.startCharOffset = Math.max(0, startCharOffset);
        this.endCharOffset = Math.max(this.startCharOffset, endCharOffset);
        this.isDialogue = isDialogue;
        this.pauseAfterMs = Math.max(0L, pauseAfterMs);
        this.isHeading = isHeading;
        this.blockIndex = blockIndex;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TtsSegment)) {
            return false;
        }
        TtsSegment that = (TtsSegment) o;
        return startCharOffset == that.startCharOffset
                && endCharOffset == that.endCharOffset
                && isDialogue == that.isDialogue
                && pauseAfterMs == that.pauseAfterMs
                && isHeading == that.isHeading
                && blockIndex == that.blockIndex
                && text.equals(that.text);
    }

    @Override
    public int hashCode() {
        return Objects.hash(text, startCharOffset, endCharOffset, isDialogue, pauseAfterMs, isHeading, blockIndex);
    }

    @NonNull
    @Override
    public String toString() {
        return "TtsSegment{"
                + "text='" + text + '\''
                + ", range=[" + startCharOffset + "," + endCharOffset + ")"
                + ", dialogue=" + isDialogue
                + ", pauseMs=" + pauseAfterMs
                + ", heading=" + isHeading
                + ", blockIndex=" + blockIndex
                + '}';
    }
}
