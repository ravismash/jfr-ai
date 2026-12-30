package io.github.ravismash.jfrai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;

import java.util.Map;

/**
 * Records every chat model call as an {@link AiChatEvent}.
 * Add it to a model with {@code .listeners(List.of(new JfrChatModelListener()))}.
 * Costs almost nothing when no JFR recording is running.
 */
public class JfrChatModelListener implements ChatModelListener {

    private static final Object KEY = new Object();

    @Override
    public void onRequest(ChatModelRequestContext ctx) {
        AiChatEvent event = new AiChatEvent();
        if (!event.isEnabled()) return;
        event.begin();
        ChatRequest request = ctx.chatRequest();
        event.provider = Texts.str(ctx.modelProvider());
        event.invocationId = Texts.str(ctx.invocationId());
        if (request != null) {
            event.requestedModel = request.modelName();
            event.messages = request.messages() == null ? 0 : request.messages().size();
            event.promptChars = Texts.chars(request.messages());
            event.toolsOffered = request.toolSpecifications() == null ? 0 : request.toolSpecifications().size();
        }
        ctx.attributes().put(KEY, event);
    }

    @Override
    public void onResponse(ChatModelResponseContext ctx) {
        AiChatEvent event = take(ctx.attributes());
        if (event == null) return;
        event.end();
        ChatResponse response = ctx.chatResponse();
        if (response != null) {
            event.responseModel = response.modelName();
            event.finishReason = Texts.str(response.finishReason());
            TokenUsage usage = response.tokenUsage();
            if (usage != null) {
                event.inputTokens = usage.inputTokenCount() == null ? 0 : usage.inputTokenCount();
                event.outputTokens = usage.outputTokenCount() == null ? 0 : usage.outputTokenCount();
            }
            AiMessage ai = response.aiMessage();
            if (ai != null) {
                event.answerChars = Texts.len(ai.text());
                event.toolCallsRequested = ai.hasToolExecutionRequests() ? ai.toolExecutionRequests().size() : 0;
            }
        }
        event.commit();
    }

    @Override
    public void onError(ChatModelErrorContext ctx) {
        AiChatEvent event = take(ctx.attributes());
        if (event == null) return;
        event.end();
        event.error = Texts.errorType(ctx.error());
        event.commit();
    }

    private static AiChatEvent take(Map<Object, Object> attributes) {
        return attributes == null ? null : (AiChatEvent) attributes.remove(KEY);
    }
}
