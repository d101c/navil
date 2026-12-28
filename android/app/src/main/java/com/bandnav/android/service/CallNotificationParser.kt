package com.bandnav.android.service

import java.util.Locale

data class CallNotificationInfo(
    val state: String,
    val caller: String,
    val app: String
)

/**
 * Pure parser for incoming call notifications across dialer and VoIP apps.
 */
object CallNotificationParser {
    val CALL_PACKAGES: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.incallui"
    )

    private val INCOMING_KEYWORDS = listOf(
        "incoming",
        "ringing",
        "calling",
        "voice call",
        "video call",
        "panggilan masuk",
        "panggilan suara",
        "panggilan video",
        "berdering",
        "memanggil"
    )

    fun appLabel(packageName: String): String = when (packageName) {
        "com.whatsapp" -> "WhatsApp"
        "com.whatsapp.w4b" -> "WhatsApp Business"
        "org.telegram.messenger" -> "Telegram"
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.incallui" -> "Phone"
        else -> packageName.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
    }

    fun parsePosted(
        packageName: String,
        category: String?,
        title: String,
        text: String
    ): CallNotificationInfo? {
        val isCallCategory = category == "call"
        val isCallPackage = packageName in CALL_PACKAGES
        if (!isCallCategory && !isCallPackage) return null

        val combined = "$title $text".lowercase(Locale.US)
        if (!isCallCategory && INCOMING_KEYWORDS.none { combined.contains(it) }) return null

        val cleanTitle = title.replace('\u00A0', ' ').trim()
        val caller = cleanTitle.ifBlank {
            text.replace('\u00A0', ' ').trim().ifBlank { "Unknown caller" }
        }
        return CallNotificationInfo(
            state = "ringing",
            caller = caller.take(64),
            app = appLabel(packageName)
        )
    }
}
