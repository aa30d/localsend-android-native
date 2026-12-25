package com.localsend.nativeclient;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

public class MiscTest {

    @Test
    public void aliasLooksLikeOfficial() {
        Random r = new Random(1);
        for (int i = 0; i < 200; i++) {
            String a = AliasGenerator.generate(r);
            String[] parts = a.split(" ");
            assertEquals(2, parts.length);
            assertTrue(Arrays.asList(AliasGenerator.ADJECTIVES).contains(parts[0]));
            assertTrue(Arrays.asList(AliasGenerator.FRUITS).contains(parts[1]));
        }
        assertEquals(38, AliasGenerator.ADJECTIVES.length);
        assertEquals(26, AliasGenerator.FRUITS.length);
    }

    @Test
    public void fileKinds() {
        assertEquals(FileKinds.IMAGE, FileKinds.of("IMG_1.JPG", null));
        assertEquals(FileKinds.VIDEO, FileKinds.of("clip", "video/mp4"));
        assertEquals(FileKinds.APK, FileKinds.of("App-split_config.arm64_v8a.apk", null));
        assertEquals(FileKinds.DOCUMENT, FileKinds.of("notes.txt", "text/plain"));
        assertEquals(FileKinds.ARCHIVE, FileKinds.of("a.tar.gz", null));
        assertEquals(FileKinds.OTHER, FileKinds.of("noext", null));
        assertEquals(FileKinds.OTHER, FileKinds.of(".hidden", null));
        assertEquals("Apps", FileKinds.folderName(FileKinds.APK));
    }

    @Test
    public void receivedPathsCannotEscape() {
        assertEquals(Arrays.asList("Photos", "2024", "a.jpg"), Engine.safeSegments("Photos/2024/a.jpg"));
        assertEquals(Arrays.asList("etc", "passwd"), Engine.safeSegments("../../etc/passwd"));
        assertEquals(Arrays.asList("x", "y.txt"), Engine.safeSegments("x\\..\\y.txt"));
        assertEquals(Arrays.asList("file"), Engine.safeSegments("/../"));
        assertEquals(Arrays.asList("bashrc"), Engine.safeSegments(".bashrc"));
    }
}
