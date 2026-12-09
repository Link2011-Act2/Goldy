package example.goldyconsumer

import jp.linkserver.goldy.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ConsumerTest {
    @Test fun standardPolicyUsesCommonOrderingAndPaginatedListReleases() {
        val policy = UpdatePolicies.Standard
        assertSame(VersionPolicies.Common, policy.versions)
        assertEquals(ChannelPolicy.InstalledTrack, policy.channels)
        assertEquals(ReleaseFeed.ListReleases(), policy.feed)
        assertTrue(policy.versions.compare("1.0-Beta10", "1.0-Beta2")!! > 0)
    }

    @Test fun releaseMetadataAndSelectionWorkOutsideTheProducerBuild() {
        val repo = GitHubRepository("owner", "app")
        val releases = GitHubReleaseParser.parse(
            repo,
            """[{"id":1,"tag_name":"v2.0","html_url":"https://github.com/owner/app/releases/tag/v2.0","body":null,"assets":[{"id":10,"name":"app.apk","browser_download_url":"https://github.com/owner/app/releases/download/v2.0/app.apk","size":123}]}]"""
        )
        val outcome = ReleaseSelector.select(
            ReleaseCatalog(releases),
            InstalledVersion("1.0-Release", 1),
            UpdatePolicies.Standard
        )
        assertEquals("v2.0", (outcome as CheckOutcome.Available).update.release.tag)
    }

    @Test fun storeAndCoroutinesAreAvailableTransitively() = runBlocking {
        val store: UpdateStateStore = InMemoryUpdateStateStore()
        store.write(StoredUpdateState(ignoredTags = setOf("v2.0")))
        assertEquals(setOf("v2.0"), store.read().ignoredTags)
    }

    @Test fun apkIdentityVerificationIsUsableFromPublishedGold() {
        val signers = ApkSigners(setOf("a".repeat(64)), false)
        val apk = ApkMetadata("example.app", "1.1.0-Release", 4, signers)
        val release = GitHubRelease(1, "v1.1.0-Release", url = "https://github.com/owner/app/releases/tag/v1.1.0-Release")
        assertEquals(apk, ApkVerifier.verify(apk.copy(versionCode = 3), apk, release))
        assertFalse(ApkVersionBindings.Published.matches(release, apk.copy(versionName = "1.1.0-Stable")))
        val config = GoldyConfig(GitHubRepository("owner", "app")).toApkDownloadConfig()
        assertEquals(3, config.maxAttempts)
        assertSame(ApkVersionBindings.Published, config.versionBinding)
    }
}
