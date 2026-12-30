package io.github.ravismash.jfrai;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpMethod;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.data.message.AiMessage;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JfrHttpClientTest {

    @TempDir Path dir;

    private static HttpRequest request() {
        return HttpRequest.builder().method(HttpMethod.POST)
                .url("https://api.example.test/v1/chat/completions?key=SECRET-KEY-789")
                .body("{\"prompt\":\"SECRET-PROMPT-123\"}").build();
    }

    /** A model that sends one HTTP request, then spends some time on the client side (parsing, mapping). */
    static final class HttpChatModel implements ChatModel {
        private final HttpClient http;
        private final long clientSideMillis;
        private final List<ChatModelListener> listeners;

        HttpChatModel(HttpClient http, long clientSideMillis, ChatModelListener... listeners) {
            this.http = http;
            this.clientSideMillis = clientSideMillis;
            this.listeners = List.of(listeners);
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            http.execute(request());
            FakeChatModel.sleep(clientSideMillis);
            return ChatResponse.builder().aiMessage(AiMessage.from("ok")).modelName("http-model-1").build();
        }

        @Override public List<ChatModelListener> listeners() { return listeners; }
        @Override public ModelProvider provider() { return ModelProvider.OTHER; }
    }

    @Test
    void exchangeIsRecordedWithoutQueryOrBodies() throws Exception {
        HttpClient client = new JfrHttpClientBuilder(new FakeBuilder(new FakeHttpClient(60, 40L))).build();
        Recording r = Recordings.start();
        client.execute(request());
        Path file = Recordings.stop(r, dir, "http.jfr");

        List<RecordedEvent> events = Recordings.read(file, AiHttpEvent.NAME);
        assertEquals(1, events.size());
        RecordedEvent e = events.get(0);
        assertEquals("POST", e.getString("method"));
        assertEquals("api.example.test", e.getString("host"));
        assertEquals("/v1/chat/completions", e.getString("path"));
        assertEquals(200, e.getInt("statusCode"));
        assertEquals(40, e.getLong("providerProcessing"));
        assertTrue(e.getLong("requestChars") > 0);
        assertTrue(e.getLong("responseChars") > 0);
        assertTrue(e.getDuration().compareTo(Duration.ofMillis(60)) >= 0, "duration " + e.getDuration());
        assertFalse(Recordings.contains(file, "SECRET-KEY-789"), "the query string can hold an API key");
        assertFalse(Recordings.contains(file, "SECRET-PROMPT-123"), "request body must not be recorded");
        assertFalse(Recordings.contains(file, "SECRET-ANSWER-456"), "response body must not be recorded");
    }

    @Test
    void streamingRecordsTimeToFirstEvent() throws Exception {
        HttpClient client = JfrHttpClient.wrap(new FakeHttpClient(80, null));
        AtomicInteger seen = new AtomicInteger();
        Recording r = Recordings.start();
        client.execute(request(), new ServerSentEventListener() {
            @Override public void onEvent(dev.langchain4j.http.client.sse.ServerSentEvent event) { seen.incrementAndGet(); }
            @Override public void onError(Throwable t) { fail(t); }
        });
        Path file = Recordings.stop(r, dir, "sse.jfr");

        assertEquals(3, seen.get(), "events still reach the caller's listener");
        RecordedEvent e = Recordings.read(file, AiHttpEvent.NAME).get(0);
        assertTrue(e.getBoolean("streaming"));
        assertEquals(3, e.getInt("streamedEvents"));
        assertEquals(-1, e.getLong("providerProcessing"));
        long ttfe = e.getLong("timeToFirstEvent");
        assertTrue(ttfe >= Duration.ofMillis(80).toNanos(), "ttfe " + ttfe);
        assertTrue(e.getDuration().toNanos() > ttfe, "the stream ends after its first event");
    }

    @Test
    void reportSplitsSlowCallIntoProviderNetworkAndOutsideHttp() throws Exception {
        HttpClient client = JfrHttpClient.wrap(new FakeHttpClient(300, 200L));
        ChatModel model = new HttpChatModel(client, 150, new JfrChatModelListener());
        Recording r = Recordings.start();
        model.chat("hello");
        Path file = Recordings.stop(r, dir, "split.jfr");

        JfrAiReport.SlowCall c = JfrAiReport.analyze(file, Duration.ofMillis(300)).get(0);
        assertEquals("chat", c.type());
        assertTrue(c.hasHttp());
        assertTrue(c.http().compareTo(Duration.ofMillis(300)) >= 0, "http " + c.http());
        assertEquals(200, c.providerProcessing().toMillis());
        assertTrue(c.network().compareTo(Duration.ofMillis(100)) >= 0, "network " + c.network());
        assertTrue(c.outsideHttp().compareTo(Duration.ofMillis(140)) >= 0, "outside " + c.outsideHttp());
        String text = JfrAiReport.render(List.of(c), Duration.ofMillis(300));
        assertTrue(text.contains("provider   200"), text);
    }

    /** Runs one call (400 ms HTTP wait, then 300 ms client-side work) and forces a GC after {@code gcAtMillis}. */
    private JfrAiReport.SlowCall callWithGcAt(long gcAtMillis, String name) throws Exception {
        HttpClient client = JfrHttpClient.wrap(new FakeHttpClient(400, 350L));
        ChatModel model = new HttpChatModel(client, 300, new JfrChatModelListener());
        Recording r = Recordings.start();
        Thread caller = new Thread(() -> model.chat("hello"), "gc-caller");
        caller.start();
        Thread.sleep(gcAtMillis);
        System.gc();
        caller.join();
        Path file = Recordings.stop(r, dir, name);
        assertFalse(Recordings.read(file, JfrAiReport.GC_PAUSE).isEmpty(), "System.gc() should record a pause");
        return JfrAiReport.analyze(file, Duration.ofMillis(500)).get(0);
    }

    @Test
    void gcPauseWhileWaitingForTheProviderIsNotBlamed() throws Exception {
        JfrAiReport.SlowCall c = callWithGcAt(150, "gc-inside.jfr");
        assertTrue(c.hasHttp());
        assertEquals(Duration.ZERO, c.gcPause(), "the thread was only waiting for the reply");
    }

    @Test
    void gcPauseDuringClientSideWorkIsBlamed() throws Exception {
        JfrAiReport.SlowCall c = callWithGcAt(550, "gc-outside.jfr");
        assertTrue(c.hasHttp());
        assertTrue(c.gcPause().toNanos() > 0, "pause during parsing delays the call, got " + c.gcPause());
        assertTrue(c.gcPause().compareTo(c.outsideHttp()) <= 0, "GC can only explain time outside HTTP");
    }

    /** A model that sends one HTTP request, then runs {@code afterReply} as its client-side work. */
    static final class PhasedChatModel implements ChatModel {
        private final HttpClient http;
        private final Runnable afterReply;
        private final List<ChatModelListener> listeners = List.of(new JfrChatModelListener());

        PhasedChatModel(HttpClient http, Runnable afterReply) {
            this.http = http;
            this.afterReply = afterReply;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            http.execute(request());
            afterReply.run();
            return ChatResponse.builder().aiMessage(AiMessage.from("ok")).modelName("phased-model-1").build();
        }

        @Override public List<ChatModelListener> listeners() { return listeners; }
        @Override public ModelProvider provider() { return ModelProvider.OTHER; }
    }

    /** Caller on a virtual thread: 400 ms HTTP wait, then 350 ms client-side work. Another thread pins after {@code pinAtMillis}. */
    private JfrAiReport.SlowCall starvedCall(long pinAtMillis, Runnable pin, String name) throws Exception {
        ChatModel model = new PhasedChatModel(JfrHttpClient.wrap(new FakeHttpClient(400, 350L)), () -> FakeChatModel.sleep(350));
        Recording r = Recordings.start();
        Thread caller = Thread.ofVirtual().name("ai-caller").start(() -> model.chat("hello"));
        Thread.sleep(pinAtMillis);
        Thread pinner = Thread.ofVirtual().name("legacy-tool").start(pin);
        caller.join();
        pinner.join();
        Path file = Recordings.stop(r, dir, name);
        // Pretend there is one carrier, so the other thread's pinning would block this call if it were ready to run.
        return JfrAiReport.analyze(file, Duration.ofMillis(500), 1).stream()
                .filter(c -> c.thread().equals("ai-caller")).findFirst().orElseThrow();
    }

    @Test
    void carriersPinnedWhileWaitingForTheReplyIsNotStarvation() throws Exception {
        JfrAiReport.SlowCall c = starvedCall(50, Pinning.InitC::touch, "starve-inside.jfr");
        assertTrue(c.hasHttp());
        assertEquals(Duration.ZERO, c.carrierStarved(), "the caller was waiting for the reply, not ready to run");
    }

    @Test
    void carriersPinnedDuringClientSideWorkIsStarvation() throws Exception {
        JfrAiReport.SlowCall c = starvedCall(450, Pinning.InitD::touch, "starve-outside.jfr");
        assertTrue(c.carrierStarved().compareTo(Duration.ofMillis(200)) >= 0, "starved " + c.carrierStarved());
        assertTrue(c.carrierStarved().compareTo(c.outsideHttp()) <= 0, "starvation can only explain time outside HTTP");
    }

    @Test
    void ownPinningWhileWaitingForTheReplyIsNotCounted() throws Exception {
        // an HTTP client that blocks inside a class initializer: the caller is pinned for its whole wait
        HttpClient pinnedClient = JfrHttpClient.wrap(new FakeHttpClient(0, 250L) {
            @Override
            public dev.langchain4j.http.client.SuccessfulHttpResponse execute(HttpRequest request) {
                Pinning.InitE.touch();
                return super.execute(request);
            }
        });
        ChatModel model = new PhasedChatModel(pinnedClient, () -> FakeChatModel.sleep(250));
        Recording r = Recordings.start();
        Thread vt = Thread.ofVirtual().name("ai-caller").start(() -> model.chat("hello"));
        vt.join();
        Path file = Recordings.stop(r, dir, "own-inside.jfr");
        assertFalse(Recordings.read(file, JfrAiReport.PINNED).isEmpty(), "the wait should be pinned");
        JfrAiReport.SlowCall c = JfrAiReport.analyze(file, Duration.ofMillis(400)).get(0);
        assertEquals(Duration.ZERO, c.pinned());
    }

    @Test
    void ownPinningDuringClientSideWorkIsCounted() throws Exception {
        ChatModel model = new PhasedChatModel(JfrHttpClient.wrap(new FakeHttpClient(250, 200L)), Pinning.InitF::touch);
        Recording r = Recordings.start();
        Thread vt = Thread.ofVirtual().name("ai-caller").start(() -> model.chat("hello"));
        vt.join();
        Path file = Recordings.stop(r, dir, "own-outside.jfr");
        JfrAiReport.SlowCall c = JfrAiReport.analyze(file, Duration.ofMillis(400)).get(0);
        assertTrue(c.pinned().compareTo(Duration.ofMillis(250)) >= 0, "pinned " + c.pinned());
        assertTrue(c.pinned().compareTo(c.outsideHttp()) <= 0, "own pinning can only explain time outside HTTP");
    }

    @Test
    void callWithoutWrappedClientHasNoHttpBreakdown() throws Exception {
        FakeChatModel model = new FakeChatModel(250, new JfrChatModelListener());
        Recording r = Recordings.start();
        model.chat("hello");
        Path file = Recordings.stop(r, dir, "nohttp.jfr");

        JfrAiReport.SlowCall c = JfrAiReport.analyze(file, Duration.ofMillis(200)).get(0);
        assertFalse(c.hasHttp());
        assertFalse(c.hasProviderProcessing());
        assertEquals(Duration.ZERO, c.network());
        assertFalse(JfrAiReport.render(List.of(c), Duration.ofMillis(200)).contains("http"));
    }

    @Test
    void processingHeaderParsing() {
        List<String> names = JfrHttpClientBuilder.DEFAULT_PROCESSING_HEADERS;
        assertEquals(512, JfrHttpClient.processingMillis(Map.of("OpenAI-Processing-Ms", List.of("512")), names));
        assertEquals(13, JfrHttpClient.processingMillis(Map.of("openai-processing-ms", List.of(" 12.6 ")), names));
        assertEquals(-1, JfrHttpClient.processingMillis(Map.of("openai-processing-ms", List.of("soon")), names));
        assertEquals(-1, JfrHttpClient.processingMillis(Map.of("x-other", List.of("5")), names));
        assertEquals(-1, JfrHttpClient.processingMillis(null, names));
        assertEquals(7, JfrHttpClient.processingMillis(Map.of("x-took-ms", List.of("7")), List.of("x-took-ms")));
    }

    /** Builder that returns a fixed client, standing in for the JDK or Apache HTTP client. */
    static final class FakeBuilder implements dev.langchain4j.http.client.HttpClientBuilder {
        private final HttpClient client;
        private Duration connect = Duration.ofSeconds(1), read = Duration.ofSeconds(1);
        FakeBuilder(HttpClient client) { this.client = client; }
        @Override public Duration connectTimeout() { return connect; }
        @Override public FakeBuilder connectTimeout(Duration d) { connect = d; return this; }
        @Override public Duration readTimeout() { return read; }
        @Override public FakeBuilder readTimeout(Duration d) { read = d; return this; }
        @Override public HttpClient build() { return client; }
    }
}
