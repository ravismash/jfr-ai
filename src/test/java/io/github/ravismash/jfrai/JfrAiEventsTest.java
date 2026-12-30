package io.github.ravismash.jfrai;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.guardrail.InputGuardrail;
import dev.langchain4j.guardrail.InputGuardrailResult;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolExecutor;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JfrAiEventsTest {

    @TempDir Path dir;

    interface Assistant {
        String ask(String question);
    }

    static class Weather {
        @Tool("Weather for a city")
        String weather(String city) {
            FakeChatModel.sleep(40);
            return "sunny in " + city;
        }
    }

    static class AllowAll implements InputGuardrail {
        @Override
        public InputGuardrailResult validate(UserMessage userMessage) {
            return success();
        }
    }

    @Test
    void aiServiceCallRecordsChatToolGuardrailAndInvocationWithoutText() throws Exception {
        JfrAiServiceListeners services = new JfrAiServiceListeners();
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(new FakeChatModel(30, new JfrChatModelListener()))
                .tools(new Weather())
                .inputGuardrails(new AllowAll())
                .registerListeners(services.all())
                .build();

        Recording r = Recordings.start();
        String answer = assistant.ask("Weather in Jaipur? SECRET-PROMPT-123");
        Path file = Recordings.stop(r, dir, "service.jfr");

        assertEquals("It is sunny.", answer);
        List<RecordedEvent> chats = Recordings.read(file, AiChatEvent.NAME);
        assertEquals(2, chats.size(), "tool request, then final answer");
        RecordedEvent first = chats.get(0);
        assertEquals("OTHER", first.getString("provider"));
        assertEquals("fake-model-1", first.getString("responseModel"));
        assertEquals(120, first.getInt("inputTokens"));
        assertEquals(7, first.getInt("outputTokens"));
        assertEquals("TOOL_EXECUTION", first.getString("finishReason"));
        assertEquals(1, first.getInt("toolCallsRequested"));
        assertEquals(1, first.getInt("toolsOffered"));
        assertTrue(first.getLong("promptChars") >= "Weather in Jaipur? SECRET-PROMPT-123".length());
        assertTrue(first.getDuration().compareTo(Duration.ofMillis(25)) >= 0);
        assertEquals("STOP", chats.get(1).getString("finishReason"));

        List<RecordedEvent> tools = Recordings.read(file, AiToolCallEvent.NAME);
        assertEquals(1, tools.size());
        assertEquals("weather", tools.get(0).getString("tool"));
        assertEquals("call-1", tools.get(0).getString("toolCallId"));
        assertFalse(tools.get(0).getBoolean("failed"));
        assertEquals("sunny in Jaipur".length(), tools.get(0).getLong("resultChars"));

        List<RecordedEvent> guardrails = Recordings.read(file, AiGuardrailEvent.NAME);
        assertEquals(1, guardrails.size());
        assertEquals("input", guardrails.get(0).getString("kind"));
        assertEquals("SUCCESS", guardrails.get(0).getString("result"));

        List<RecordedEvent> invocations = Recordings.read(file, AiInvocationEvent.NAME);
        assertEquals(1, invocations.size());
        RecordedEvent inv = invocations.get(0);
        assertEquals("completed", inv.getString("outcome"));
        assertEquals("ask", inv.getString("method"));
        assertTrue(inv.getString("service").endsWith("Assistant"));
        assertEquals(inv.getString("invocationId"), tools.get(0).getString("invocationId"));
        assertEquals(inv.getString("invocationId"), guardrails.get(0).getString("invocationId"));
        assertTrue(inv.getDuration().compareTo(Duration.ofMillis(60)) >= 0, "covers both model calls");
        assertEquals(0, services.openInvocations());

        assertFalse(Recordings.contains(file, "SECRET-PROMPT-123"), "prompt text must never reach the recording");
        assertFalse(Recordings.contains(file, "Jaipur"), "tool arguments and results must never reach the recording");
    }

    @Test
    void failedModelCallRecordsErrorTypeOnly() throws Exception {
        FakeChatModel model = new FakeChatModel(5, new JfrChatModelListener());
        model.fail = true;
        Recording r = Recordings.start();
        assertThrows(RuntimeException.class, () -> model.chat("hi"));
        Path file = Recordings.stop(r, dir, "error.jfr");

        List<RecordedEvent> chats = Recordings.read(file, AiChatEvent.NAME);
        assertEquals(1, chats.size());
        assertNotNull(chats.get(0).getString("error"));
        assertFalse(Recordings.contains(file, "SECRET-PROMPT-123"), "error messages can echo prompts, so only the type is kept");
    }

    @Test
    void wrappedToolHasDurationAndFailureFlag() throws Exception {
        ToolExecutor slow = JfrToolExecutor.wrap((req, mem) -> {
            FakeChatModel.sleep(50);
            return "done";
        });
        ToolExecutor broken = JfrToolExecutor.wrap((req, mem) -> {
            throw new IllegalArgumentException("bad");
        });
        ToolExecutionRequest req = ToolExecutionRequest.builder().id("t1").name("slowTool").arguments("{}").build();

        Recording r = Recordings.start();
        assertEquals("done", slow.execute(req, null));
        assertThrows(IllegalArgumentException.class, () -> broken.execute(req, null));
        Path file = Recordings.stop(r, dir, "tools.jfr");

        List<RecordedEvent> tools = Recordings.read(file, AiToolCallEvent.NAME);
        assertEquals(2, tools.size());
        assertTrue(tools.get(0).getDuration().compareTo(Duration.ofMillis(45)) >= 0);
        assertFalse(tools.get(0).getBoolean("failed"));
        assertTrue(tools.get(1).getBoolean("failed"));
        assertEquals(IllegalArgumentException.class.getName(), tools.get(1).getString("error"));
        assertSame(slow, JfrToolExecutor.wrap(slow), "wrapping twice must not double-record");
    }

    @Test
    void noRecordingMeansNoEventsAndNoLeaks() {
        JfrAiServiceListeners services = new JfrAiServiceListeners();
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(new FakeChatModel(1, new JfrChatModelListener()))
                .registerListeners(services.all())
                .build();
        assertEquals("It is sunny.", assistant.ask("hi"));
        assertEquals(0, services.openInvocations());
    }
}
