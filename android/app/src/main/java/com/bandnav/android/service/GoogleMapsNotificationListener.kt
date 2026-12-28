package com.bandnav.android.service

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import com.bandnav.android.BandNavApplication
import com.bandnav.android.model.TurnManeuver
import java.util.Locale

data class ExternalNavState(
    val active: Boolean = false,
    val distance: String = "-- m",
    val maneuver: TurnManeuver = TurnManeuver.STRAIGHT,
    val rawText: String = "",
    val updatedAtMs: Long = 0L
)

/**
 * Reads live turn-by-turn navigation notifications from Google Maps (`com.google.android.apps.maps`)
 * and forwards parsed distance/maneuver data to BandNavApplication for streaming to Mi Band 9.
 */
class GoogleMapsNotificationListener : NotificationListenerService() {
    private val activeCalls = mutableMapOf<String, CallNotificationInfo>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as? BandNavApplication ?: return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

        if (sbn.packageName != MAPS_PACKAGE) {
            if (!app.preferences.callSyncEnabled) return
            val info = CallNotificationParser.parsePosted(
                packageName = sbn.packageName,
                category = sbn.notification.category,
                title = title,
                text = text
            ) ?: return
            val key = sbn.key ?: "${sbn.packageName}:${sbn.id}"
            val prev = activeCalls[key]
            if (prev?.caller == info.caller && prev.app == info.app) return
            activeCalls[key] = info
            app.onCallAlert("ringing", info.caller, info.app)
            return
        }

        if (!app.preferences.googleMapsBridge) return

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val primaryInfo = extras.getCharSequence("android.ongoingActivityNoti.primaryInfo")?.toString().orEmpty()

        val combined = listOf(title, primaryInfo, text, bigText, subText)
            .map { it.replace('\u00A0', ' ').trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")
        if (combined.isBlank()) return

        val distance = parseDistance(combined) ?: return
        val maneuver = parseManeuver(combined)
        app.updateExternalNav(
            ExternalNavState(
                active = true,
                distance = distance,
                maneuver = maneuver,
                rawText = combined,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as? BandNavApplication ?: return
        if (sbn.packageName == MAPS_PACKAGE) {
            app.updateExternalNav(ExternalNavState(active = false))
            return
        }
        val key = sbn.key ?: "${sbn.packageName}:${sbn.id}"
        val removed = activeCalls.remove(key) ?: return
        app.onCallAlert("end", removed.caller, removed.app)
    }

    companion object {
        const val MAPS_PACKAGE = "com.google.android.apps.maps"

        private val DISTANCE_REGEX = Regex(
            pattern = """(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft)\b""",
            option = RegexOption.IGNORE_CASE
        )

        fun isEnabled(context: Context): Boolean {
            return NotificationManagerCompat.getEnabledListenerPackages(context)
                .contains(context.packageName)
        }

        fun openSettings(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }

        internal fun parseDistance(text: String): String? {
            val match = DISTANCE_REGEX.find(text) ?: return null
            val num = match.groupValues[1].replace(',', '.')
            val unit = match.groupValues[2].lowercase(Locale.US)
            return "$num $unit"
        }

        internal fun parseManeuver(text: String): TurnManeuver {
            val lower = text.lowercase(Locale.US)
            return when {
                lower.contains("u-turn") || lower.contains("u turn") || lower.contains("putar balik") || lower.contains("balik arah") -> TurnManeuver.U_TURN
                lower.contains("arrive") || lower.contains("tiba") || lower.contains("sampai") || lower.contains("tujuan") -> TurnManeuver.ARRIVE
                lower.contains("roundabout") || lower.contains("rotary") || lower.contains("bundaran") -> TurnManeuver.ROUNDABOUT
                lower.contains("sharp left") || lower.contains("tajam kiri") || lower.contains("belok tajam ke kiri") -> TurnManeuver.SHARP_LEFT
                lower.contains("sharp right") || lower.contains("tajam kanan") || lower.contains("belok tajam ke kanan") -> TurnManeuver.SHARP_RIGHT
                lower.contains("fork left") || lower.contains("simpang kiri") -> TurnManeuver.FORK_LEFT
                lower.contains("fork right") || lower.contains("simpang kanan") -> TurnManeuver.FORK_RIGHT
                lower.contains("keep left") || lower.contains("tetap di kiri") -> TurnManeuver.KEEP_LEFT
                lower.contains("keep right") || lower.contains("tetap di kanan") -> TurnManeuver.KEEP_RIGHT
                lower.contains("slight left") || lower.contains("agak kiri") || lower.contains("serong kiri") -> TurnManeuver.SLIGHT_LEFT
                lower.contains("slight right") || lower.contains("agak kanan") || lower.contains("serong kanan") -> TurnManeuver.SLIGHT_RIGHT
                lower.contains("left") || lower.contains("kiri") -> TurnManeuver.TURN_LEFT
                lower.contains("right") || lower.contains("kanan") -> TurnManeuver.TURN_RIGHT
                else -> TurnManeuver.STRAIGHT
            }
        }
    }
}
