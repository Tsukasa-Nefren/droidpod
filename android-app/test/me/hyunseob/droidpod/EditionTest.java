package me.hyunseob.droidpod;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** An answer that sends the user to Android's settings names the app as it is listed there, in both editions. */
final class EditionTest {
    private static final Pattern FIXED = Pattern.compile(
            "The DroidPod accessibility service|(?:granted|enabled|access) for DroidPod|Grant it to DroidPod|Apps > DroidPod");

    static void run() throws Exception {
        File[] sources = new File(System.getProperty("droidpod.res.dir"), "../src/me/hyunseob/droidpod").listFiles();
        Check.that(sources != null && sources.length > 50, "the sources are there");
        if (sources == null) return;
        for (File f : sources) {
            if (!f.getName().endsWith(".java")) continue;
            Matcher m = FIXED.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            Check.eq("", m.find() ? m.group() : "", f.getName() + " takes the name from Edition");
        }
    }

    private EditionTest() {
    }
}
