package io.github.ravismash.jfrai;

import dev.langchain4j.guardrail.GuardrailResult;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.observability.api.event.AiServiceCancelledEvent;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.event.AiServiceErrorEvent;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.event.GuardrailExecutedEvent;
import dev.langchain4j.observability.api.event.InputGuardrailExecutedEvent;
import dev.langchain4j.observability.api.event.OutputGuardrailExecutedEvent;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import dev.langchain4j.observability.api.listener.AiServiceCancelledListener;
import dev.langchain4j.observability.api.listener.AiServiceCompletedListener;
import dev.langchain4j.observability.api.listener.AiServiceErrorListener;
import dev.langchain4j.observability.api.listener.AiServiceListener;
import dev.langchain4j.observability.api.listener.AiServiceStartedListener;
import dev.langchain4j.observability.api.listener.InputGuardrailExecutedListener;
import dev.langchain4j.observability.api.listener.OutputGuardrailExecutedListener;
import dev.langchain4j.observability.api.listener.ToolExecutedEventListener;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI service listeners that record invocations, tool calls and guardrail decisions as JFR events.
 * Register with {@code AiServices.builder(...).registerListeners(new JfrAiServiceListeners().all())}.
 */
public class JfrAiServiceListeners {

    private final Map<UUID, AiInvocationEvent> open = new ConcurrentHashMap<>();

    public List<AiServiceListener<?>> all() {
        return List.of(started(), completed(), failed(), cancelled(), toolExecuted(), inputGuardrail(), outputGuardrail());
    }

    /** Invocations started but not finished yet. Useful to spot leaks in tests. */
    public int openInvocations() {
        return open.size();
    }

    public AiServiceStartedListener started() {
        return e -> {
            AiInvocationEvent event = new AiInvocationEvent();
            if (!event.isEnabled()) return;
            InvocationContext ic = e.invocationContext();
            if (ic == null || ic.invocationId() == null) return;
            event.begin();
            event.service = ic.interfaceName();
            event.method = ic.methodName();
            event.invocationId = ic.invocationId().toString();
            event.parentInvocationId = Texts.str(ic.parentInvocationId());
            open.put(ic.invocationId(), event);
        };
    }

    public AiServiceCompletedListener completed() {
        return e -> finish(e.invocationContext(), "completed", null);
    }

    public AiServiceErrorListener failed() {
        return e -> finish(e.invocationContext(), "error", Texts.errorType(e.error()));
    }

    public AiServiceCancelledListener cancelled() {
        return e -> finish(e.invocationContext(), "cancelled", null);
    }

    private void finish(InvocationContext ic, String outcome, String error) {
        if (ic == null || ic.invocationId() == null) return;
        AiInvocationEvent event = open.remove(ic.invocationId());
        if (event == null) return;
        event.end();
        event.outcome = outcome;
        event.error = error;
        event.commit();
    }

    public ToolExecutedEventListener toolExecuted() {
        return e -> {
            AiToolCallEvent event = new AiToolCallEvent();
            if (!event.isEnabled()) return;
            if (e.request() != null) {
                event.tool = e.request().name();
                event.toolCallId = e.request().id();
                event.argumentChars = Texts.len(e.request().arguments());
            }
            event.invocationId = invocationId(e.invocationContext());
            event.resultChars = Texts.len(e.resultText());
            event.failed = e.isError();
            event.commit();
        };
    }

    public InputGuardrailExecutedListener inputGuardrail() {
        return e -> guardrail(e, "input");
    }

    public OutputGuardrailExecutedListener outputGuardrail() {
        return e -> guardrail(e, "output");
    }

    private static void guardrail(GuardrailExecutedEvent<?, ?, ?> e, String kind) {
        AiGuardrailEvent event = new AiGuardrailEvent();
        if (!event.isEnabled()) return;
        event.guardrail = e.guardrailName();
        event.kind = kind;
        GuardrailResult<?> result = e.result();
        if (result != null) {
            event.result = Texts.str(result.result());
            event.failures = result.failures() == null ? 0 : result.failures().size();
        }
        event.invocationId = invocationId(e.invocationContext());
        event.guardrailDuration = e.duration() == null ? 0 : e.duration().toNanos();
        event.commit();
    }

    private static String invocationId(InvocationContext ic) {
        return ic == null ? null : Texts.str(ic.invocationId());
    }
}
