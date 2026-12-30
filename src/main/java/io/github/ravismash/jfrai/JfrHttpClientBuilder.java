package io.github.ravismash.jfrai;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpClientBuilderLoader;

import java.time.Duration;
import java.util.List;

/**
 * Wraps a LangChain4j {@link HttpClientBuilder} so every provider request becomes an
 * {@link AiHttpEvent}. Pass it to a model builder that accepts {@code httpClientBuilder(...)}:
 *
 * <pre>OpenAiChatModel.builder().httpClientBuilder(new JfrHttpClientBuilder())...</pre>
 */
public final class JfrHttpClientBuilder implements HttpClientBuilder {

    /** Response headers that carry the provider's own processing time in milliseconds. */
    public static final List<String> DEFAULT_PROCESSING_HEADERS = List.of("openai-processing-ms");

    private final HttpClientBuilder delegate;
    private List<String> processingHeaders = DEFAULT_PROCESSING_HEADERS;

    /** Wraps the HTTP client LangChain4j finds on the classpath. */
    public JfrHttpClientBuilder() {
        this(HttpClientBuilderLoader.loadHttpClientBuilder());
    }

    public JfrHttpClientBuilder(HttpClientBuilder delegate) {
        this.delegate = delegate;
    }

    /** Header names to read the provider's processing time from, first match wins. */
    public JfrHttpClientBuilder processingHeaders(List<String> headers) {
        this.processingHeaders = List.copyOf(headers);
        return this;
    }

    @Override public Duration connectTimeout() { return delegate.connectTimeout(); }

    @Override
    public HttpClientBuilder connectTimeout(Duration timeout) {
        delegate.connectTimeout(timeout);
        return this;
    }

    @Override public Duration readTimeout() { return delegate.readTimeout(); }

    @Override
    public HttpClientBuilder readTimeout(Duration timeout) {
        delegate.readTimeout(timeout);
        return this;
    }

    @Override
    public HttpClientBuilder followRedirects(boolean follow) {
        delegate.followRedirects(follow);
        return this;
    }

    @Override
    public HttpClient build() {
        return JfrHttpClient.wrap(delegate.build(), processingHeaders);
    }
}
