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

The model calls of one AI service invocation share its run ID and are recorded when the invocation ends, with the run's duration and the outcomes of their tools.
A model called on its own is recorded when it answers.
In backend mode, pass the user's device ID as the invocation parameter `countly_device_id` (and the conversation as `countly_thread_id`), or give it to the constructor.
