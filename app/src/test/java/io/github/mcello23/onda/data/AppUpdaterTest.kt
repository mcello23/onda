package io.github.mcello23.onda.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class AppUpdaterTest {

    private val validSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    @Test
    fun parseLatestReleaseExtractsSignedAssetDigestAndBuildCode() {
        val raw = """
            {
              "tag_name": "v1.2.3-b110",
              "name": "Onda v1.2.3-b110",
              "html_url": "https://github.com/mcello23/onda/releases/tag/v1.2.3-b110",
              "draft": false,
              "prerelease": false,
              "body": "[build:110]\n- Fix high memory usage and car HD logos\n- Add in-app self-updater",
              "assets": [
                {
                  "name": "onda-v1.2.3-b110-unsigned.apk",
                  "browser_download_url": "https://github.com/mcello23/onda/releases/download/v1.2.3-b110/onda-v1.2.3-b110-unsigned.apk",
                  "size": 2700000
                },
                {
                  "name": "onda-v1.2.3-b110.apk",
                  "browser_download_url": "https://github.com/mcello23/onda/releases/download/v1.2.3-b110/onda-v1.2.3-b110.apk",
                  "size": 2742100,
                  "digest": "sha256:$validSha256"
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdater.parseLatestRelease(
            rawJson = raw,
            installedVersionName = "1.2.2",
            installedVersionCode = 7,
        )
        assertNotNull(info)
        info!!
        assertEquals("v1.2.3-b110", info.tagName)
        assertEquals("v1.2.3-b110", info.versionLabel)
        assertEquals(110, info.remoteVersionCode)
        assertEquals("onda-v1.2.3-b110.apk", info.apkName)
        assertEquals(2742100L, info.apkSizeBytes)
        assertEquals(validSha256, info.sha256Hex)
        assertFalse(info.releaseNotes.contains("[build:110]"))
        assertTrue(info.releaseNotes.contains("Fix high memory usage"))
    }

    @Test
    fun parseLatestReleaseDetectsNewerMainBranchBuildWithSameSemVer() {
        val raw = """
            {
              "tag_name": "v1.2.3-b111",
              "draft": false,
              "body": "[build:111]\n- Stream catalog update",
              "assets": [
                {
                  "name": "onda-v1.2.3-b111.apk",
                  "browser_download_url": "https://github.com/mcello23/onda/releases/download/v1.2.3-b111/onda-v1.2.3-b111.apk",
                  "size": 2740000
                }
              ]
            }
        """.trimIndent()

        // Installed build 110 sees build 111 as newer
        assertNotNull(
            AppUpdater.parseLatestRelease(
                rawJson = raw,
                installedVersionName = "1.2.3",
                installedVersionCode = 110,
            )
        )

        // Installed build 111 sees build 111 as up to date
        assertNull(
            AppUpdater.parseLatestRelease(
                rawJson = raw,
                installedVersionName = "1.2.3",
                installedVersionCode = 111,
            )
        )
    }

    @Test
    fun parseLatestReleaseNeverDowngradesNewerInstalledVersionAndRejectsUntrustedHosts() {
        val olderRelease = """
            {
              "tag_name": "v1.2.0",
              "draft": false,
              "body": "Older release",
              "assets": [
                {
                  "name": "onda-v1.2.0.apk",
                  "browser_download_url": "https://github.com/mcello23/onda/releases/download/v1.2.0/onda-v1.2.0.apk",
                  "size": 2500000
                }
              ]
            }
        """.trimIndent()

        assertNull(
            AppUpdater.parseLatestRelease(
                rawJson = olderRelease,
                installedVersionName = "1.2.3",
                installedVersionCode = 8,
            )
        )

        val untrustedHost = """
            {
              "tag_name": "v9.9.9",
              "draft": false,
              "assets": [
                {
                  "name": "onda-v9.9.9.apk",
                  "browser_download_url": "https://evil.example.com/onda-v9.9.9.apk",
                  "size": 2500000
                }
              ]
            }
        """.trimIndent()

        assertNull(
            AppUpdater.parseLatestRelease(
                rawJson = untrustedHost,
                installedVersionName = "1.2.3",
                installedVersionCode = 8,
            )
        )
    }

    @Test
    fun urlValidatorsEnforceHttpsAndOfficialGithubOrigins() {
        assertTrue(
            AppUpdater.isTrustedGithubAssetUrl(
                "https://github.com/mcello23/onda/releases/download/v1.2.3/onda-v1.2.3.apk"
            )
        )
        assertTrue(
            AppUpdater.isTrustedGithubAssetUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/12345"
            )
        )
        // Wrong repository on github.com must be rejected
        assertFalse(
            AppUpdater.isTrustedGithubAssetUrl(
                "https://github.com/otheruser/onda/releases/download/v1.2.3/onda.apk"
            )
        )
        // Plain HTTP must be rejected
        assertFalse(
            AppUpdater.isTrustedGithubAssetUrl(
                "http://github.com/mcello23/onda/releases/download/v1.2.3/onda.apk"
            )
        )
        assertTrue(
            AppUpdater.isTrustedGithubRedirectUrl(
                URL("https://release-assets.githubusercontent.com/github-production-release-asset/abc")
            )
        )
        assertFalse(
            AppUpdater.isTrustedGithubRedirectUrl(
                URL("https://attacker.com/onda.apk")
            )
        )
    }
}
