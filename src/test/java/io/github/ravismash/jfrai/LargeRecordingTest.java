package io.github.ravismash.jfrai;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** The report must read a big production recording in a small heap. */
class LargeRecordingTest {

    @TempDir Path dir;

    @Name("test.Filler")
    static class Filler extends Event {
        String payload;
        long counter;
    }

    @Test
    void reportReadsLargeRecordingInSmallHeap() throws Exception {
        FakeChatModel model = new FakeChatModel(220, new JfrChatModelListener());
        Recording r = Recordings.start();
        r.enable(Filler.class).withoutStackTrace();
        String payload = "filler-".repeat(20);
        for (int i = 0; i < 1_000_000; i++) {
            Filler f = new Filler();
            f.payload = payload;
            f.counter = i;
            f.commit();
            if (i % 400_000 == 0) model.chat("hello");
        }
        Path file = Recordings.stop(r, dir, "large.jfr");
        assertTrue(file.toFile().length() > 10_000_000, "recording should be large, was " + file.toFile().length());

        // A fresh JVM with a heap far smaller than the parsed events: loading them all runs out of memory.
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process p = new ProcessBuilder(java, "-Xmx48m", "-cp", System.getProperty("java.class.path"),
                JfrAiReport.class.getName(), file.toString(), "200")
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(120, TimeUnit.SECONDS), "report timed out");
        assertEquals(0, p.exitValue(), out);
        assertTrue(out.contains("Slow AI calls (>= 200 ms): 3"), out);
    }
}
