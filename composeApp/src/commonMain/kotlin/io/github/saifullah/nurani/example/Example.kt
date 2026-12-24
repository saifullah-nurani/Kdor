package io.github.saifullah.nurani.example

/** A public file to try. */
class Example(val name: String, val url: String)

val examples = listOf(
    Example("Photo", "https://picsum.photos/id/29/4000/2670"),
    Example("Music", "https://storage.googleapis.com/exoplayer-test-media-0/Jazz_In_Paris.mp3"),
    Example("Video, 65 MB", "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"),
    Example("PDF", "https://www.rfc-editor.org/rfc/rfc9110.pdf"),
    // This server does not say how big the file is.
    Example("ZIP", "https://github.com/Kotlin/kotlinx.coroutines/archive/refs/tags/1.10.2.zip"),
    Example("100 MB", "https://nbg1-speed.hetzner.com/100MB.bin"),
    Example("Broken link", "https://www.rfc-editor.org/does-not-exist.pdf"),
)
