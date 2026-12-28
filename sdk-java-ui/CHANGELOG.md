## XX.XX.XX
* Mitigated an issue where an error page (for example a 404 or a gateway error) was shown as content, and no further content was fetched until it was closed.
* Mitigated an issue where content that asked for its size while it was still loading stayed invisible and was closed after 20 seconds.
* Mitigated an issue where a feedback widget that was already on screen was closed after 20 seconds when an image on its page was still loading.
* Mitigated an issue where the rating, survey or NPS widget of a running campaign was closed before it was shown.

## 26.12.0
* !! Major breaking change !! New versions of `ly.count.sdk:java-ui` are published at `https://maven.countly.com` instead of Maven Central.
  Add the repository once, as shown in the Java SDK's [CHANGELOG](../CHANGELOG.md), and keep `mavenCentral()`: JavaFX, the JSON library and Java SDK versions up to 26.8.0 still come from there.
  Versions released before this one stay available on Maven Central. The files are signed with the same key as before (`FC8DB0DE234A273BA45E562FB8C83A079A5BBD0C`).
* ! Minor breaking change ! `ly.count.sdk:java-ui` now has its own version numbers and is released only when it changes, so its version no longer follows the core SDK `ly.count.sdk:java`.
  It names the core version it needs, currently 26.8.0; if your project also declares `ly.count.sdk:java`, use that version or a newer one.

* Updated JSON library version from "20250517" to "20260814".

## 26.8.0
* First release, together with the Java SDK 26.8.0. See the Java SDK's [CHANGELOG](../CHANGELOG.md) for what it displays.
