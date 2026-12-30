package io.github.ravismash.jfrai;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

final class Recordings {
    private Recordings() {}

    static Recording start() {
        Recording r = new Recording();
        r.enable(AiChatEvent.NAME);
        r.enable(AiToolCallEvent.NAME);
        r.enable(AiGuardrailEvent.NAME);
        r.enable(AiInvocationEvent.NAME);
        r.enable(AiHttpEvent.NAME);
        r.enable(JfrAiReport.GC_PAUSE).withThreshold(Duration.ZERO);
        r.enable(JfrAiReport.PINNED).withThreshold(Duration.ZERO);
        r.enable(JfrAiReport.MONITOR).withThreshold(Duration.ofMillis(1));
        r.enable(JfrAiReport.CPU);
        r.enable(JfrAiReport.SYS_PROP);
        r.enable(JfrAiReport.JVM_INFO);
        r.start();
        return r;
    }

    static Path stop(Recording r, Path dir, String name) throws Exception {
        r.stop();
        Path file = dir.resolve(name);
        r.dump(file);
        r.close();
        return file;
    }

    static List<RecordedEvent> read(Path file, String type) throws Exception {
        return RecordingFile.readAllEvents(file).stream()
                .filter(e -> e.getEventType().getName().equals(type)).toList();
    }

    static boolean contains(Path file, String text) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        return new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains(text);
    }
}
