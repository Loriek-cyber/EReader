package com.logininc.ereader.tts;

import com.logininc.ereader.util.EbookContentBlockHelper;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BookTtsPreprocessorTest {

    @Test
    public void handlesNullAndEmptyInputs() {
        assertTrue(BookTtsPreprocessor.preprocess(null).isEmpty());
        assertTrue(BookTtsPreprocessor.preprocess("").isEmpty());
        assertTrue(BookTtsPreprocessor.preprocess("   \n\n\t  ").isEmpty());
        assertTrue(BookTtsPreprocessor.preprocess(null, "   ").isEmpty());
        assertEquals(-1, BookTtsPreprocessor.findSegmentIndexForOffset(null, 0, 0));
        assertEquals(-1, BookTtsPreprocessor.findSegmentIndexForOffset(Collections.emptyList(), 0, 0));
    }

    @Test
    public void emitsOptionalChapterTitleHeadingAtIndexZero() {
        String body = "Era una notte buia e tempestosa.";
        List<TtsSegment> segments = BookTtsPreprocessor.preprocess("Capitolo 1: L'inizio", body);

        assertEquals(2, segments.size());

        TtsSegment heading = segments.get(0);
        assertEquals("Capitolo 1: L'inizio", heading.text);
        assertTrue(heading.isHeading);
        assertFalse(heading.isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_HEADING_MS, heading.pauseAfterMs);
        assertEquals(TtsSegment.BLOCK_INDEX_HEADING, heading.blockIndex);
        assertEquals(0, heading.startCharOffset);
        assertEquals("Capitolo 1: L'inizio".length(), heading.endCharOffset);

        TtsSegment firstProse = segments.get(1);
        assertEquals(body, firstProse.text);
        assertFalse(firstProse.isHeading);
        assertEquals(0, firstProse.blockIndex);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, firstProse.pauseAfterMs);
    }

    @Test
    public void respectsItalianAbbreviationsAndEllipsisSplitOnUppercase() {
        String text = "Il Sig. Rossi incontrò il Dott. Bianchi e il Prof. Verdi al cap. 4, p. 12, ecc. "
                + "La Dott.ssa Neri disse: non so... forse domani. Poi partì... Arrivò a Roma.";

        List<TtsSegment> segments = BookTtsPreprocessor.preprocess(text);
        assertEquals(4, segments.size());

        assertEquals(
                "Il Sig. Rossi incontrò il Dott. Bianchi e il Prof. Verdi al cap. 4, p. 12, ecc.",
                segments.get(0).text
        );
        assertEquals(
                "La Dott.ssa Neri disse: non so... forse domani.",
                segments.get(1).text
        );
        assertEquals("Poi partì...", segments.get(2).text);
        assertEquals(BookTtsPreprocessor.PAUSE_SENTENCE_MS, segments.get(2).pauseAfterMs);

        assertEquals("Arrivò a Roma.", segments.get(3).text);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, segments.get(3).pauseAfterMs);

        // Verify exact character offsets on plain text
        for (TtsSegment seg : segments) {
            assertEquals(0, seg.blockIndex);
            assertEquals(seg.text, text.substring(seg.startCharOffset, seg.endCharOffset));
        }

        // Mid-sentence "ecc." followed by lowercase must NOT split
        String midEcc = "Portò libri, quaderni, ecc. e li mise sul tavolo.";
        List<TtsSegment> midSegs = BookTtsPreprocessor.preprocess(midEcc);
        assertEquals(1, midSegs.size());
        assertEquals(midEcc, midSegs.get(0).text);
    }

    @Test
    public void respectsEnglishAbbreviationsInitialsAndDecimals() {
        String text = "Mr. Holmes and Mrs. Hudson met Dr. Watson near St. Paul's vs. Ms. Adler. "
                + "J. K. Rowling wrote 3.14 pages before lunch.";

        List<TtsSegment> segments = BookTtsPreprocessor.preprocess(text);
        assertEquals(2, segments.size());

        assertEquals(
                "Mr. Holmes and Mrs. Hudson met Dr. Watson near St. Paul's vs. Ms. Adler.",
                segments.get(0).text
        );
        assertEquals(BookTtsPreprocessor.PAUSE_SENTENCE_MS, segments.get(0).pauseAfterMs);

        assertEquals(
                "J. K. Rowling wrote 3.14 pages before lunch.",
                segments.get(1).text
        );
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, segments.get(1).pauseAfterMs);
    }

    @Test
    public void detectsItalianGuillemetDialogueAndAttribution() {
        String text = "«Buongiorno, Sig. Rossi!» disse Anna. «Come sta oggi?»";
        List<TtsSegment> segments = BookTtsPreprocessor.preprocess(text);

        assertEquals(3, segments.size());

        TtsSegment s0 = segments.get(0);
        assertEquals("Buongiorno, Sig. Rossi!", s0.text);
        assertTrue(s0.isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_CLAUSE_MS, s0.pauseAfterMs);
        assertEquals("«Buongiorno, Sig. Rossi!»", text.substring(s0.startCharOffset, s0.endCharOffset));

        TtsSegment s1 = segments.get(1);
        assertEquals("disse Anna.", s1.text);
        assertFalse(s1.isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_SENTENCE_MS, s1.pauseAfterMs);
        assertEquals("disse Anna.", text.substring(s1.startCharOffset, s1.endCharOffset));

        TtsSegment s2 = segments.get(2);
        assertEquals("Come sta oggi?", s2.text);
        assertTrue(s2.isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, s2.pauseAfterMs);
        assertEquals("«Come sta oggi?»", text.substring(s2.startCharOffset, s2.endCharOffset));
    }

    @Test
    public void detectsCurlyAndStraightQuoteDialogue() {
        String curly = "“I don’t think so,” said Dr. Watson. “We must wait.”";
        List<TtsSegment> curlySegs = BookTtsPreprocessor.preprocess(curly);
        assertEquals(3, curlySegs.size());

        assertEquals("I don’t think so,", curlySegs.get(0).text);
        assertTrue(curlySegs.get(0).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_CLAUSE_MS, curlySegs.get(0).pauseAfterMs);

        assertEquals("said Dr. Watson.", curlySegs.get(1).text);
        assertFalse(curlySegs.get(1).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_SENTENCE_MS, curlySegs.get(1).pauseAfterMs);

        assertEquals("We must wait.", curlySegs.get(2).text);
        assertTrue(curlySegs.get(2).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, curlySegs.get(2).pauseAfterMs);

        String straight = "He whispered, \"Be careful.\" Then he left.";
        List<TtsSegment> straightSegs = BookTtsPreprocessor.preprocess(straight);
        assertEquals(3, straightSegs.size());

        assertEquals("He whispered,", straightSegs.get(0).text);
        assertFalse(straightSegs.get(0).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_CLAUSE_MS, straightSegs.get(0).pauseAfterMs);

        assertEquals("Be careful.", straightSegs.get(1).text);
        assertTrue(straightSegs.get(1).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_SENTENCE_MS, straightSegs.get(1).pauseAfterMs);

        assertEquals("Then he left.", straightSegs.get(2).text);
        assertFalse(straightSegs.get(2).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, straightSegs.get(2).pauseAfterMs);
    }

    @Test
    public void detectsEmDashAndEnDashDialogueLines() {
        String text = "— Buongiorno, dottore! — disse Maria. — Come sta?\n"
                + "– Molto bene, grazie! – rispose il medico.";

        List<TtsSegment> segments = BookTtsPreprocessor.preprocess(text);
        assertEquals(5, segments.size());

        assertEquals("Buongiorno, dottore!", segments.get(0).text);
        assertTrue(segments.get(0).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_CLAUSE_MS, segments.get(0).pauseAfterMs);

        assertEquals("disse Maria.", segments.get(1).text);
        assertFalse(segments.get(1).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_SENTENCE_MS, segments.get(1).pauseAfterMs);

        assertEquals("Come sta?", segments.get(2).text);
        assertTrue(segments.get(2).isDialogue);

        assertEquals("Molto bene, grazie!", segments.get(3).text);
        assertTrue(segments.get(3).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_CLAUSE_MS, segments.get(3).pauseAfterMs);

        assertEquals("rispose il medico.", segments.get(4).text);
        assertFalse(segments.get(4).isDialogue);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, segments.get(4).pauseAfterMs);
    }

    @Test
    public void skipsImagesChapterLinksPageNumbersAndFootnotes() {
        String content = "PARTE PRIMA\n\n"
                + "Prima frase con nota[1] importante.\n\n"
                + "[[ER_IMG:images/cover.jpg]]\n"
                + "42\n\n"
                + "- 43 -\n\n"
                + "pag. 44\n\n"
                + "***\n\n"
                + "[[ER_LINK:chapter2.xhtml|Vai al capitolo 2]]\n"
                + "Seconda frase nel blocco successivo[12].";

        List<TtsSegment> segments = BookTtsPreprocessor.preprocess(content);
        assertEquals(3, segments.size());

        // Block 0 (TEXT): "PARTE PRIMA\n\nPrima frase con nota[1] importante."
        TtsSegment heading = segments.get(0);
        assertEquals("PARTE PRIMA", heading.text);
        assertTrue(heading.isHeading);
        assertEquals(BookTtsPreprocessor.PAUSE_HEADING_MS, heading.pauseAfterMs);
        assertEquals(0, heading.blockIndex);

        TtsSegment s1 = segments.get(1);
        assertEquals("Prima frase con nota importante.", s1.text);
        assertFalse(s1.isHeading);
        assertEquals(0, s1.blockIndex);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, s1.pauseAfterMs);

        // Block 1 (TEXT): "42\n\n- 43 -\n\npag. 44\n\n***" -> skipped completely, so next TEXT block is index 2!
        TtsSegment s2 = segments.get(2);
        assertEquals("Seconda frase nel blocco successivo.", s2.text);
        assertEquals(2, s2.blockIndex);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, s2.pauseAfterMs);

        // Verify offsets map cleanly into EbookContentBlockHelper.parseBlocks TEXT blocks
        List<EbookContentBlockHelper.Block> textBlocks = new ArrayList<>();
        for (EbookContentBlockHelper.Block b : EbookContentBlockHelper.parseBlocks(content)) {
            if (b.type == EbookContentBlockHelper.Block.Type.TEXT) {
                textBlocks.add(b);
            }
        }
        assertEquals(3, textBlocks.size());
        assertEquals(
                "PARTE PRIMA",
                textBlocks.get(heading.blockIndex).primary.substring(heading.startCharOffset, heading.endCharOffset)
        );
        assertEquals(
                "Prima frase con nota[1] importante.",
                textBlocks.get(s1.blockIndex).primary.substring(s1.startCharOffset, s1.endCharOffset)
        );
        assertEquals(
                "Seconda frase nel blocco successivo[12].",
                textBlocks.get(s2.blockIndex).primary.substring(s2.startCharOffset, s2.endCharOffset)
        );
    }

    @Test
    public void splitsVeryLongSentencesAtClauseBoundaries() {
        String longSentence = "Nel mezzo del cammin di nostra vita mi ritrovai per una selva oscura, "
                + "ché la diritta via era smarrita; ahi quanto a dir qual era è cosa dura esta selva selvaggia "
                + "e aspra e forte che nel pensier rinova la paura, tant'è amara che poco è più morte, "
                + "ma per trattar del ben ch'i' vi trovai, dirò de l'altre cose ch'i' v'ho scorte.";

        List<TtsSegment> segments = BookTtsPreprocessor.preprocess(longSentence);
        assertTrue("Expected long sentence to be split into multiple chunks", segments.size() >= 2);
        assertEquals(BookTtsPreprocessor.PAUSE_CLAUSE_MS, segments.get(0).pauseAfterMs);
        assertEquals(BookTtsPreprocessor.PAUSE_PARAGRAPH_MS, segments.get(segments.size() - 1).pauseAfterMs);

        for (TtsSegment seg : segments) {
            assertTrue(seg.text.length() <= BookTtsPreprocessor.MAX_SEGMENT_CHARS);
            assertEquals(seg.text, longSentence.substring(seg.startCharOffset, seg.endCharOffset));
        }
    }

    @Test
    public void findsExactAndNearestSegmentForTapToRead() {
        String content = "Prima frase. Seconda frase.\n\n"
                + "[[ER_IMG:images/pic.png]]\n"
                + "Terza frase nel secondo blocco.";

        List<TtsSegment> segments = BookTtsPreprocessor.preprocess("Titolo", content);
        // 0: Titolo (block -1)
        // 1: Prima frase. (block 0)
        // 2: Seconda frase. (block 0)
        // 3: Terza frase nel secondo blocco. (block 1)
        assertEquals(4, segments.size());

        // Exact hits inside each segment
        assertEquals(1, BookTtsPreprocessor.findSegmentIndexForOffset(segments, 0, 3));
        assertEquals(2, BookTtsPreprocessor.findSegmentIndexForOffset(segments, 0, segments.get(2).startCharOffset + 2));
        assertEquals(3, BookTtsPreprocessor.findSegmentIndexForOffset(segments, 1, 5));

        // Tap on the space between "Prima frase." and "Seconda frase." -> prefers forward segment (2)
        int spaceBetween = segments.get(1).endCharOffset;
        assertEquals(2, BookTtsPreprocessor.findSegmentIndexForOffset(segments, 0, spaceBetween));

        // Tap past the end of block 0 -> clamps to last segment in block 0
        assertEquals(2, BookTtsPreprocessor.findSegmentIndexForOffset(segments, 0, 999));

        // Tap on chapter heading
        assertEquals(0, BookTtsPreprocessor.findSegmentIndexForOffset(segments, TtsSegment.BLOCK_INDEX_HEADING, 0));
    }
}
