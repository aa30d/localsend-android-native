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
    public void recognisesObbFileNames() {
        assertEquals("com.example.game", ApkUtils.obbPackage("main.1042.com.example.game.obb"));
        assertEquals("com.example.game", ApkUtils.obbPackage("patch.7.com.example.game.obb"));
        assertEquals("com.ex_1.app", ApkUtils.obbPackage("Android/obb/com.ex_1.app/main.3.com.ex_1.app.obb"));
        assertEquals(null, ApkUtils.obbPackage("main.obb"));
        assertEquals(null, ApkUtils.obbPackage("main.x.com.example.obb"));
        assertEquals(null, ApkUtils.obbPackage("game.apk"));
    }

    @Test
    public void parsesAddressesFromQrCodes() {
        Models.Address a = Models.Address.parse("192.168.1.23:53317");
        assertEquals("192.168.1.23", a.ip);
        assertEquals(53317, a.port);
        a = Models.Address.parse(" 10.0.0.2 ");
        assertEquals("10.0.0.2", a.ip);
        assertEquals(Constants.PORT, a.port);
        a = Models.Address.parse("https://172.16.5.4:53318/api/localsend/v2/info");
        assertEquals("172.16.5.4", a.ip);
        assertEquals(53318, a.port);
        a = Models.Address.parse("192.168.1.255");
        assertEquals("192.168.1.255", a.ip);
        assertEquals(null, Models.Address.parse("hello"));
        assertEquals(null, Models.Address.parse("1.2.3.4.5"));
        assertEquals(null, Models.Address.parse("300.1.1.1"));
    }

    @Test
    public void persianAliasPutsFruitFirst() {
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 200; i++) {
            String a = AliasGenerator.generate(r, "fa");
            int sp = a.indexOf(' ');
            assertTrue(a, sp > 0);
            assertTrue(a, Arrays.asList(AliasGenerator.FRUITS_FA).contains(a.substring(0, sp)));
            assertTrue(a, Arrays.asList(AliasGenerator.ADJECTIVES_FA).contains(a.substring(sp + 1)));
        }
        assertEquals(38, AliasGenerator.ADJECTIVES_FA.length);
        assertEquals(26, AliasGenerator.FRUITS_FA.length);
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
