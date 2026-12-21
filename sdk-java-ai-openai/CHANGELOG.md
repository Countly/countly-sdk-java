## XX.XX.XX
* First release, together with the Java SDK XX.XX.XX. "CountlyOpenAI.observe(client, baseUrl)" returns the OpenAI client with its chat completions and responses recorded as AI events.
  Streamed calls are recorded too, and calls through "withRawResponse()" with their real usage. Works with the OpenAI Java library 5.10.0 or newer, which the app declares itself.
