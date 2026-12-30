package io.github.ravismash.jfrai.quarkus;

import dev.langchain4j.observability.api.event.AiServiceCancelledEvent;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.event.AiServiceErrorEvent;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.event.InputGuardrailExecutedEvent;
import dev.langchain4j.observability.api.event.OutputGuardrailExecutedEvent;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import dev.langchain4j.observability.api.listener.AiServiceCancelledListener;
import dev.langchain4j.observability.api.listener.AiServiceCompletedListener;
import dev.langchain4j.observability.api.listener.AiServiceErrorListener;
import dev.langchain4j.observability.api.listener.AiServiceStartedListener;
import dev.langchain4j.observability.api.listener.InputGuardrailExecutedListener;
import dev.langchain4j.observability.api.listener.OutputGuardrailExecutedListener;
import dev.langchain4j.observability.api.listener.ToolExecutedEventListener;
import io.github.ravismash.jfrai.JfrAiServiceListeners;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;

/**
 * Quarkus LangChain4j fires the LangChain4j AI service events as CDI events for every AI service.
 * This bean observes them and records {@code ai.Invocation}, {@code ai.ToolCall} and
 * {@code ai.Guardrail} events, so no AI service needs {@code registerListeners(...)}.
 */
@Singleton
public class JfrAiServiceObserver {

    private final JfrAiServiceListeners listeners = new JfrAiServiceListeners();
    private final AiServiceStartedListener started = listeners.started();
    private final AiServiceCompletedListener completed = listeners.completed();
    private final AiServiceErrorListener failed = listeners.failed();
    private final AiServiceCancelledListener cancelled = listeners.cancelled();
    private final ToolExecutedEventListener toolExecuted = listeners.toolExecuted();
    private final InputGuardrailExecutedListener inputGuardrail = listeners.inputGuardrail();
    private final OutputGuardrailExecutedListener outputGuardrail = listeners.outputGuardrail();

    void onStarted(@Observes AiServiceStartedEvent e) {
        started.onEvent(e);
    }

    void onCompleted(@Observes AiServiceCompletedEvent e) {
        completed.onEvent(e);
    }

    void onError(@Observes AiServiceErrorEvent e) {
        failed.onEvent(e);
    }

    void onCancelled(@Observes AiServiceCancelledEvent e) {
        cancelled.onEvent(e);
    }

    void onToolExecuted(@Observes ToolExecutedEvent e) {
        toolExecuted.onEvent(e);
    }

    void onInputGuardrail(@Observes InputGuardrailExecutedEvent e) {
        inputGuardrail.onEvent(e);
    }

    void onOutputGuardrail(@Observes OutputGuardrailExecutedEvent e) {
        outputGuardrail.onEvent(e);
    }

    /** Invocations started but not finished yet. */
    public int openInvocations() {
        return listeners.openInvocations();
    }
}
