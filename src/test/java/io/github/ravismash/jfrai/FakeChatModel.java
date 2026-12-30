package io.github.ravismash.jfrai;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

import java.util.List;

/** Answers after a fixed delay. Asks for the first offered tool once, then answers with text. */
class FakeChatModel implements ChatModel {
    private final List<ChatModelListener> listeners;
    private final long delayMillis;
    volatile boolean fail;

    FakeChatModel(long delayMillis, ChatModelListener... listeners) {
        this.delayMillis = delayMillis;
        this.listeners = List.of(listeners);
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        sleep(delayMillis);
        if (fail) throw new IllegalStateException("provider said no: SECRET-PROMPT-123");
        boolean hadToolResult = false;
        for (ChatMessage m : request.messages()) hadToolResult |= m instanceof ToolExecutionResultMessage;
        AiMessage answer;
        FinishReason reason;
        if (!hadToolResult && request.toolSpecifications() != null && !request.toolSpecifications().isEmpty()) {
            answer = AiMessage.from(List.of(ToolExecutionRequest.builder()
                    .id("call-1").name(request.toolSpecifications().get(0).name()).arguments("{\"arg0\":\"Jaipur\"}").build()));
            reason = FinishReason.TOOL_EXECUTION;
        } else {
            answer = AiMessage.from("It is sunny.");
            reason = FinishReason.STOP;
        }
        return ChatResponse.builder().aiMessage(answer).modelName("fake-model-1")
                .tokenUsage(new TokenUsage(120, 7)).finishReason(reason).build();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return listeners;
    }

    @Override
    public ModelProvider provider() {
        return ModelProvider.OTHER;
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
