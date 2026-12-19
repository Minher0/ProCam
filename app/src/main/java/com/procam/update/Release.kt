package com.procam.update

import org.json.JSONObject

/** A published ProCam release, as GitHub describes it. */
data class Release(
    /** "1.9.0", from the tag "v1.9.0". */
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    /** Lower-case hex SHA-256 of the APK as GitHub computed it, when GitHub provides it. */
    val sha256: String?,
    val pageUrl: String,
)

object Versions {
    /** "v1.10.2" or "1.10.2" -> [1, 10, 2]; null when it is not a version. */
    fun parse(text: String): List<Int>? {
        val parts = text.trim().removePrefix("v").removePrefix("V").split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        return parts.map { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null }
    }

    /** True when [candidate] is a later version than [current] (1.10.0 > 1.9.3). */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return true
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

object ReleaseParser {
    /**
     * Reads GitHub's "latest release" answer: the tag, the notes and the APK asset. Null when it
     * is a draft or prerelease, has no APK, or is not a release at all.
     */
    fun parse(json: String): Release? = runCatching {
        val o = JSONObject(json)
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val version = o.optString("tag_name").removePrefix("v").takeIf { Versions.parse(it) != null } ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        var apk: JSONObject? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                apk = a
                break
            }
        }
        val asset = apk ?: return null
        val url = asset.optString("browser_download_url").takeIf { it.startsWith("https://") } ?: return null
        Release(
            version = version,
            notes = ReleaseNotes.plain(o.optString("body")),
            apkUrl = url,
            apkSize = asset.optLong("size"),
            sha256 = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
                ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } },
            pageUrl = o.optString("html_url"),
        )
    }.getOrNull()
}

object ReleaseNotes {
    /** The release notes' Markdown as plain text: no ** or `, headings as lines, bullets as dots. */
    fun plain(markdown: String): String = markdown.lineSequence()
        // "Download the APK below" is for the release page, not for the app that installs it.
        .filterNot { it.trimStart().startsWith("**Installer**") || it.trimStart().startsWith("**Install**") }
        .map { line ->
            var l = line.trimEnd()
            l = l.replace("**", "").replace("`", "")
            l = l.replace(Regex("^#{1,6}\\s*"), "")
            l = l.replace(Regex("^(\\s*)[-*]\\s+")) { m -> m.groupValues[1] + "\u2022 " }
            l
        }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}
