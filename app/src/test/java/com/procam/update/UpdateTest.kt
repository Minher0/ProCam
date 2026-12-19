package com.procam.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class VersionsTest {
    @Test fun comparesNumbersNotText() {
        assertTrue(Versions.isNewer("1.10.0", "1.9.3"))
        assertTrue(Versions.isNewer("v1.8.1", "1.8.0"))
        assertTrue(Versions.isNewer("2.0", "1.99.99"))
        assertFalse(Versions.isNewer("1.8.0", "1.8.0"))
        assertFalse(Versions.isNewer("1.8", "1.8.0"))
        assertFalse(Versions.isNewer("1.7.9", "1.8.0"))
        assertFalse(Versions.isNewer("nightly", "1.8.0"))
        assertEquals(listOf(1, 8, 0), Versions.parse("v1.8.0"))
        assertNull(Versions.parse("1.8.0-beta"))
    }

    @Test fun notesBecomePlainText() {
        val md = "**Installer** : téléchargez `ProCam-1.9.0.apk` ci-dessous.\n\n### Nouveautés\n- **60 i/s** en vidéo\n  - en 1080p\n\n\n\nFin."
        assertEquals("Nouveautés\n\u2022 60 i/s en vidéo\n  \u2022 en 1080p\n\nFin.", ReleaseNotes.plain(md))
    }
}

/** GitHub's "latest release" answer, as the API returns it (trimmed to the fields that matter). */
@RunWith(RobolectricTestRunner::class)
class ReleaseParserTest {
    private val json = """
        {
          "html_url": "https://github.com/Minher0/ProCam/releases/tag/v1.9.0",
          "tag_name": "v1.9.0",
          "name": "ProCam 1.9.0",
          "draft": false,
          "prerelease": false,
          "body": "**Installer** : téléchargez `ProCam-1.9.0.apk` ci-dessous.\n\n### Nouveauté\n- **Mises à jour** dans l'app",
          "assets": [
            {
              "name": "ProCam-1.9.0.apk",
              "content_type": "application/vnd.android.package-archive",
              "size": 2835057,
              "digest": "sha256:E76F78F9A83CD571D616BF8FD4A734168C303F63B5F8E931346B1EF341E275F2",
              "browser_download_url": "https://github.com/Minher0/ProCam/releases/download/v1.9.0/ProCam-1.9.0.apk"
            }
          ]
        }
    """.trimIndent()

    @Test fun readsTheReleaseAndItsApk() {
        val r = ReleaseParser.parse(json)!!
        assertEquals("1.9.0", r.version)
        assertEquals("https://github.com/Minher0/ProCam/releases/download/v1.9.0/ProCam-1.9.0.apk", r.apkUrl)
        assertEquals(2835057L, r.apkSize)
        assertEquals("e76f78f9a83cd571d616bf8fd4a734168c303f63b5f8e931346b1ef341e275f2", r.sha256)
        assertEquals("Nouveauté\n\u2022 Mises à jour dans l'app", r.notes)
    }

    @Test fun ignoresWhatCannotBeInstalled() {
        assertNull(ReleaseParser.parse(json.replace("\"prerelease\": false", "\"prerelease\": true")))
        assertNull(ReleaseParser.parse(json.replace("ProCam-1.9.0.apk\",", "ProCam-1.9.0.zip\",")))
        assertNull(ReleaseParser.parse(json.replace("https://github.com/Minher0/ProCam/releases/download", "http://example.com")))
        assertNull(ReleaseParser.parse("{\"message\": \"Not Found\"}"))
        // No digest from GitHub: still installable, verified by size and signature only.
        assertNull(ReleaseParser.parse(json.replace("\"digest\": \"sha256:", "\"digest\": \"md5:"))!!.sha256)
    }
}
