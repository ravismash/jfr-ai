package io.github.ravismash.jfrai;

import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The real OpenAI model and the real JDK HTTP client, against a local server that answers like OpenAI. */
class OpenAiEndToEndTest {

    @TempDir Path dir;
    private HttpServer server;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            FakeChatModel.sleep(300);
            byte[] body = """
                    {"id":"chatcmpl-1","object":"chat.completion","created":1,"model":"gpt-test",
                     "choices":[{"index":0,"message":{"role":"assistant","content":"It is sunny."},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("openai-processing-ms", "220");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void openAiCallIsSplitIntoProviderAndNetworkTime() throws Exception {
        ChatModel model = OpenAiChatModel.builder()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                .apiKey("test-key-not-real")
                .modelName("gpt-test")
                .httpClientBuilder(new JfrHttpClientBuilder())
                .listeners(List.of(new JfrChatModelListener()))
                .build();
        Recording r = Recordings.start();
        assertEquals("It is sunny.", model.chat("Weather in Jaipur? SECRET-PROMPT-123"));
        Path file = Recordings.stop(r, dir, "openai.jfr");

        RecordedEvent http = Recordings.read(file, AiHttpEvent.NAME).get(0);
        assertEquals("/v1/chat/completions", http.getString("path"));
        assertEquals(200, http.getInt("statusCode"));
        assertEquals(220, http.getLong("providerProcessing"));

        JfrAiReport.SlowCall c = JfrAiReport.analyze(file, Duration.ofMillis(250)).get(0);
        assertEquals("chat", c.type());
        assertEquals("gpt-test", c.name());
        assertTrue(c.http().compareTo(Duration.ofMillis(300)) >= 0, "http " + c.http());
        assertEquals(220, c.providerProcessing().toMillis());
        assertTrue(c.network().compareTo(Duration.ofMillis(70)) >= 0, "network " + c.network());
        assertFalse(Recordings.contains(file, "SECRET-PROMPT-123"));
        assertFalse(Recordings.contains(file, "test-key-not-real"));
        System.out.print(JfrAiReport.render(List.of(c), Duration.ofMillis(250)));
    }
}
