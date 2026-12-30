package io.github.ravismash.jfrai;

import dev.langchain4j.exception.HttpException;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventContext;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** An {@link HttpClient} that records each exchange as an {@link AiHttpEvent}. */
public final class JfrHttpClient implements HttpClient {

    private final HttpClient delegate;
    private final List<String> processingHeaders;

    private JfrHttpClient(HttpClient delegate, List<String> processingHeaders) {
        this.delegate = delegate;
        this.processingHeaders = processingHeaders;
    }

    public static HttpClient wrap(HttpClient delegate) {
        return wrap(delegate, JfrHttpClientBuilder.DEFAULT_PROCESSING_HEADERS);
    }

    public static HttpClient wrap(HttpClient delegate, List<String> processingHeaders) {
        return delegate instanceof JfrHttpClient ? delegate : new JfrHttpClient(delegate, List.copyOf(processingHeaders));
    }

    @Override
    public SuccessfulHttpResponse execute(HttpRequest request) {
        AiHttpEvent event = start(request, false);
        try {
            SuccessfulHttpResponse response = delegate.execute(request);
            response(event, response);
            if (event != null) event.responseChars = Texts.len(response.body());
            commit(event);
            return response;
        } catch (RuntimeException | Error e) {
            fail(event, e);
            throw e;
        }
    }

    @Override
    public CompletableFuture<SuccessfulHttpResponse> executeAsync(HttpRequest request) {
        AiHttpEvent event = start(request, false);
        return delegate.executeAsync(request).whenComplete((response, error) -> {
            if (error != null) {
                fail(event, error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
            } else {
                response(event, response);
                if (event != null) event.responseChars = Texts.len(response.body());
                commit(event);
            }
        });
    }

    @Override
    public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
        AiHttpEvent event = start(request, true);
        if (event == null) {
            delegate.execute(request, parser, listener);
            return;
        }
        long startNanos = System.nanoTime();
        AtomicBoolean done = new AtomicBoolean();
        ServerSentEventListener recording = new ServerSentEventListener() {
            @Override
            public void onOpen(SuccessfulHttpResponse response) {
                response(event, response);
                listener.onOpen(response);
            }

            @Override
            public void onEvent(ServerSentEvent e, ServerSentEventContext context) {
                count(e);
                listener.onEvent(e, context);
            }

            @Override
            public void onEvent(ServerSentEvent e) {
                count(e);
                listener.onEvent(e);
            }

            private void count(ServerSentEvent e) {
                if (event.streamedEvents++ == 0) event.timeToFirstEvent = System.nanoTime() - startNanos;
                event.responseChars += Texts.len(e.data());
            }

            @Override
            public void onError(Throwable t) {
                if (done.compareAndSet(false, true)) fail(event, t);
                listener.onError(t);
            }

            @Override
            public void onClose() {
                if (done.compareAndSet(false, true)) commit(event);
                listener.onClose();
            }
        };
        try {
            delegate.execute(request, parser, recording);
        } catch (RuntimeException | Error e) {
            if (done.compareAndSet(false, true)) fail(event, e);
            throw e;
        }
    }

    private static AiHttpEvent start(HttpRequest request, boolean streaming) {
        AiHttpEvent event = new AiHttpEvent();
        if (!event.isEnabled()) return null;
        event.begin();
        event.streaming = streaming;
        if (request != null) {
            event.method = Texts.str(request.method());
            event.requestChars = Texts.len(request.body());
            try {
                URI uri = URI.create(request.url());
                event.host = uri.getHost();
                event.path = uri.getPath(); // never the query: it can hold an API key
            } catch (RuntimeException ignored) {
                // unparsable URL: leave host and path empty rather than risk recording secrets
            }
        }
        return event;
    }

    private void response(AiHttpEvent event, SuccessfulHttpResponse response) {
        if (event == null || response == null) return;
        event.statusCode = response.statusCode();
        event.providerProcessing = processingMillis(response.headers(), processingHeaders);
    }

    static long processingMillis(Map<String, List<String>> headers, List<String> names) {
        if (headers == null) return -1;
        for (String name : names) {
            for (Map.Entry<String, List<String>> h : headers.entrySet()) {
                if (h.getKey() == null || !h.getKey().equalsIgnoreCase(name) || h.getValue() == null) continue;
                for (String v : h.getValue()) {
                    try {
                        long ms = Math.round(Double.parseDouble(v.trim()));
                        if (ms >= 0) return ms;
                    } catch (RuntimeException ignored) {
                        // not a number: try the next header
                    }
                }
            }
        }
        return -1;
    }

    private static void commit(AiHttpEvent event) {
        if (event == null) return;
        event.end();
        event.commit();
    }

    private static void fail(AiHttpEvent event, Throwable t) {
        if (event == null) return;
        event.failed = true;
        event.error = Texts.errorType(t);
        if (t instanceof HttpException h) event.statusCode = h.statusCode();
        commit(event);
    }
}
