package io.github.ravismash.jfrai;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;

import java.util.List;
import java.util.Map;

/** Answers after a fixed delay, with an optional provider processing-time header. Streams 3 events. */
class FakeHttpClient implements HttpClient {
    private final long delayMillis;
    private final Long processingMillis;

    FakeHttpClient(long delayMillis, Long processingMillis) {
        this.delayMillis = delayMillis;
        this.processingMillis = processingMillis;
    }

    private SuccessfulHttpResponse response(String body) {
        Map<String, List<String>> headers = processingMillis == null
                ? Map.of("content-type", List.of("application/json"))
                : Map.of("content-type", List.of("application/json"), "Openai-Processing-Ms", List.of(String.valueOf(processingMillis)));
        return SuccessfulHttpResponse.builder().statusCode(200).headers(headers).body(body).build();
    }

    @Override
    public SuccessfulHttpResponse execute(HttpRequest request) {
        FakeChatModel.sleep(delayMillis);
        return response("{\"answer\":\"SECRET-ANSWER-456\"}");
    }

    @Override
    public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
        FakeChatModel.sleep(delayMillis);
        listener.onOpen(response(null));
        for (int i = 0; i < 3; i++) {
            listener.onEvent(new ServerSentEvent("message", "tok" + i));
            FakeChatModel.sleep(20);
        }
        listener.onClose();
    }
}
