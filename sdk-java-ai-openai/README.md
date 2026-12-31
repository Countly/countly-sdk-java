# Countly Java SDK: OpenAI adapter

Records the model calls of the [OpenAI Java library](https://github.com/openai/openai-java) as Countly AI events, for AI Analytics.

```groovy
implementation 'ly.count.sdk:java-ai-openai:<version>'
implementation 'com.openai:openai-java:<your version, 5.10.0 or newer>'
```

```java
Config config = new Config(serverUrl, appKey, storageFolder).enableFeatures(Config.Feature.Events);
config.ai.setObservabilityLevel(1);
Countly.instance().init(config);

OpenAIClient client = CountlyOpenAI.observe(OpenAIOkHttpClient.fromEnv());
```

Chat completions and responses made through the returned client are recorded in every form: streamed or not, with a class for the answer, of the beta service and through `withRawResponse()`.
An async client is observed the same way.
In backend mode, set `config.ai.setDeviceIdProvider(...)` so each call goes under the user it serves. It is asked on the thread that makes the call.

The endpoint class of a call comes from the base URL of the client; only its host is sent. An app that calls the API through a server of its own can pass the URL to record: `CountlyOpenAI.observe(client, "https://api.openai.com/v1")`.

Good to know:

- A call is recorded once, when it ends. The retries of the library are part of it.
- A stream that is not read to its end is recorded as `incomplete`, with what had arrived. So is a raw answer that is closed unread.
- A call that is still open when the SDK stops or its user changes is recorded as `incomplete` too, for the user who made it.
- A call is not recorded when the consent for events was missing at its start, or was removed before its end.
- A streamed chat completion reports its tokens, and so its cost, only when the request sets `streamOptions` with `includeUsage(true)`.
- When the app interrupts the thread of a call, the call throws an `UndeclaredThrowableException` with the `InterruptedException` of the library as its cause. The thread stays interrupted.

Not recorded:

- The calls of an `OpenAIResponsesClient`, which is no `OpenAIClient`.
- WebSocket connections (`responses().connect()`), and the realtime and live services.
- Requests made with `CustomRequests`, compaction, and the older text completions.
- Embeddings, images, audio, moderation and batches.
- The answer of a background response that is fetched later. The call that starts such a response is recorded as `incomplete`.
