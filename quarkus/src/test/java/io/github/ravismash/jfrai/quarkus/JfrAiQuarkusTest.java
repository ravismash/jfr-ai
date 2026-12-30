package io.github.ravismash.jfrai.quarkus;

import io.github.ravismash.jfrai.AiChatEvent;
import io.github.ravismash.jfrai.AiInvocationEvent;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@QuarkusTestResource(FakeOpenAi.class)
class JfrAiQuarkusTest {

    @Inject
    Assistant assistant;

    @Inject
    JfrAiServiceObserver observer;

    @Test
    void recordsChatCallAndInvocationWithoutAnyCode() throws Exception {
        Path file = Files.createTempFile("jfr-ai-quarkus", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable(AiChatEvent.NAME);
            recording.enable(AiInvocationEvent.NAME);
            recording.start();
            assertEquals("Hello there", assistant.chat("Hi"));
            recording.stop();
            recording.dump(file);
        }
        List<RecordedEvent> events = RecordingFile.readAllEvents(file);
        List<RecordedEvent> chats = events.stream().filter(e -> e.getEventType().getName().equals(AiChatEvent.NAME)).toList();
        List<RecordedEvent> invocations = events.stream().filter(e -> e.getEventType().getName().equals(AiInvocationEvent.NAME)).toList();

        assertEquals(1, chats.size(), "one ai.ChatCall from the ChatModelListener bean");
        assertEquals("fake-model", chats.get(0).getString("responseModel"));
        assertEquals(1, invocations.size(), "one ai.Invocation from the CDI observers");
        RecordedEvent invocation = invocations.get(0);
        assertTrue(invocation.getString("service").endsWith("Assistant"), invocation.getString("service"));
        assertEquals("chat", invocation.getString("method"));
        assertEquals("completed", invocation.getString("outcome"));
        assertEquals(invocation.getString("invocationId"), chats.get(0).getString("invocationId"),
                "the chat call carries the invocation id, so the two can be joined");
        assertEquals(0, observer.openInvocations());
        Files.deleteIfExists(file);
    }
}
