<p align="center">
  <img src="docs/images/banner.webp" width="100%" alt="Kdor, file downloads for Kotlin Multiplatform. An Android phone and an iPhone show a list of downloads with their progress.">
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.saifullah-nurani/kdor"><img alt="Maven Central" src="https://img.shields.io/maven-central/v/io.github.saifullah-nurani/kdor?label=Maven%20Central&labelColor=232328&color=00677d"></a>
  <a href="https://kotlinlang.org"><img alt="Kotlin 2.3.10" src="https://img.shields.io/badge/Kotlin-2.3.10-7F52FF?labelColor=232328&logo=kotlin&logoColor=white"></a>
  <img alt="Android 7 or newer" src="https://img.shields.io/badge/Android-7%2B-2E9E5B?labelColor=232328&logo=android&logoColor=white">
  <img alt="iOS 14 or newer" src="https://img.shields.io/badge/iOS-14%2B-6E6E73?labelColor=232328&logo=apple&logoColor=white">
  <a href="LICENSE"><img alt="MIT license" src="https://img.shields.io/badge/License-MIT-6E6E73?labelColor=232328"></a>
</p>

Kdor is a file download library for Android and iOS. You write the code once in Kotlin, and it can download any type of
file.

- **You pick the engine.** Use HttpURLConnection, OkHttp, Ktor or URLSession, or plug in your own client.
- **Downloads don't get lost.** You can pause and resume them. If the internet drops or the app restarts, they continue
  from where they stopped.
- **Notifications are built in.** Android shows progress with buttons, iOS shows the result. You can change the text,
  the design and the groups.
- **It works in the background.** Downloads continue when the user leaves the app.
- **You can replace anything.** Every part is an interface, so you can pass your own class.

<p align="center">
  <a href="#install">Install</a> ·
  <a href="#first-download">First download</a> ·
  <a href="#when-something-goes-wrong">Errors</a> ·
  <a href="#engines">Engines</a> ·
  <a href="#notifications">Notifications</a> ·
  <a href="#in-the-background">Background</a> ·
  <a href="#replace-any-part">Replace any part</a> ·
  <a href="#setup">Setup</a> ·
  <a href="#sample-app">Sample app</a>
</p>

| Downloads, Android | Notifications, Android | Downloads, iOS | Notifications, iOS |
| :---: | :---: | :---: | :---: |
| <img src="docs/images/android-downloads.webp" width="180" alt="The sample app on an Android phone: a list of files, some with a progress bar and buttons to pause and cancel."> | <img src="docs/images/android-notifications.webp" width="180" alt="Notifications on an Android phone. The running downloads are one group, each with its progress, and one of them shows the buttons Pause and Cancel."> | <img src="docs/images/ios-downloads.webp" width="180" alt="The sample app on an iPhone. Two downloads run and share the speed limit, one is complete, and a notification says that a file does not exist."> | <img src="docs/images/ios-notifications.webp" width="180" alt="The Notification Center of an iPhone with two completed downloads."> |

## Install

Kdor is on Maven Central. For most apps, `kdor` is all you need.

| Module | Dependency | Android | iOS | What it is for |
| :--- | :--- | :---: | :---: | :--- |
| `kdor` | `io.github.saifullah-nurani:kdor:1.0.0` | yes | yes | The download manager. Includes `kdor-core`. |
| `kdor-core` | `io.github.saifullah-nurani:kdor-core:1.0.0` | yes | yes | The interfaces and base classes. Use them to [write your own engine](#write-your-own) or [replace any part](#replace-any-part). |
| `kdor-okhttp` | `io.github.saifullah-nurani:kdor-okhttp:1.0.0` | yes | | Optional. Downloads with OkHttp. |
| `kdor-ktor` | `io.github.saifullah-nurani:kdor-ktor:1.0.0` | yes | yes | Optional. Downloads with Ktor. |

**Kotlin Multiplatform**

```kotlin
commonMain.dependencies {
    implementation("io.github.saifullah-nurani:kdor:1.0.0")

    // For your own engine, storage, notifications and more. Already included in kdor
    implementation("io.github.saifullah-nurani:kdor-core:1.0.0")

    // Optional: Ktor as the engine
    implementation("io.github.saifullah-nurani:kdor-ktor:1.0.0")
}

androidMain.dependencies {
    // Optional: OkHttp as the engine
    implementation("io.github.saifullah-nurani:kdor-okhttp:1.0.0")

    // Needed for kdor-ktor
    implementation("io.ktor:ktor-client-okhttp:3.4.1")
}

iosMain.dependencies {
    // Needed for kdor-ktor
    implementation("io.ktor:ktor-client-darwin:3.4.1")
}
```

**Android only**

```kotlin
dependencies {
    implementation("io.github.saifullah-nurani:kdor:1.0.0")

    // For your own engine, storage, notifications and more. Already included in kdor
    implementation("io.github.saifullah-nurani:kdor-core:1.0.0")

    // Optional: OkHttp as the engine
    implementation("io.github.saifullah-nurani:kdor-okhttp:1.0.0")

    // Optional: Ktor as the engine. It needs both lines
    implementation("io.github.saifullah-nurani:kdor-ktor:1.0.0")
    implementation("io.ktor:ktor-client-okhttp:3.4.1")
}
```

You need Android 7 (API 24) or iOS 14, and Kotlin 2.3 or newer. On Android you don't have to pass a `Context`.

## First download

```kotlin
val kdor = Kdor()

val task = kdor.enqueue("https://example.com/film.mp4")

task.state.collect { download ->
    println("${download.status}, ${download.percent} %")
}
```

Create one `Kdor` for the whole app and do it at app start: in `Application.onCreate()` on Android, and in
`didFinishLaunchingWithOptions` on iOS. The system sometimes starts your app without a screen just to finish a download,
and Kdor has to be ready then.

### What to download

Only the URL is required. Everything else is optional:

```kotlin
kdor.enqueue("https://example.com/report?id=7") {
    id = "report-7"                             // your own id for this download
    fileName = "Report.pdf"                     // default: name from the server or the URL
    destination = Destination.PublicDownloads("Reports")
    ifFileExists = FileConflict.Rename          // or Overwrite, or Fail
    header("Authorization", "Bearer $token")
    checksum = Checksum.sha256(expectedHash)    // md5 works too
    network = NetworkRequirement.Unmetered      // wait for Wi-Fi
    priority = DownloadPriority.High
    title = "Yearly report"                     // for the notification
    tag = "reports"                             // to pause or cancel a group
    metadata["author"] = "Asha"                 // your own data, saved with the download
}
```

If you set an `id`, the same file is not downloaded twice. Calling `enqueue` again with that `id` continues the
download, or does nothing if the file is already complete.

Where the file is saved:

| Destination | Android | iOS |
| :--- | :--- | :--- |
| `AppFolder("podcasts")` | a private folder of your app | a private folder of your app |
| `PublicDownloads("Reports")` | *Download/Reports* | your app's folder in the *Files* app |
| `Folder(path)` | a path, or a folder the user picked | a path |

### Control and watch

```kotlin
task.pause()
task.resume()
task.cancel()
task.remove(deleteFile = true)
val file = task.await().file                    // waits until the file is complete

kdor.downloads                                  // StateFlow of all downloads, even after a restart
kdor.observe("report-7")                        // Flow of one download
kdor.pauseAll(tag = "reports")
```

Each `Download` has what you need to show it in a list: `status`, `progress`, `percent`, `downloadedBytes`,
`totalBytes`, `bytesPerSecond`, `remainingMillis`, `file` and `error`.

If you use Swift or Java, a `DownloadListener` is easier than flows:

```swift
class Listener: DownloadListenerAdapter {
    override func onCompleted(download: Download) {
        print(download.file ?? "")
    }
}

kdor.addListener(listener: Listener())
```

### Settings

You can change these at any time:

```kotlin
kdor.settings = kdor.settings.copy(maxConcurrentDownloads = 1, speedLimit = 500_000)
```

| Setting | Default | What it does |
| :--- | :---: | :--- |
| `maxConcurrentDownloads` | 3 | How many files download at once. Use 1 to download them one by one. |
| `connectionsPerDownload` | 4 | How many connections a big file can use. Use 1 for a single connection. |
| `speedLimit` | none | Bytes per second, shared by all downloads. |
| `network` | `Any` | Use `Unmetered` to download only on Wi-Fi. |

Changes apply right away, except `connectionsPerDownload`, which applies to downloads that start later.

Kdor does not save these settings. If your users can change them, save them in your app and pass them in
`Kdor { settings = ... }` at the next start.

`Kdor { }` has a few more options, such as `headers` for every request and `timeouts`. Set `continueOnStart = false` if
downloads should not continue on their own after a restart.

### When something goes wrong

| Problem | What Kdor does |
| :--- | :--- |
| No internet, or no Wi-Fi when the download needs it | Waits, then continues on its own. |
| The connection breaks or the server is busy | Tries again after about 1, 2, 4, 8 and 16 seconds, or when the server says so. The count starts over once new data arrives. |
| The app is closed or crashes | Continues from where it stopped. See [In the background](#in-the-background). |
| The file changed on the server | Starts over, so you never get a mix of two versions. |
| File not found, no space left, wrong checksum | Fails right away. Call `resume()` to try again. |

Check the code of `error` to see what happened, for example `NoSpace`, `ChecksumMismatch` or `HttpStatus`. You can also
[change the retry rules](#replace-any-part).

## Engines

The engine is the part that talks to the server.

| Engine | Module | Android | iOS | Good for |
| :--- | :--- | :---: | :---: | :--- |
| `HttpUrlConnectionEngine` | `kdor` | default | | No extra library |
| `UrlSessionEngine` | `kdor` | | default | No extra library |
| `BackgroundUrlSessionEngine` | `kdor` | | yes | Downloads that continue while the iOS app is closed |
| `OkHttpEngine` | `kdor-okhttp` | yes | | Using your app's `OkHttpClient` |
| `KtorEngine` | `kdor-ktor` | yes | yes | Using your app's `HttpClient` |

```kotlin
val kdor = Kdor {
    engine = KtorEngine(httpClient)
}
```

Want a different engine on each platform? Use `expect` and `actual`:

```kotlin
// commonMain
expect fun downloadEngine(): DownloadEngine

// androidMain
actual fun downloadEngine(): DownloadEngine = OkHttpEngine(okHttpClient)

// iosMain
actual fun downloadEngine(): DownloadEngine = BackgroundUrlSessionEngine()
```

### Change an engine

All engines are open classes. Inherit from one and override what you need:

```kotlin
class ProxyEngine(private val proxy: Proxy) : HttpUrlConnectionEngine() {
    override fun openConnection(url: URL) = url.openConnection(proxy) as HttpURLConnection
}

class QuietEngine : UrlSessionEngine() {
    override fun configuration() = super.configuration().apply { allowsConstrainedNetworkAccess = false }
}
```

### Write your own

Inherit from `StreamingDownloadEngine` and send the request with your client. Kdor does the rest: resume, multiple
connections, retries, checksums and the speed limit.

```kotlin
class MyEngine(private val client: MyClient) : StreamingDownloadEngine() {
    override val name = "MyClient"

    override suspend fun <T> execute(request: HttpRequest, block: suspend (HttpResponse) -> T): T {
        val answer = client.get(request.url, request.headers.toMap())
        try {
            return block(MyResponse(answer))
        } finally {
            answer.close()
        }
    }
}

class MyResponse(private val answer: MyAnswer) : HttpResponse {
    override val status get() = answer.status
    override val headers get() = HttpHeaders.of(answer.headers)
    override val url get() = answer.url

    override suspend fun read(buffer: ByteArray, offset: Int, length: Int) = answer.read(buffer, offset, length)
}
```

A few tips:

- If your client keeps connections open, close them in `networkChanged()`. They stop working when the phone switches
  from Wi-Fi to mobile data.
- If your client blocks the thread, use `BlockingDownloadEngine` (Android). It handles threads and cancelling.
- If something else does the whole download, like a system service or FTP, implement `DownloadEngine` directly.
- To test your engine, use `EngineContractTest` from `kdor-testkit`. It runs 33 tests against a small server that
  misbehaves on purpose. This module is not on Maven Central, so copy it from this repository.

## Notifications

Notifications work without any code. On Android, each download shows its progress and has buttons for pause, resume,
cancel and retry. iOS can't show progress in a notification, so it tells the user when a download is complete or has
failed.

**Change the text**

```kotlin
object CustomTexts : NotificationTexts() {
    override val pause = "Hold"
    override val resume = "Continue"
    override val cancel = "Stop"

    override fun text(download: Download) = when (download.status) {
        DownloadStatus.Completed -> "Your file is ready"
        else -> super.text(download)
    }
}

val kdor = Kdor { texts = CustomTexts }
```

**Change the design**

On Android you get the notification builder, on iOS the notification content:

```kotlin
// androidMain
class MyNotifier : SystemDownloadNotifier() {
    override fun customize(builder: NotificationCompat.Builder, download: Download) {
        builder.setSmallIcon(R.drawable.ic_download).setColor(Color.RED)
    }

    // What happens on tap. By default, the file opens.
    override fun contentIntent(download: Download): PendingIntent? = openDetails(download.id)
}

// iosMain
class MyNotifier : SystemDownloadNotifier() {
    override fun customize(content: UNMutableNotificationContent, download: Download) {
        content.setSubtitle("My app")
    }
}

// Both
val kdor = Kdor { notifier = MyNotifier() }
```

**Change the groups**

By default there are two groups: running downloads, and everything else (waiting, paused or finished). You can group them
your own way on both platforms:

```kotlin
class MyNotifier : SystemDownloadNotifier() {
    // Downloads with the same tag go together. Without a tag, a download stands alone.
    override fun group(download: Download): String? = download.request.tag
}

object MyTexts : NotificationTexts() {
    override fun groupTitle(group: String, downloads: List<Download>) = "Episodes of $group"
}
```

On Android, override `customizeTitle` to style the title of a group.

Android also requires a notification for the background work itself. By default, that is the title of the running
downloads. If you use your own groups, it appears next to them, and you can style it like this:

```kotlin
class MyBackground : SystemBackgroundExecution() {
    override fun customize(builder: NotificationCompat.Builder, active: List<Download>) {
        builder.setSmallIcon(R.drawable.ic_download).setColor(Color.RED)
    }
}

val kdor = Kdor {
    notifier = MyNotifier()
    background = MyBackground()
}
```

**Build your own**

Inherit from `AbstractDownloadNotifier` and write `showProgress`, `showCompleted`, `showFailed` and `dismiss`. This is
useful for a Live Activity, for example. For full control, implement `DownloadNotifier`.

**Turn them off**

Use `notifier = DownloadNotifier.None` for all downloads, or `showNotification = false` in a request for just one.

## In the background

| System | How downloads continue after the user leaves the app |
| :--- | :--- |
| Android 14 and newer | A user-initiated data transfer job, plus a foreground service if you allow it |
| Android 7 to 13 | A foreground service |
| iOS | About 30 seconds, or for as long as needed with `BackgroundUrlSessionEngine` |

### On Android

It works without any setup. However, some phones, such as OPPO, freeze apps in the background. The file still arrives,
but with long breaks. To avoid that on Android 14 and newer, add this permission to your app's manifest, and Kdor will
also use a foreground service:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
```

Before you add it, you should know:

- Google Play will ask why your app needs it. That is why Kdor doesn't add it for you.
- Since Android 15, the service can run for six hours a day while the app is in the background. After that, only the job
  continues.
- If the internet is gone, the service waits up to ten minutes for it.
- If your app has this permission for another reason and you don't want the service, override `usesForegroundService` in
  `SystemBackgroundExecution`.

### On iOS

iOS gives an app about 30 seconds after the user leaves it. For longer downloads, use `BackgroundUrlSessionEngine`. iOS
then does the download itself, even while your app is closed, and wakes the app when it is done. Add this to your app
delegate:

```swift
func application(
    _ application: UIApplication,
    handleEventsForBackgroundURLSession identifier: String,
    completionHandler: @escaping () -> Void
) {
    BackgroundEvents.shared.handle(identifier: identifier, completionHandler: completionHandler)
}
```

To use `BackgroundEvents` and the other classes in Swift, export both modules from your framework:

```kotlin
iosTarget.binaries.framework {
    export("io.github.saifullah-nurani:kdor:1.0.0")
    export("io.github.saifullah-nurani:kdor-core:1.0.0")
}

commonMain.dependencies {
    api("io.github.saifullah-nurani:kdor:1.0.0")        // export needs api()
    api("io.github.saifullah-nurani:kdor-core:1.0.0")
}
```

## Replace any part

Pass your own class for any part you want to change:

```kotlin
val kdor = Kdor {
    engine = OkHttpEngine(client)
    storage = EncryptedStorage()
    store = DatabaseStore(database)
    retryPolicy = ExponentialBackoff(maxRetries = 10)
    interceptors += TokenInterceptor(session)
}
```

| Part | Interface | Default | Other choices |
| :--- | :--- | :--- | :--- |
| HTTP client | `DownloadEngine` | see [Engines](#engines) | `StreamingDownloadEngine`, `BlockingDownloadEngine` |
| Files | `DownloadStorage` | `SystemDownloadStorage` | |
| Saved list of downloads | `DownloadStore` | `FileDownloadStore` | `TextDownloadStore`, `InMemoryDownloadStore` |
| Notifications | `DownloadNotifier` | `SystemDownloadNotifier` | `AbstractDownloadNotifier`, `None` |
| Background work | `BackgroundExecution` | `SystemBackgroundExecution` | `None` |
| Network check | `NetworkMonitor` | `SystemNetworkMonitor` | `AlwaysOnline` |
| Retries | `RetryPolicy` | `ExponentialBackoff` | `Never` |
| File names | `FileNameResolver` | `DefaultFileNameResolver` | |
| Speed limit | `BandwidthLimiter` | `SteadyBandwidthLimiter` | |
| Queue order | `Comparator<Download>` | priority, then oldest first | |
| Requests and responses | `DownloadInterceptor` | | |
| Logs | `KdorLogger` | `None` | `System` |

You can inherit from all default classes except `SteadyBandwidthLimiter`. This also works in common code.

**Add a fresh token to each request**

Headers you set in a request are saved with the download, so a token may be too old later. Add it in an interceptor
instead:

```kotlin
class TokenInterceptor(private val session: Session) : DownloadInterceptor {
    override suspend fun onRequest(download: Download, request: HttpRequest) =
        request.withHeader("Authorization", "Bearer ${session.freshToken()}")

    // The file is complete but not visible yet. Throw a KdorException to reject it.
    override suspend fun onFileReady(download: Download, file: String) = scan(file)
}
```

**Use your own database**

You only need two columns, an id and a text:

```kotlin
class DatabaseStore(private val queries: DownloadQueries) : TextDownloadStore() {
    override suspend fun readAll() = queries.selectAll()
    override suspend fun write(id: String, text: String) = queries.insertOrReplace(id, text)
    override suspend fun remove(id: String) = queries.delete(id)
}
```

**Change the retry rules**

```kotlin
class PatientRetry : ExponentialBackoff(maxRetries = 20) {
    override fun shouldRetry(error: DownloadError) = super.shouldRetry(error) || error.httpStatus == 403
}
```

## Setup

### Android

Kdor adds these permissions for you: `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE` and
`RUN_USER_INITIATED_JOBS`. The rest depends on what your app does:

- **Show notifications:** on Android 13 and newer, ask the user for `POST_NOTIFICATIONS`. Downloads work without it, but
  nothing is shown.
- **Save to the public folder:** on Android 9 and older, `PublicDownloads` needs `WRITE_EXTERNAL_STORAGE`. Newer versions
  need nothing.
- **Let the user pick a folder:** open `ACTION_OPEN_DOCUMENT_TREE`, call `takePersistableUriPermission` with the result,
  and pass `Destination.Folder(uri.toString())`.
- **Avoid breaks in the background:** see the [foreground service permission](#on-android).

To open a finished file in another app, use `download.openIntent(context)`. To share it, use
`download.contentUri(context)`.

### iOS

- **Show files in the *Files* app:** set `UIFileSharingEnabled` and `LSSupportsOpeningDocumentsInPlace` to `YES` in
  Info.plist.
- **Ask for notifications:** Kdor asks the user at the first download. To ask at another time, override
  `asksForPermission` in `SystemDownloadNotifier`.
- **Show notifications while the app is open:** iOS hides them by default. Allow them in `willPresent` of your
  `UNUserNotificationCenter` delegate.
- **Handle a tap:** the same delegate is called. The download id is in `userInfo` under the key `kdor.download`.

### Plain `http://` addresses

Android and iOS block them by default. On Android, set `android:usesCleartextTraffic="true"` or use a network security
config. On iOS, add an `NSAppTransportSecurity` exception.

## Good to know

**Servers**

- A download can only continue if the server supports range requests. If not, it starts over.
- Some servers reject requests from `okhttp` or without a user agent. Set your own in `Kdor { }`:
  `headers = HttpHeaders.of("User-Agent" to "MyApp/1.0")`.

**Network**

- After three seconds without internet, downloads change to `WaitingForNetwork`. They continue when it is back. If the
  server can't resume a file, Kdor first reads whatever still arrives.
- When the network changes and no data arrives for ten seconds, Kdor opens a new connection. With `KtorEngine` and OkHttp
  this can take more than a minute. To avoid that, let Kdor create the client:
  `KtorEngine { HttpClient(OkHttp) { engine { config { connectionPool(ConnectionPool()) } } } }`.

**Android**

- If the app crashes or Android stops it, downloads continue on their own, usually within 30 minutes, or as soon as the
  user opens the app. After *Force stop* or a phone restart, the user has to open the app.
- Android deletes unfinished files in the public folder after a week, so a download paused for longer starts over.
- Only the newest 30 results stay in the notifications (12 on Android 10 and 11), because Android limits how many an app
  can show.
- On Android 14 and newer, users can swipe away the progress. It stays hidden until there is news, such as a completed
  download.
- Android 7.0 can't connect to servers with a P-384 certificate key. This is a bug in Android itself.

**iOS**

- `BackgroundUrlSessionEngine` uses one connection per file and ignores the speed limit. If a server can't be reached, you
  get no error, because iOS keeps trying for up to a week.
- If the user closes the app in the app switcher, iOS stops its downloads. They continue when the app is opened again.
- With `KtorEngine`, the speed limit only works if the server supports range requests.

**Engines and instances**

- You can change the engine without losing unfinished downloads. Only switching to or from `BackgroundUrlSessionEngine`
  starts them over.
- If you create more than one `Kdor`, give each its own `name`, and each background engine its own `identifier`.

## Sample app

The app in the screenshots is in this repository. You can switch engines during a download, set limits and open finished
files.

```bash
./gradlew :androidApp:installDebug
```

For iOS, open `iosApp/iosApp.xcodeproj` in Xcode and run it.

## Build

| Module | What is inside |
| :--- | :--- |
| `kdor-core` | Interfaces, base classes and the code all engines share |
| `kdor` | The download manager, default engines, files, notifications and background work |
| `kdor-okhttp`, `kdor-ktor` | The OkHttp and Ktor engines |
| `kdor-testkit` | A test server, and tests for engines, storages and stores |
| `composeApp`, `androidApp`, `iosApp` | The sample app |

```bash
./gradlew testAndroidHostTest                  # on your computer
./gradlew iosSimulatorArm64Test                # in the iOS Simulator
./gradlew :kdor:connectedAndroidDeviceTest     # on an Android device
./gradlew dokkaGenerate                        # API docs in build/dokka/html
```

iOS background downloads and notifications can only be tested inside an app. For that you need a Mac with Apple silicon
and a running simulator:

```bash
xcrun simctl boot "iPhone 17"
./gradlew :kdor:iosAppTest
```

**Tested on**

- An OPPO phone with Android 16: files, notifications, background work and all engines
- The iOS 26 Simulator: shared code, all iOS engines, notifications and background downloads
- Emulators with Android 7.0, 8.0 and 10, with an earlier build

Not tested yet: a real iPhone, Samsung phones and other Android versions. If something doesn't work on your device, please
[open an issue](https://github.com/saifullah-nurani/Kdor/issues).

## License

[MIT](LICENSE)
