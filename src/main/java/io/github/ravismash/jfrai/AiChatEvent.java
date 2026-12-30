package io.github.ravismash.jfrai;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** One request to a chat model, from request sent to response or error. Never holds prompt text. */
@Name(AiChatEvent.NAME)
@Label("AI Chat Call")
@Category({"AI", "Model"})
@Description("A chat model call. Duration is request to response. Prompt and answer text are not recorded.")
@StackTrace(false)
public class AiChatEvent extends Event {
    public static final String NAME = "ai.ChatCall";

    @Label("Provider") public String provider;
    @Label("Requested Model") public String requestedModel;
    @Label("Response Model") public String responseModel;
    @Label("Invocation Id") public String invocationId;
    @Label("Messages") public int messages;
    @Label("Prompt Characters") public long promptChars;
    @Label("Tools Offered") public int toolsOffered;
    @Label("Input Tokens") public int inputTokens;
    @Label("Output Tokens") public int outputTokens;
    @Label("Finish Reason") public String finishReason;
    @Label("Tool Calls Requested") public int toolCallsRequested;
    @Label("Answer Characters") public long answerChars;
    @Label("Error") public String error;
}
