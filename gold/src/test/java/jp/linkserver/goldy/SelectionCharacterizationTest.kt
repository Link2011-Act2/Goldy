package jp.linkserver.goldy

import org.junit.Assert.*
import org.junit.Test

/**
 * Exhaustively verifies ReleaseSelector against an independent specification oracle
 * across catalogs, tracks, preview modes, and APK availability so candidate disappearance
 * or outcome misclassification cannot slip through.
 */
class SelectionCharacterizationTest {
    private val catalogs = listOf(
        listOf("v1.0-Stable", "v1.0-Release", "v0.9", "v1.1-Beta2", "v1.1-RC1", "v1.2-IntDev"),
        listOf("v1.0-Beta2", "v1.0-Beta10", "v1.0-IntDev_rev2", "v1.0-IntDev_rev10"),
        listOf("nightly", "v9.0", "v0.5", "v1.0+build.1", "v1.0+build.2", "v1.0-Preview", "v2.0-Release-beta"),
        listOf("scheduler_120-Release", "nittc_1.3.0-Beta", "glyphbarty_210-Release"),
        emptyList()
    )
    private val installed = listOf(
        "0.0", "0.5-Release", "0.5-Alpha1", "0.5-Beta", "0.5-RC1",
        "0.5-IntDev", "1.0-IntDev", "1.0-Release", "2.0-Release", "invalid-tag"
    )

    private fun oracleAccepts(release: GitHubRelease, installedName: String): Boolean {
        val relChannel = VersionPolicies.Common.channel(release.tag, release.prerelease)
        val formal = !release.prerelease && (relChannel == ReleaseChannel.Release || relChannel == ReleaseChannel.Stable)
        return when (VersionPolicies.Common.channel(installedName)) {
            ReleaseChannel.IntDev -> relChannel in setOf(ReleaseChannel.IntDev, ReleaseChannel.Alpha, ReleaseChannel.Beta, ReleaseChannel.Rc) || formal
            ReleaseChannel.Alpha -> relChannel in setOf(ReleaseChannel.Alpha, ReleaseChannel.Beta, ReleaseChannel.Rc) || formal
            ReleaseChannel.Beta -> relChannel in setOf(ReleaseChannel.Beta, ReleaseChannel.Rc) || formal
            ReleaseChannel.Rc -> relChannel == ReleaseChannel.Rc || formal
            else -> formal
        }
    }

    private fun oracleSelect(releases: List<GitHubRelease>, current: String, preview: Boolean): CheckOutcome {
        if (releases.isEmpty()) return CheckOutcome.NoPublishedReleases
        val effectivePreview = preview && VersionPolicies.Common.channel(current) == ReleaseChannel.IntDev
        val currentComparable = VersionPolicies.Common.compare(current, current) != null
        if (!effectivePreview && !currentComparable) return CheckOutcome.UnsupportedVersion
        val eligible = releases.filter {
            oracleAccepts(it, current) && VersionPolicies.Common.compare(it.tag, it.tag) != null
        }
        val matched = eligible.filter {
            effectivePreview || (VersionPolicies.Common.compare(it.tag, current) ?: -1) > 0
        }
        val order = Comparator<GitHubRelease> { a, b ->
            VersionPolicies.Common.compare(a.tag, b.tag)!!.takeIf { it != 0 }
                ?: compareValues(a.publishedAt, b.publishedAt).takeIf { it != 0 }
                ?: a.id.compareTo(b.id)
        }
        val installable = matched.filter { it.assets.filter { a -> a.id > 0 && a.name.endsWith(".apk", true) }.size == 1 }
        val best = installable.maxWithOrNull(order)
        if (best != null) {
            val notes = if (!currentComparable || VersionPolicies.Common.compare(best.tag, current)!! <= 0) {
                emptyList()
            } else {
                val sorted = eligible.filter {
                    VersionPolicies.Common.compare(it.tag, current)!! > 0 &&
                        VersionPolicies.Common.compare(it.tag, best.tag)!! < 0
                }.sortedWith { a, b -> order.compare(b, a) }
                val deduped = mutableListOf<GitHubRelease>()
                for (item in sorted) {
                    if (deduped.isEmpty() || VersionPolicies.Common.compare(deduped.last().tag, item.tag)!! != 0) {
                        deduped += item
                    }
                }
                deduped
            }
            return CheckOutcome.Available(UpdateCandidate(best, notes, true))
        }
        val highestUnselectable = matched.maxWithOrNull(order)
        if (highestUnselectable != null) {
            val reason = if (highestUnselectable.assets.none { it.name.endsWith(".apk", true) }) {
                ApkSelectionFailure.NoApkAsset
            } else ApkSelectionFailure.AmbiguousApkAssets
            return CheckOutcome.NoCompatibleApk(highestUnselectable, reason)
        }
        return if (eligible.isEmpty()) CheckOutcome.NoEligibleRelease else CheckOutcome.UpToDate
    }

    @Test fun unifiedSelectorMatchesSpecificationOracleAcrossAllOutcomesAndApkModes() {
        val policy = UpdatePolicies.Standard
        var availableCount = 0
        var upToDateCount = 0
        var noEligibleCount = 0
        var noPublishedCount = 0
        var noApkCount = 0
        var unsupportedCount = 0

        for (tags in catalogs) for (withApk in listOf(true, false)) for (current in installed) for (preview in listOf(false, true)) {
            val releases = tags.mapIndexed { index, tag ->
                release(
                    tag = tag,
                    prerelease = "Beta" in tag || "IntDev" in tag || "RC" in tag || "Alpha" in tag,
                    published = (index * 100).toLong(),
                    assets = if (withApk) listOf(apkAsset(tag)) else emptyList(),
                    id = index.toLong() + 1
                )
            }
            val expected = oracleSelect(releases, current, preview)
            val actual = ReleaseSelector.select(
                ReleaseCatalog(releases),
                InstalledVersion(current, 1),
                policy,
                RuntimeOptions(developer = DeveloperOptions(ignoreVersionComparison = preview))
            )
            assertEquals("$tags apk=$withApk from=$current preview=$preview", expected, actual)
            when (actual) {
                is CheckOutcome.Available -> availableCount++
                CheckOutcome.UpToDate -> upToDateCount++
                CheckOutcome.NoEligibleRelease -> noEligibleCount++
                CheckOutcome.NoPublishedReleases -> noPublishedCount++
                is CheckOutcome.NoCompatibleApk -> noApkCount++
                CheckOutcome.UnsupportedVersion -> unsupportedCount++
                else -> fail("Unexpected outcome: $actual")
            }
        }
        assertTrue("available=$availableCount", availableCount > 0)
        assertTrue("upToDate=$upToDateCount", upToDateCount > 0)
        assertTrue("noEligible=$noEligibleCount", noEligibleCount > 0)
        assertTrue("noPublished=$noPublishedCount", noPublishedCount > 0)
        assertTrue("noApk=$noApkCount", noApkCount > 0)
        assertTrue("unsupported=$unsupportedCount", unsupportedCount > 0)
    }
}
