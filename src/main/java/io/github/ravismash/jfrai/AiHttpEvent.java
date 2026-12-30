package io.github.ravismash.jfrai;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/**
 * One HTTP exchange with a model provider. Only the host and path are kept: the query string can
 * hold an API key, and request and response bodies are recorded as sizes only.
 */
@Name(AiHttpEvent.NAME)
@Label("AI HTTP Exchange")
@Category({"AI", "HTTP"})
@Description("An HTTP request to a model provider, from sending it to the end of the response.")
@StackTrace(false)
public class AiHttpEvent extends Event {
    public static final String NAME = "ai.HttpExchange";

    @Label("Method") public String method;
    @Label("Host") public String host;
    @Label("Path") public String path;
    @Label("Status Code") public int statusCode;
    @Label("Streaming") public boolean streaming;
    @Label("Request Characters") public long requestChars;
    @Label("Response Characters") public long responseChars;
    @Label("Streamed Events") public int streamedEvents;

    @Label("Provider Processing")
    @Description("Time the provider says it spent, from a response header such as openai-processing-ms. -1 if the provider sends none.")
    @Timespan(Timespan.MILLISECONDS)
    public long providerProcessing = -1;

    @Label("Time To First Event")
    @Description("Streaming only: time from sending the request to the first server-sent event.")
    @Timespan(Timespan.NANOSECONDS)
    public long timeToFirstEvent = -1;

    @Label("Failed") public boolean failed;
    @Label("Error") public String error;
}
