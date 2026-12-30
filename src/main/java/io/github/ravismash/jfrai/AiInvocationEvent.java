package io.github.ravismash.jfrai;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** One call of an AI service method, covering every model call, tool call and guardrail inside it. */
@Name(AiInvocationEvent.NAME)
@Label("AI Service Invocation")
@Category({"AI", "Service"})
@Description("One AI service method call from start to completion, error or cancel.")
@StackTrace(false)
public class AiInvocationEvent extends Event {
    public static final String NAME = "ai.Invocation";

    @Label("Service") public String service;
    @Label("Method") public String method;
    @Label("Invocation Id") public String invocationId;
    @Label("Parent Invocation Id") public String parentInvocationId;
    @Label("Outcome") public String outcome;
    @Label("Error") public String error;
}
