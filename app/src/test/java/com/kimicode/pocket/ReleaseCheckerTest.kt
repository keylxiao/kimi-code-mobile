package com.kimicode.pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseCheckerTest {
    @Test
    fun comparesNumericAndPrereleaseVersions() {
        assertTrue(ReleaseChecker.isNewer("1.9.0", "v1.10.0"))
        assertTrue(ReleaseChecker.isNewer("1.9.0", "1.9.1"))
        assertTrue(ReleaseChecker.isNewer("1.9.0-beta.1", "1.9.0"))
        assertFalse(ReleaseChecker.isNewer("1.9.0", "1.9.0"))
        assertFalse(ReleaseChecker.isNewer("1.10.0", "1.9.0"))
        assertEquals(0, ReleaseChecker.compareVersions("v1.2.0", "1.2"))
    }

    @Test
    fun parsesReleaseWithExpectedApkAsset() {
        val release = ReleaseChecker.parseLatestRelease(
            """
            {
              "tag_name": "v1.9.0",
              "body": "任务通知和应用内更新",
              "assets": [
                {
                  "name": "app-release.apk",
                  "size": 5781407,
                  "browser_download_url": "https://github.com/keylxiao/kimi-code-mobile/releases/download/v1.9.0/app-release.apk"
                }
              ]
            }
            """.trimIndent()
        )
        assertEquals("1.9.0", release?.version)
        assertEquals(5781407L, release?.apkSize)
        assertEquals("任务通知和应用内更新", release?.notes)
    }

    @Test
    fun rejectsMissingOrUntrustedApkAssets() {
        assertNull(ReleaseChecker.parseLatestRelease("""{"tag_name":"v2.0.0","assets":[]}"""))
        assertNull(
            ReleaseChecker.parseLatestRelease(
                """
                {
                  "tag_name": "v2.0.0",
                  "assets": [{
                    "name": "app-release.apk",
                    "browser_download_url": "https://example.com/app-release.apk"
                  }]
                }
                """.trimIndent()
            )
        )
    }
}
