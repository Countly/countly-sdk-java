# Countly Java SDK: LangChain4j adapter

Records the model calls, AI service runs and tool calls of [LangChain4j](https://github.com/langchain4j/langchain4j) as Countly AI events, for AI Analytics. Needs Java 17, as LangChain4j does.

```groovy
implementation 'ly.count.sdk:java-ai-langchain4j:<version>'
implementation 'dev.langchain4j:langchain4j:<your version, 1.25.0 or newer>'
```

```java
CountlyLangChain4j countly = new CountlyLangChain4j();
ChatModel model = OpenAiChatModel.builder().apiKey(key).modelName("gpt-4o-mini").listeners(List.of(countly)).build();
Assistant assistant = AiServices.builder(Assistant.class).chatModel(model).registerListeners(countly.aiServiceListeners()).build();
```

Use the same `CountlyLangChain4j` object for every model and every AI service: the model reports the calls, the service reports where a run starts and ends and what its tools returned.

The model calls of one AI service invocation share its run ID and are recorded when the invocation ends, with the run's duration and the outcomes of their tools.
A service that a tool, a guardrail or a retriever of another service calls belongs to the run of that one.
A model called on its own is recorded when it answers.

When the SDK stops or its user changes while an invocation runs, its calls until then are recorded for the user who made them, and an open one as `incomplete`.
When the consent for events is removed, what the invocation holds until then is not recorded.
The invocation goes on in both cases: what it calls later belongs to the user of that time, with the same run ID.

In backend mode, name the user of each invocation, and the conversation if there is one:

```java
interface Assistant {
  String chat(@UserMessage String message, InvocationParameters parameters);
}

assistant.chat("Where is my order?", InvocationParameters.from(Map.of("countly_device_id", userId, "countly_thread_id", chatId)));
```

- A service that another one calls has the user and the conversation of that one, unless it names its own.
- A model called on its own takes the same names from its `ChatRequestOptions.listenerAttributes()`.
- Without them the user comes from the constructor, or from `config.ai.setDeviceIdProvider(...)`. The conversation comes from the constructor, or is the ID of the chat memory.

These are runs of their own, and each needs its own `countly_device_id`:

- The agents that a workflow or a supervisor agent starts: LangChain4j does not say who called them.
- A service that a tool calls on another thread, for the same reason.
- A service that a chat memory or a system message provider calls before the outer service reports its start.

LangChain4j does not tell its listeners everything. Not recorded:

- Whether a call was streamed, the time to its first token, and what had arrived of a stream that failed or that the app left.
- How long a tool took. A tool that was denied, or that still waits for an approval, has no outcome.
- The retries inside a model: they are one call.
- When the app cancelled a model that it called on its own. The call is recorded as `incomplete` some time later, without a duration.
- Tools that run on the servers of the provider, embeddings, images, moderation and scoring.
