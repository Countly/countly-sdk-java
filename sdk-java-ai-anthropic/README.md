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
An async client is observed the same way.
In backend mode, set `config.ai.setDeviceIdProvider(...)` so each call goes under the user it serves. It is asked on the thread that makes the call.

Good to know:

- A call is recorded once, when it ends. The retries of the library are part of it.
- A stream that is not read to its end is recorded as `incomplete`, with what had arrived. So is a raw answer that is closed unread.
- A call that is still open when the SDK stops or its user changes is recorded as `incomplete` too, for the user who made it.
- A call is not recorded when the consent for events was missing at its start, or was removed before its end.
- When the app interrupts the thread of a call, the call throws an `UndeclaredThrowableException` with the `InterruptedException` of the library as its cause. The thread stays interrupted.

Not recorded:

- Message batches and token counts.
- The sessions of agents that run on the servers of Anthropic (`beta().sessions()`).
