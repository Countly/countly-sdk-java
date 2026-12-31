## XX.XX.XX
* ! Minor breaking change ! Sessions of users without the location consent now begin with an empty location, so the server no longer finds their location by the IP address. The same applies while location tracking is turned off in SDK behavior settings.
* ! Minor breaking change ! Timed events that run when the device ID changes without merge are now cleared. Before, they were ended and sent for the previous user.
* ! Minor breaking change ! While consent is required, a device ID change without merge now removes all consents. Before, the next user kept the ones of the previous user. Give the consents of the next user after the change.

* Added "enableTempConsentMode()" init config method to record in memory until the user gives or removes consent.
* Added "giveAllConsents()" and "removeAllConsents()" to "Countly" to give or remove the consent for all features at once.
* Added "setMaxValueSize", "setMaxValueSizePicture", "setMaxSegmentationValues", "setMaxStackTraceLinesPerThread" and "setMaxStackTraceLineLength" init config methods to limit what the SDK records. There is no limit by default.
* Added "setRequestDropAgeHours" init config method to drop queued requests that are older than the given time.
* Added "setUserProperties" init config method to send user properties at the end of initialization.
* Added "recordMetrics" to "Countly" to send the device metrics without a session.
* Added the artifacts "ly.count.sdk:java-ai-openai", "ly.count.sdk:java-ai-anthropic" and "ly.count.sdk:java-ai-langchain4j", which record the model calls of those libraries through "Countly.instance().ai()"
* Added AI observability for AI Analytics through "Countly.instance().ai()". It needs the events consent and works in backend mode too, where each call can name its device ID:
  * "recordInteraction(AiInteraction)" records a model call, its usage, cost and tool calls, and returns its IDs as "AiPromptInfo"
  * "recordToolCalls(AiToolRun)" records the tool calls of a run that called no model
  * "recordFeedback(AiFeedback)" records a rating of an answer, of a whole run or of one model call
  * their texts, such as an error, a comment or a tool name, are cut to 256 characters when the server sets no value size limit
* Added the init time configuration "Config.ai":
  * the observability level, 0 by default, so no prompt, answer or tool argument leaves the app
  * the text preview and tool argument lengths, and the environment, source and tags of every AI event
  * model prices, a run ID provider, a prompt callback and, for backend mode, a device ID provider

* Mitigated an issue where the end of a view that was open during a device ID change without merge was sent for the new user.
* Mitigated an issue where user properties that were not saved before a device ID change without merge were sent for the new user.
* Mitigated an issue where events sent by content were recorded without their duration, which left the average visible time of in-app messages and the average completion time of surveys empty.
* Mitigated an issue where events recorded on several threads at the same time could be lost.
* Mitigated an issue where an event with a count below 1 was not recorded, and one with a negative duration kept it.
* Mitigated an issue where the previous event of a custom event could be an internal one, and the first custom event had no previous event ID.
* Mitigated an issue where lists in the segmentation of events and views were removed. Their strings, numbers and booleans are now sent.
* Mitigated an issue where a "NaN" or an infinite number in an event stopped the sending of all later events, and one in a user property or a crash threw an exception or lost the data.
* Mitigated an issue where a web address given as the user property "picture" was ignored.
* Mitigated an issue where user properties were lost when more of them were waiting than the user property cache limit of the SDK behavior settings. The SDK now saves them when the limit is reached.
* Mitigated an issue where different changes of one user property before a save, such as "setProperty" and "increment", lost some of them, and "setOnce" kept its last value.
* Mitigated an issue where events recorded before the end of a session were sent after it.
* Mitigated an issue where only the first view after the initialization was marked as the first view of a session, also when no session was running.
* Mitigated an issue where the server did not know the consents of a user. While consent is required, the SDK now sends them after initialization, after each change and for each new user.
* Mitigated an issue where, while consent was required, user properties were sent without the "UserProfiles" consent.
* Mitigated an issue where users whose device ID the app provides were not counted as identified on the dashboard.
* Mitigated an issue where an empty key in the metrics given to "setMetricOverride" stopped the initialization with an exception.
* Mitigated an issue where the IP address given with the location had no effect.
* Mitigated an issue where the location stayed off after SDK behavior settings turned location tracking on again.
* Mitigated an issue where running views recorded no end, and so no duration, when the "Views" consent was removed.
* Mitigated an issue where events that were not sent yet were lost when the "Events" consent was removed.
* Mitigated an issue where a crash report could carry the breadcrumbs of the previous user after a device ID change without merge.
* Mitigated an issue where, when the default charset of the JVM was not UTF-8 (as on Windows before Java 18), text outside that charset in events that were waiting to be sent was stored as question marks.
* Mitigated an issue where a text that ended in half of an emoji, for example after the app cut it, kept the event queue from being stored, so queued events were lost when the app stopped.
* Mitigated an issue where a time in backend mode that names no date, for example one in nanoseconds, was sent as it was. The current time is used instead.
* Mitigated an issue where an event with ":::" in one of its texts was lost when the app restarted before the event was sent.
* Mitigated an issue where stored events that were more than 24 days apart were restored in the wrong order, or kept the SDK from recording events after a restart.
* Mitigated an issue where a user property that was changed while the SDK sent the pending ones could be lost or sent twice.
* Mitigated an issue where an event that was recorded in backend mode while another thread moved the queued events into a request could be lost.
* Mitigated an issue where a failure while the SDK was stopping reached the application, left SDK threads running and kept the SDK from being initialized again.
* Mitigated an issue where giving or removing consent threw an exception into the app when another thread stopped the SDK at the same time.
* Mitigated an issue where the events and requests that backend mode still held when the SDK stopped were lost. "stop" now sends them first, for at most one request timeout.
* Mitigated an issue where a view in backend mode added its name to the segmentation map of the app, which threw an exception into the app when that map could not be changed.
* Mitigated an issue where a null callback given to "remoteConfigRegisterGlobalCallback" threw an exception at the end of each remote config download.
* Mitigated an issue where a null value in the segmentation of a view, or a segmentation map that can not be changed, threw an exception into the app.
* Mitigated an issue where an entry without a key in the segmentation of an event threw an exception into the app, then and for every later event, and kept the queued events from being sent.
* Mitigated an issue where a user property without a key threw an exception into the app each time the properties were saved, and kept the other ones from being sent.
* Mitigated an issue where the deprecated "addCrashReport" threw an exception into the app for a null value in its segments and for null logs.
* Mitigated an issue where the result of a feedback widget that the app reports itself threw an exception into the app when it had an empty entry and its map can not be changed.
* Mitigated an issue where a null value given to "Config.setMetricOverride" threw an exception into the app, and a null platform given to "Config.setSdkPlatform" threw one when a view was recorded.
* Mitigated an issue where the deprecated "addCrashReport" swapped its fatal flag, so a crash given as fatal was sent as nonfatal and the other way round.
* Mitigated an issue where "getQueueSize" of backend mode threw an exception into the app after the SDK had stopped.
* Mitigated an issue where SDK log gathering could send the remaining log lines late, or lose the oldest ones, when a batch was sent at the moment the next one was prepared.
* Mitigated an issue where an SDK behavior settings request that failed after the app key or the server URL had changed turned SDK log gathering off and dropped the content triggers recorded so far.
* Mitigated an issue where an event that another thread recorded while the SDK was stopping could replace the events that were stored after the next initialization.
* Mitigated an issue where debug logs showed the content of every stored event, and in backend mode the content of every recorded one.
* Mitigated an issue where events of the previous user could be sent for the new one, when the timer ticked or another thread recorded an event during a device ID change without merge.
* Mitigated an issue where no more events were recorded when one thread gave the "Events" consent while another one removed it.

## 26.12.0
* !! Major breaking change !! New versions of `ly.count.sdk:java` and `ly.count.sdk:java-ui` are published at `https://maven.countly.com` instead of Maven Central. Add the repository once.
  Gradle, next to `mavenCentral()` in `dependencyResolutionManagement` of `settings.gradle` (or in `allprojects` of the root `build.gradle` in older projects):

  ```groovy
  maven {
    url = 'https://maven.countly.com'
    content { includeGroupByRegex 'ly\\.count\\..*' }
  }
  ```

  Maven, in `pom.xml`:

  ```xml
  <repositories>
    <repository>
      <id>countly</id>
      <url>https://maven.countly.com</url>
      <releases><enabled>true</enabled></releases>
      <snapshots><enabled>false</enabled></snapshots>
    </repository>
  </repositories>
  ```

  Versions released before this one stay available on Maven Central. The files are signed with the same key as before (`FC8DB0DE234A273BA45E562FB8C83A079A5BBD0C`).
* ! Minor breaking change ! `ly.count.sdk:java-ui` now has its own version numbers and is released only when it changes; see its own [CHANGELOG](sdk-java-ui/CHANGELOG.md). Use the latest version of each package instead of one shared number.
* ! Minor breaking change ! SDK behavior settings are now enabled by default. The SDK fetches them from the server at initialization and every few hours, so changes made in SDK Manager > SDK Configuration on your server affect SDK behavior directly. They are not used in backend mode.
* ! Minor breaking change ! The feature interfaces of "Countly.instance()" ("events()", "views()", "crashes()", "location()", "userProfile()", "remoteConfig()", "feedback()", "content()" and "deviceId()") no longer return null.
  Before initialization, while the consent of a feature is not given, or when a feature is not enabled, they return an interface that ignores calls until the feature runs and passes an error to the callbacks of the calls it ignores.
  An interface you keep sends its calls to the feature once it runs. Use "Countly.isTracking" to check whether a feature runs.

* Added the health check feature. The SDK now sends a health check request once after each initialization, except in backend mode.
* Added support for SDK behavior settings that let the server control the SDK:
  * Switches for tracking, networking, sessions, views, custom events, crash reporting, automatic crash reporting, location, and console logging
  * The event queue size, request queue size, session update interval, and settings refresh interval
  * The consent requirement, applied on the next initialization
  * SDK internal limits for key length, value size, segmentation value count, stack trace lines per thread, stack trace line length, and breadcrumb count
  * Listing filters (blacklist/whitelist) for events, segmentation keys, event specific segmentation keys, and user properties, plus a user property cache limit
  * Entering the content zone at initialization, refreshing it, and its fetch interval, plus Journey Trigger Events and Journey Trigger Views, which ask for content right away while the server sends no content triggers
  * Dropping requests older than a given age
* Added content triggers. When the application records something that starts a journey or a campaign with content, the SDK sends the queued requests and asks for that content right away, instead of waiting for the content zone timer:
  * The triggers are events, the start or the end of a view, a new session, a user property and a recorded exception.
  * The server lists them in its SDK behavior settings answer, and they apply while the content zone is entered.
  * Call "disableAutoContentTriggers()" on the content config to turn them off.
* Added "setSdkBehaviorSettings(String)" init config method for providing SDK behavior settings at initialization.
* Added "disableSdkBehaviorSettingsUpdates()" init config method for disabling SDK behavior settings requests.
* Improved request queue handling with a built-in backoff mechanism which is enabled by default. When the server takes 10 seconds or longer to answer while few requests are queued, the SDK pauses sending for 60 seconds.
* Added "disableBackoffMechanism()" init config method to disable the backoff behavior.
* Added "enableRequestCompression()" init config method. Request bodies between 1 KB and 1 MB are then sent gzip-compressed, once the server's SDK behavior settings answer says it reads them. It does not apply in backend mode, which does not use the SDK behavior settings.
* Added support for server requested SDK log gathering. When the server asks for it, the SDK uploads its own internal log lines, even if logging is disabled. While consent is required, a line is uploaded only while the consent of the feature it belongs to is given.
* Added support for the SDK connection test. When the server asks for it, the SDK checks that it can reach every endpoint it depends on and reports the results.
* Added "setMaxKeyLength(int)" init config method to limit the length of event keys, view names, segmentation keys and custom user property keys. Longer keys are truncated. There is no limit by default, and the key length limit of the SDK behavior settings overrides it.
* Added "disableHealthCheck()" init config method to turn off the health check request.
* Added "changeServerUrl(String)" to "Countly.instance()" to change the server URL after init.
* Added "changeAppKey(String)" to "Countly.instance()" to change the app key after init.
* Added "flushQueues()", "replaceAllAppKeysInQueueWithCurrentAppKey()", "removeDifferentAppKeysFromQueue()" and "attemptToSendStoredRequests()" to "Countly.instance()" to manage the request queue.
* The deprecated "event", "timedEvent", "view" and "addCrashReport" calls of the session interface, and "record" and "endAndRecord" of a legacy event, now log a warning that names the call to use instead.
* Failed requests are now logged at debug level, and wrong uses of the session, event, view and crash methods at warning level instead of error level.

* Mitigated an issue where saving the SDK storage while remote config values were changing could empty the storage file.
* Mitigated an issue where a storage file cut short by a stopped process made initialization fail.
* Mitigated an issue where a request recorded while the SDK was finishing a send could wait until the next request or session update before it was sent.

* Mitigated an issue where requests, sessions or crashes created close together could get the same storage ID, so some of them were lost.
* Mitigated an issue where removing the consent of one feature also stopped the other features and deleted their queued events, unsent crashes and remote config values, after which the device ID and user profile interfaces could throw.
* Mitigated an issue where, while consent was required, unhandled crashes were not recorded if the crash reporting consent was given after initialization.
* Mitigated an issue where removing the location consent did not erase the location on the server.
* Mitigated an issue where an error in one feature during a timer tick stopped the SDK timer, and with it session updates and event sending.
* Mitigated an issue where verbose logs showed the values of custom network request headers. Only the number of headers is logged now.
* Mitigated an issue where a fresh initialization logged an error for storage files that did not exist yet.
* Mitigated an issue where a crash breadcrumb added while a crash was being recorded on another thread could be lost.
* Mitigated an issue where backend mode requests carried no device ID type, so the server did not count the users recorded in backend mode as identified.
* Mitigated an issue where a backend mode direct request sent a key twice when the given map contained a key the SDK also sets. The value in the map now replaces the SDK's value, as documented.
* Mitigated an issue where a backend mode direct request changed the given map, and failed with an unmodifiable map.
* Mitigated an issue where "onConsent" and "onConsentRemoval" threw a NullPointerException when one of the given features was null.
* Mitigated an issue where the session update timer logged an error every minute for a session that was created but not begun.

* Updated JSON library version from "20250517" to "20260814".

## 26.8.0
* Added support for the Content feature, accessible through the "Countly.instance().content()" interface:
  * "enterContentZone" / "exitContentZone" for starting and stopping periodic content fetching
  * "refreshContentZone" for flushing the event queue and fetching again right away
  * "previewContent" for showing one specific content block by its ID
  * "setContentDisplay" for registering the component that draws content
  * Added the "content" configuration group with "setZoneTimerInterval" and "setGlobalContentCallback"
  * This feature uses "Content" consent.
  * Needs the new "ly.count.sdk:java-ui" artifact for displaying content.
* Added a separately published artifact "ly.count.sdk:java-ui" (Java 17+, JavaFX 20+) that displays feedback widgets and content on the desktop:
  * "presentNPS", "presentSurvey" and "presentRating" for fetching, picking and showing a widget in one call, optionally by widget ID, name or tag
  * "CountlyWebView.presentFeedbackWidget" for showing a feedback widget you picked yourself
  * "CountlyWebView.enableContentZone" / "CountlyWebView.disableContentZone" for showing content
  * "CountlyWebView.setShowWidgetsWithinApp" for laying widget cards and content out inside the application window instead of over the screen
  * Implement "ContentDisplay" yourself to draw content with another toolkit.
* Updated JSON library version from "20250107" to "20250517".

## 24.1.6
* Fixed a bug where the request queue would stall after sending the first request, preventing subsequent persisted requests from being sent.

## 24.1.5
* Fixed a bug where a non-JSON server response would cause a permanent networking deadlock, preventing all subsequent requests from being sent.
* Fixed a bug where a NullPointerException in SDKCore.recover() would permanently block SDK initialization when a crash file from a previous session existed on disk.

## 24.1.4
* ! Minor breaking change ! User properties will now be automatically saved under the following conditions:
  * When an event is recorded
  * During an internal timer tick
  * Upon flushing the event queue
  * When a session call made
* Cleaned up unused gradle dependencies from root build.gradle.

## 24.1.3
* Extended minimum JDK support to 8.

## 24.1.2

* !! Major Breaking Change !! Minimum JDK support is 19 for this minor.

* Migrated from Sonatype OSSRH.
* Added a new configuration function "addCustomNetworkRequestHeaders(Map<String, String>)" to add custom request headers to each request.

## 24.1.1

* Added a new function "setID(newDeviceId)" for managing device id changes according to the device ID Type.

* Mitigated an issue where json and junit dependencies had vulnerabilities.

## 24.1.0

* !! Major breaking change !! The following method and its functionality is deprecated from the "UserEditor" interface and will not function anymore:
  * "setLocale(String)"

* Added the user profiles feature interface, and it is accessible through "Countly::instance()::userProfile()" call.
* Added the location feature interface, and it is accessible through "Countly::instance()::location()" call.
* Added init time configuration for the location parameters:
  * "setLocation(String countryCode, String city, String location, String ipAddress)"
  * "setDisableLocation()"
* Crash Reporting interface added and accessible through "Countly::instance()::crash()" call.
* Added "disableUnhandledCrashReporting" function to the "Config" class to disable automatic uncaught crash reporting.
* Added "setMaxBreadcrumbCount(int)" function to the "Config" class to change allowed max breadcrumb count.
* Added the views feature interface, and it is accessible through "Countly::instance()::views()" call.
* Added a configuration function to set global view segmentation to the "Config" class:
  * "views.setGlobalViewSegmentation(Map<String, Object>)"

* Fixed a bug where setting custom user properties would not work.
* Fixed a bug where setting organization of the user would not work.
* Fixed a bug where sending a user profile picture with checksum was not possible.
* Fixed a bug where running time calculation was sent as a milliseconds but should have been in seconds.

* Deprecated "Countly::backendMode()" call, use "Countly::backendM" instead via "instance()" call.
* Deprecated "Usage::addLocation(double, double)" call, use "Countly::location::setLocation" instead via "instance()" call.
* Deprecated "Usage::addCrashReport()" call, use "Countly::crash" instead via "instance()" call.
* The following methods are deprecated from the "UserEditor" interface:
  * "commit()" instead use "Countly::userProfile::save" via "instance()" call
  * "pushUnique(String, Object)" instead use "Countly::userProfile::pushUnique" via "instance()" call
  * "pull(String, Object)" instead use "Countly::userProfile::pull" via "instance()" call
  * "push(String, Object)" instead use "Countly::userProfile::push" via "instance()" call
  * "setOnce(String, Object)" instead use "Countly::userProfile::setOnce" via "instance()" call
  * "max(String, double)" instead use "Countly::userProfile::saveMax" via "instance()" call
  * "min(String, double)" instead use "Countly::userProfile::saveMin" via "instance()" call
  * "mul(String, double)" instead use "Countly::userProfile::multiply" via "instance()" call
  * "inc(String, int)" instead use "Countly::userProfile::incrementBy" via "instance()" call
  * "optOutFromLocationServices()" instead use "Countly::location::disableLocation" via "instance()" call
  * "setLocation(double, double)" instead use "Countly::location::setLocation" via "instance()" call
  * "setLocation(String)" instead use "Countly::location::setLocation" via "instance()" call
  * "setCountry(String)" instead use "Countly::location::setLocation" via "instance()" call
  * "setCity(String)" instead use "Countly::location::setLocation" via "instance()" call
  * "setGender(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setBirthyear(int)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setBirthyear(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setEmail(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setName(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setUsername(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setPhone(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setPicturePath(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setOrg(String)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "setCustom(String, Object)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "set(String, Object)" instead use "Countly::userProfile::setProperty" via "instance()" call
  * "picture(byte[])" instead use "Countly::userProfile::setProperty" via "instance()" call
* Deprecated "View::start(bool)" call, use "Countly::views::startView" instead via "instance()" call.
* Deprecated "View::stop(bool)" call, use "Countly::views::stopViewWithName" or "Countly::views::stopViewWithID" instead via "instance()" call.
* Deprecated "Usage::view(String)" call, use "Countly::views::startView" instead via "instance()" call.
* Deprecated "Usage::view(String, bool)" call, use "Countly::views::startView" instead via "instance()" call.
* Deprecated "Countly::view(String)" call, use "Countly::views::startView" instead via "instance()" call.
* Deprecated "Countly::view(String, bool)" call, use "Countly::views::startView" instead via "instance()" call.

## 23.10.1

* Fixed a bug where getting the feedback widget list would fail if "salt" was enabled.

## 23.10.0

* ! Minor breaking change ! Calling "init" twice will now not reinitialize the SDK. The call will be ignored
* ! Minor breaking change ! 'bounce' and 'exit' segmentation values are now not sent from the SDK. They will be automatically applied on the server.

* Session update time duration increased to 60 seconds from 30 seconds.
* Adding remaining request queue size information to every request.
* Adding application version information to every request.
* Added the remote config feature.
* Added the Remote Config module with A/B testing. It is accessible through "Countly::instance()::remoteConfig()" call.
* Added configuration functions to configure Remote Config module on init:
  * 'enableRemoteConfigValueCaching' to enable caching of remote config values
  * 'enrollABOnRCDownload' to enroll A/B tests when remote config values downloaded
  * 'enableRemoteConfigAutomaticTriggers' to automatically download remote config values on init
  * 'remoteConfigRegisterGlobalCallback(RCDownloadCallback callback)' to register a remote config callback
* Added the ability to set the user profile picture with a URL
* Added the DeviceId interface. It is accessible through "Countly::instance()::deviceId()" call.
* Added a way to get device id type by calling "Countly::deviceId::getType" via "instance()" call
* The SDK now uses a different file for internal configuration. Old file will be deleted.

* Fixed a bug where it was not possible to send a profile picture with binary data

* Deprecated following functions from "Usage" interface and respective implementations:
  * "changeDeviceIdWithoutMerge" instead use "Countly::deviceId::changeWithoutMerge" via "instance()" call
  * "changeDeviceIdWithMerge" instead use "Countly::deviceId::changeWithMerge" via "instance()" call
  * "getDeviceId" instead use "Countly::deviceId::getID" via "instance()" call

## 23.8.0

* !! Major breaking change !! The following methods and their functionality are deprecated from the "UserEditor" interface and will not function anymore:
  * "addToCohort(key)"
  * "removeFromCohort(key)"

* Added the feedback widget feature. Added consent for it "Config.Feature.Feedback".
* Feedback module is accessible through "Countly::instance()::feedback()" call.

* Deprecated call "Countly::getSession" is removed
* Deprecated call "resetDeviceId" is removed

* Deprecated the init time configuration of 'setEventsBufferSize(eventsBufferSize)'. Introduced replacement 'setEventQueueSizeToSend(eventsQueueSize)'
* Deprecated the init time configuration of 'setSendUpdateEachSeconds(sendUpdateEachSeconds)'. Introduced replacement 'setUpdateSessionTimerDelay(delay)'
* In Countly class, the old "init(directory,config)" method is deprecated, use "init(config)" instead via "instance()" call.
* Deprecated "Countly::stop(boolean)" call, use "Countly::halt" or "Countly::stop" instead via "instance()" call.
* Deprecated "Countly::event" call, deprecated builder pattern. Use "Countly::events" instead via "instance()" call.
* Deprecated "Countly::timedEvent(String)" call, use "Countly::events::startEvent" instead via "instance()" call.
* Deprecated "Config::setUsePOST" and "Config::enableUsePOST" calls, use "Config::enableForcedHTTPPost" instead.
* The following methods are deprecated from the "Event" interface:
  * "record"
  * "endAndRecord"
  * "addSegment"
  * "addSegments"
  * "setSegmentation"
  * "setSum"
  * "setCount"
  * "setDuration"
  * "isInvalid"

## 22.09.2

* Fixed internal log calls that did not respect the configured log level and did not work with the log listener.

## 22.09.1

* Adding a way to override metrics sent by "begin session" requests.
* Fixed bug where "setApplicationVersion" would not set the application version in metrics
* ! Minor breaking change ! The following methods and their functionality are deprecated from the "Config" class and will not function anymore:
  * "getApplicationName"
  * "setApplicationName"

## 22.09.0

* The "resetDeviceId", "login", and "logout" have been deprecated.
* ! Minor breaking change ! The following methods and their functionality are deprecated from the "Config" class and will not function anymore:
  * "enableTestMode"
  * "disableTestMode"
  * "isTestModeEnabled"
  * "setLoggingTag"
  * "setSdkName"
  * "setSdkVersion"
  * "getSdkName"
  * "getSdkVersion"
  * "isDeviceIdFallbackAllowed"
  * "setDeviceIdFallbackAllowed"
  * "overrideModule"
  * "getModuleOverride"
  * "getCrashReportingANRCheckingPeriod"
  * "setCrashReportingANRCheckingPeriod"
  * "disableANRCrashReporting"

* ! Minor breaking change ! The following methods have been removed from the "Config" class:
  * "setAutoViewsTracking"
  * "setAutoSessionsTracking"
  * "setSessionAutoCloseAfter"
  * "isAutoViewsTrackingEnabled"
  * "isAutoSessionsTrackingEnabled"
  * "getSessionAutoCloseAfter"
  * "setSessionCooldownPeriod"

* ! Minor breaking change ! The "TestMode" functionality is being removed from the SDK.
* ! Minor breaking change ! The module override functionality is being removed from the SDK.
* ! Minor breaking change ! It is not possible to set the logging tag anymore.
* Fixed a bug where the wrong platform field value was being sent in the view request.
* Fixed a bug where view duration was reported in ms and not s.
* Updated JSON library version from "20180813" to "20230227".

## 20.11.5

* Fixed a bug where the backend mode module produces "null pointer exceptions" in case not initialized.

## 20.11.4

* Adding mitigations to an issue that would surface when stopping a view that was not started.

## 20.11.3

* Fixed a threading issue in the backend mode feature.

## 20.11.2

* Added backend mode feature and a new configuration field to enable it.

## 20.11.1

* Fixed a bug related to server response handling.
* Fixed a potential issue with parameters tampering protection while adding checksum.

## 20.11.0

* Added a new method to retrieve the current device id.
* Added new methods to change device ID with and without server merge.
* "Countly::getSession" has been deprecated and this is going to be removed in the future.
* "resetDeviceId" in the SDK public methods has been deprecated and this is going to be removed in the future.

## 19.09-sdk2-rc

* initial SDK release
* MavenCentral rerelease 
