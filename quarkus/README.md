# jfr-ai-quarkus

Records Quarkus LangChain4j AI calls as [jfr-ai](../README.md) events, with no code changes.

```xml
<dependency>
  <groupId>io.github.ravismash</groupId>
  <artifactId>jfr-ai-quarkus</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

It is a plain library, not a Quarkus extension. Its Jandex index lets Quarkus find two beans:

- a `ChatModelListener` bean. Quarkus LangChain4j adds every such bean to the chat models it creates, so each
  model call becomes an `ai.ChatCall` event.
- an observer of the AI service CDI events that Quarkus LangChain4j fires for every `@RegisterAiService`
  (started, completed, error, cancelled, tool executed, guardrails). They become `ai.Invocation`, `ai.ToolCall`
  and `ai.Guardrail` events.

Record with `-XX:StartFlightRecording` as usual and run `JfrAiReport` on the file.

## Not yet

- `ai.HttpExchange` (the provider/network split). `JfrHttpClientBuilder` isn't picked up in Quarkus: the
  Responses API path uses Quarkus's JAX-RS `HttpClientBuilder` and Chat Completions uses the Quarkus REST
  Client, so it needs a different hook.
- Trace and span IDs from `quarkus-jfr`, to link a slow OpenTelemetry trace to the recording.
- Tool durations: `ToolExecutedEvent` has no start time, so tool calls are instant events here.

Tested with Quarkus 4.0.2 and Quarkus LangChain4j 2.0.0.
