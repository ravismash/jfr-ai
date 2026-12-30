package io.github.ravismash.jfrai;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * Wraps a tool so each call is an {@link AiToolCallEvent} with a real duration.
 * Use it when you register tools with {@code AiServices.tools(Map<ToolSpecification, ToolExecutor>)}.
 */
public final class JfrToolExecutor implements ToolExecutor {

    private final ToolExecutor delegate;

    private JfrToolExecutor(ToolExecutor delegate) {
        this.delegate = delegate;
    }

    public static ToolExecutor wrap(ToolExecutor delegate) {
        return delegate instanceof JfrToolExecutor ? delegate : new JfrToolExecutor(delegate);
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        AiToolCallEvent event = start(request, null);
        try {
            String result = delegate.execute(request, memoryId);
            stop(event, Texts.len(result), false, null);
            return result;
        } catch (RuntimeException | Error e) {
            stop(event, 0, true, Texts.errorType(e));
            throw e;
        }
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext context) {
        AiToolCallEvent event = start(request, context);
        try {
            ToolExecutionResult result = delegate.executeWithContext(request, context);
            stop(event, result == null ? 0 : Texts.len(result.resultText()), result != null && result.isError(), null);
            return result;
        } catch (RuntimeException | Error e) {
            stop(event, 0, true, Texts.errorType(e));
            throw e;
        }
    }

    private static AiToolCallEvent start(ToolExecutionRequest request, InvocationContext context) {
        AiToolCallEvent event = new AiToolCallEvent();
        if (!event.isEnabled()) return null;
        event.begin();
        if (request != null) {
            event.tool = request.name();
            event.toolCallId = request.id();
            event.argumentChars = Texts.len(request.arguments());
        }
        event.invocationId = context == null ? null : Texts.str(context.invocationId());
        return event;
    }

    private static void stop(AiToolCallEvent event, long resultChars, boolean failed, String error) {
        if (event == null) return;
        event.end();
        event.resultChars = resultChars;
        event.failed = failed;
        event.error = error;
        event.commit();
    }
}
