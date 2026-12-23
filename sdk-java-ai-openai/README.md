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
The endpoint class of a call comes from the base URL of the client; only its host is sent. An app that calls the API through a server of its own can pass the URL to record: `CountlyOpenAI.observe(client, "https://api.openai.com/v1")`.
An async client is observed the same way. The other services of the library are not recorded.
In backend mode, set `config.ai.setDeviceIdProvider(...)` so each call goes under the user it serves.
