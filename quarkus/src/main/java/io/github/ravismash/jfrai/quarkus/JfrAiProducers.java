package io.github.ravismash.jfrai.quarkus;

import dev.langchain4j.model.chat.listener.ChatModelListener;
import io.github.ravismash.jfrai.JfrChatModelListener;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * Quarkus LangChain4j adds every {@link ChatModelListener} bean to the chat models it creates, so
 * this producer is all it takes to record each model call as an {@code ai.ChatCall} event.
 */
@Singleton
public class JfrAiProducers {

    @Produces
    @Singleton
    ChatModelListener jfrChatModelListener() {
        return new JfrChatModelListener();
    }
}
