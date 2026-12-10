package com.logininc.ereader.tts;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class TtsEngineCoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void voiceCatalogContainsItalianAndEnglishVoices() {
        TtsVoiceCatalog.Voice sara = TtsVoiceCatalog.findVoice("if_sara");
        TtsVoiceCatalog.Voice nicola = TtsVoiceCatalog.findVoice("im_nicola");
        TtsVoiceCatalog.Voice heart = TtsVoiceCatalog.findVoice("af_heart");
        TtsVoiceCatalog.Voice michael = TtsVoiceCatalog.findVoice("am_michael");

        assertNotNull(sara);
        assertEquals(35, sara.speakerId);
        assertEquals("it", sara.espeakLang);

        assertNotNull(nicola);
        assertEquals(36, nicola.speakerId);
        assertEquals("it", nicola.espeakLang);

        assertNotNull(heart);
        assertEquals(3, heart.speakerId);
        assertEquals("en-us", heart.espeakLang);

        assertNotNull(michael);
        assertEquals(16, michael.speakerId);
        assertEquals("en-us", michael.espeakLang);

        assertEquals("if_sara", TtsVoiceCatalog.getOppositeDefaultVoiceId("im_nicola"));
        assertEquals("im_nicola", TtsVoiceCatalog.getOppositeDefaultVoiceId("if_sara"));
        assertEquals("am_michael", TtsVoiceCatalog.getOppositeDefaultVoiceId("af_heart"));
    }

    @Test
    public void floatToPcm16ClampsAndScales() {
        short[] pcm = KokoroTtsEngine.floatToPcm16(new float[]{0.0f, 1.0f, -1.0f, 1.5f, -2.0f, 0.5f});
        assertArrayEquals(new short[]{0, 32767, -32767, 32767, -32767, 16383}, pcm);
    }

    @Test
    public void stripTopLevelDirNormalizesPaths() {
        assertEquals("model.int8.onnx", TtsModelManager.stripTopLevelDir("kokoro-int8-multi-lang-v1_0/model.int8.onnx"));
        assertEquals("espeak-ng-data/phontab", TtsModelManager.stripTopLevelDir("./kokoro-int8-multi-lang-v1_0/espeak-ng-data/phontab"));
        assertEquals("", TtsModelManager.stripTopLevelDir("kokoro-int8-multi-lang-v1_0/"));
    }

    @Test
    public void extractTarBz2SafelyExtractsValidArchive() throws Exception {
        File archive = tempFolder.newFile("valid.tar.bz2");
        try (FileOutputStream fos = new FileOutputStream(archive);
             BZip2CompressorOutputStream bzos = new BZip2CompressorOutputStream(fos);
             TarArchiveOutputStream tos = new TarArchiveOutputStream(bzos)) {
            addTarFile(tos, "kokoro-int8-multi-lang-v1_0/model.int8.onnx", new byte[2048]);
            addTarFile(tos, "kokoro-int8-multi-lang-v1_0/voices.bin", new byte[2048]);
            addTarFile(tos, "kokoro-int8-multi-lang-v1_0/tokens.txt", "a 0\nb 1\nc 2\nd 3\ne 4\n".getBytes(StandardCharsets.UTF_8));
            addTarFile(tos, "kokoro-int8-multi-lang-v1_0/espeak-ng-data/phontab", "espeak".getBytes(StandardCharsets.UTF_8));
        }

        File dest = tempFolder.newFolder("dest");
        TtsModelManager.extractTarBz2Safely(archive, dest, null);
        assertFalse(TtsModelManager.isModelDirValid(dest)); // missing .ready marker

        File ready = new File(dest, ".ready");
        try (FileOutputStream out = new FileOutputStream(ready)) {
            out.write("ok".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(TtsModelManager.isModelDirValid(dest));
    }

    @Test
    public void extractTarBz2SafelyBlocksZipSlipTraversal() throws Exception {
        File archive = tempFolder.newFile("evil.tar.bz2");
        try (FileOutputStream fos = new FileOutputStream(archive);
             BZip2CompressorOutputStream bzos = new BZip2CompressorOutputStream(fos);
             TarArchiveOutputStream tos = new TarArchiveOutputStream(bzos)) {
            addTarFile(tos, "kokoro-int8-multi-lang-v1_0/../../escaped.txt", "pwned".getBytes(StandardCharsets.UTF_8));
        }

        File dest = tempFolder.newFolder("safe_dest");
        try {
            TtsModelManager.extractTarBz2Safely(archive, dest, null);
            fail("Expected IOException for path traversal entry");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("path traversal"));
        }
    }

    private static void addTarFile(TarArchiveOutputStream tos, String name, byte[] data) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tos.putArchiveEntry(entry);
        tos.write(data);
        tos.closeArchiveEntry();
    }
}
