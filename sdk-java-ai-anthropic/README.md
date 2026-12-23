# Countly Java SDK: Anthropic adapter

Records the message calls of the [Anthropic Java library](https://github.com/anthropics/anthropic-sdk-java) as Countly AI events, for AI Analytics.

```groovy
implementation 'ly.count.sdk:java-ai-anthropic:<version>'
implementation 'com.anthropic:anthropic-java:<your version, 3.25.0 or newer>'
```

```java
Config config = new Config(serverUrl, appKey, storageFolder).enableFeatures(Config.Feature.Events);
config.ai.setObservabilityLevel(1);
Countly.instance().init(config);

AnthropicClient client = CountlyAnthropic.observe(AnthropicOkHttpClient.fromEnv());
```

Message calls made through the returned client are recorded in every form: streamed or not, with a class for the answer, of the beta service with its tool runner and message threads, and through `withRawResponse()`.
An async client is observed the same way. The other services of the library are not recorded.
In backend mode, set `config.ai.setDeviceIdProvider(...)` so each call goes under the user it serves.
