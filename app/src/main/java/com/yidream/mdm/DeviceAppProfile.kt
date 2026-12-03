package com.yidream.mdm

internal object DeviceAppProfile {
    val utilityFamilies = setOf("calculator", "clock", "calendar", "recorder", "notes")
    val utilityPackages = mapOf(
        "calculator" to setOf("com.android.calculator2", "com.google.android.calculator"),
        "clock" to setOf("com.android.deskclock", "com.google.android.deskclock"),
        "calendar" to setOf("com.android.calendar", "com.google.android.calendar"),
        "recorder" to setOf("com.android.soundrecorder", "com.google.android.apps.recorder"),
        "notes" to setOf("com.android.notes", "com.android.notepad", "com.google.android.keep")
    )
    val mp3Packages = setOf(
        "com.android.calculator2", "com.google.android.calculator",
        "com.android.deskclock", "com.google.android.deskclock",
        "com.android.calendar", "com.google.android.calendar",
        "com.android.soundrecorder", "com.google.android.apps.recorder",
        "com.android.notes", "com.android.notepad", "com.google.android.keep",
        "com.jtech.zemer", "tfilon.tfilon", "net.calj.android", "com.rhmsoft.pulsar",
        "fm.jewishmusic.application", "app.tfs.prod", "app.tfs.music", "com.pixel.offlineplayer", "com.theveloper.pixelplayer",
        "com.pixelmusickosher.player.debug", "com.teslacoilsw.launcher",
        "com.android.documentsui", "com.google.android.documentsui"
    )
    val qinPackages = mp3Packages + setOf("com.waze", "app.kosherscan.kosher_scan")
    val retainedVideoExceptions = mp3Packages - "com.teslacoilsw.launcher"

    // These apps expose video content or video files; adding an app allowance
    // never silently authorizes its video capability in an audio-only profile.
    val knownVideoPackages = setOf(
        "app.tfs.prod", "it.ncaferra.pixelplayerfree", "it.ncaferra.pixelplayer",
        "com.google.android.apps.nbu.files", "com.android.documentsui", "com.google.android.documentsui",
        "com.google.android.apps.photos", "com.android.gallery", "com.android.gallery3d",
        "com.sec.android.gallery3d", "com.miui.gallery", "com.sec.android.app.myfiles",
        "com.mi.android.globalFileexplorer", "com.mi.android.globalFileexplorerlite",
        "com.google.android.youtube", "com.google.android.apps.youtube.music", "org.videolan.vlc",
        "com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.pro", "com.android.chrome",
        "com.chrome.beta", "org.mozilla.firefox", "com.sec.android.app.sbrowser",
        "com.opera.browser", "com.opera.mini.native", "com.microsoft.emmx", "com.brave.browser",
        "com.duckduckgo.mobile.android", "com.UCMobile.intl", "com.kiwibrowser.browser",
        "com.vivaldi.browser", "com.android.browser"
    )

    fun packages(profile: String?): Set<String>? = when (profile) {
        "mp3" -> mp3Packages
        "qin" -> qinPackages
        else -> null
    }
}
