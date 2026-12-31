package fr.kdns.weiyun.dormmonitor

import org.junit.Assert.*
import org.junit.Test

class AppUpdatesTest {
    @Test fun checksumManifestChoosesTheExactApkEvenIfAnOlderAssetAppearsFirst() {
        val files = listOf("dian-old.apk", "update.json", "dian-1.0.1.apk", "visual-verification.apk")
        assertEquals("dian-1.0.1.apk", releaseApkName(files, "dian-1.0.1.apk"))
        assertNull(releaseApkName(files, "missing.apk"))
        assertNull(releaseApkName(files, "update.json"))
    }

    @Test fun legacyReleasesPreferTheAppAndAvoidAmbiguousFallbacks() {
        assertEquals("dian-1.0.1.apk", releaseApkName(listOf("tests.apk", "dian-1.0.1.apk"), null))
        assertEquals("release.APK", releaseApkName(listOf("README", "release.APK"), ""))
        assertNull(releaseApkName(listOf("a.apk", "b.apk"), null))
        assertNull(releaseApkName(emptyList(), ""))
    }

    @Test fun progressNeverClaimsSuccessUntilTheFileHasBeenChecked() {
        assertEquals(0, downloadPercent(12, -1))
        assertEquals(0, downloadPercent(12, 0))
        assertEquals(46, downloadPercent(93, 200))
        assertEquals(99, downloadPercent(200, 200))
        assertEquals(99, downloadPercent(201, 200))
    }

    @Test fun blockingUpdateOperationsAreMutuallyExclusive() {
        assertFalse(UpdateState().busy)
        assertTrue(UpdateState(checking = true).busy)
        assertTrue(UpdateState(downloading = true).busy)
        assertTrue(UpdateState(verifying = true).busy)
        assertFalse(UpdateState(downloadedFile = "update.apk").busy)
    }

    @Test fun comparesStableVersionsNumerically() {
        assertTrue(compareAppVersions("v2.10.0", "2.2.1")!! > 0)
        assertTrue(compareAppVersions("2.2.0", "2.2.1")!! < 0)
        assertEquals(0, compareAppVersions("v2.2.1+build.5", "2.2.1.0"))
        assertTrue(compareAppVersions("3.0", "2.99.99")!! > 0)
    }

    @Test fun rejectsPrereleaseAndInvalidVersionTags() {
        listOf("latest", "v2.3.0-beta.1", "2.2.1-rc1", "2.2.x", "99999999999999.0").forEach {
            assertNull(compareAppVersions(it, "2.2.1"))
        }
    }

    @Test fun restrictsUpdateLinksToThisRepository() {
        val root = "https://github.com/$UPDATE_REPOSITORY/releases/"
        assertTrue(releaseUrlAllowed(root + "download/v2.3.0/dian-2.3.0.apk", true))
        assertTrue(releaseUrlAllowed(root + "tag/v2.3.0", false))
        listOf(
            "http://github.com/$UPDATE_REPOSITORY/releases/download/v3/app.apk",
            "https://github.com.evil.test/$UPDATE_REPOSITORY/releases/download/v3/app.apk",
            "https://github.com/other/repository/releases/download/v3/app.apk",
            "https://github.com/Hanyu-lianjiang/dianshi-android/releases/download/v3/app.apk",
            root + "download/v3/file.exe", root + "download/../outside.apk",
            root + "download/v3/%2e%2e/outside.apk", "https://github.com@evil.test/$UPDATE_REPOSITORY/releases/download/v3/app.apk"
        ).forEach { assertFalse(it, releaseUrlAllowed(it, true)) }
    }

    @Test fun internalBuildCodeDetectsSameMarketingVersionUpdate() {
        assertTrue(releaseIsNewer(AppRelease("1.0.1", "", null, versionCode = 15), "1.0.1", 14))
        assertFalse(releaseIsNewer(AppRelease("1.0.1", "", null, versionCode = 14), "1.0.1", 14))
        assertTrue(releaseIsNewer(AppRelease("1.0.2", "", null), "1.0.1", 15))
    }

    @Test fun stableReleaseWithANewVersionNameUpgradesBothPreviousBuildsOnlyOnce() {
        val release = AppRelease("v1.0.2.20", "", null, versionCode = 20)
        assertTrue(releaseTagMatchesBuild(release.version, "1.0.2", 20))
        assertFalse(releaseTagMatchesBuild(release.version, "1.0.1", 20))
        assertTrue(releaseIsNewer(release, "1.0.1", 18))
        assertTrue(releaseIsNewer(release, "1.0.1", 19))
        assertFalse(releaseIsNewer(release, "1.0.2", 20))
    }

    @Test fun onlyAcceptsReleaseMetadataFromThisRepository() {
        assertTrue(releaseMetadataUrlAllowed("https://github.com/$UPDATE_REPOSITORY/releases/download/v1.0.1/update.json"))
        assertFalse(releaseMetadataUrlAllowed("https://github.com/other/repo/releases/download/v1.0.1/update.json"))
        assertFalse(releaseMetadataUrlAllowed("https://github.com/$UPDATE_REPOSITORY/releases/download/v1.0.1/other.json"))
    }

    @Test fun acceptsBuildRevisionTagsWithoutChangingAppVersionName() {
        assertTrue(releaseTagMatchesBuild("v1.0.1.15", "1.0.1", 15))
        assertTrue(releaseTagMatchesBuild("1.0.1", "1.0.1", 15))
        assertFalse(releaseTagMatchesBuild("v1.0.2", "1.0.1", 15))
        assertFalse(releaseTagMatchesBuild("v1.0.1.14", "1.0.1", 15))
    }
}
