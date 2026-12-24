# Changelog

## 1.0.0

First release.

- Download any type of file on Android and iOS, with a queue, pause and resume, priorities, retries, multiple connections
  per file, checksums and a speed limit. The list of downloads survives an app restart.
- Choose an engine: HttpURLConnection, OkHttp, Ktor, URLSession or background URLSession. Or write your own.
- Notifications with progress and buttons on Android, and with results on iOS. You can change the groups, text and
  design.
- Downloads continue in the background on Android and iOS.
- Every part is an interface, so you can replace it with your own class.
