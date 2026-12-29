package com.navil.android.util

import java.util.Locale

internal object GpxXmlWriter {
    fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun appendHeader(sb: StringBuilder, safeTitle: String, creator: String = "Navil") {
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"").append(escapeXml(creator))
            .append("\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata><name>").append(safeTitle).append("</name></metadata>\n")
    }

    fun appendTrackPoint(
        sb: StringBuilder,
        lat: Double,
        lon: Double,
        eleM: Double = Double.NaN,
        timeIso: String? = null
    ) {
        sb.append(String.format(Locale.US, "      <trkpt lat=\"%.6f\" lon=\"%.6f\">", lat, lon))
        if (eleM.isFinite()) {
            sb.append(String.format(Locale.US, "<ele>%.1f</ele>", eleM))
        }
        if (!timeIso.isNullOrEmpty()) {
            sb.append("<time>").append(timeIso).append("</time>")
        }
        sb.append("</trkpt>\n")
    }
}
