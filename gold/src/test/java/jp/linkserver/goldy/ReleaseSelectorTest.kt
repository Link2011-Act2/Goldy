package jp.linkserver.goldy

import org.junit.Assert.*
import org.junit.Test

class ReleaseSelectorTest {
    private fun select(
        releases: List<GitHubRelease>,
        current: String,
        policy: UpdatePolicy = UpdatePolicies.Standard,
        developer: DeveloperOptions = DeveloperOptions(),
        complete: Boolean = true
    ): CheckOutcome = ReleaseSelector.select(
        ReleaseCatalog(releases, complete),
        InstalledVersion(current, 1),
        policy,
        RuntimeOptions(developer = developer)
    )

    @Test fun installedTrackMatrixEnforcesExactChannelAllowances() {
        val intDev = release("v2.0.0-IntDev", prerelease = true)
        val alpha = release("v2.0.0-Alpha1", prerelease = true)
        val beta = release("v2.0.0-Beta1", prerelease = true)
        val rc = release("v2.0.0-RC1", prerelease = true)
        val rel = release("v2.0.0-Release", prerelease = false)
        val stable = release("v2.0.0-Stable", prerelease = false)
        val unknown = release("v2.0.0-Preview", prerelease = true)
        val all = listOf(intDev, alpha, beta, rc, rel, stable, unknown)

        fun allowed(installed: String): Set<String> = all
            .filter { ReleaseSelector.accepts(it, installed, UpdatePolicies.Standard) }
            .map { it.tag }
            .toSet()

        assertEquals(setOf(intDev.tag, alpha.tag, beta.tag, rc.tag, rel.tag, stable.tag), allowed("1.0.0-IntDev"))
        assertEquals(setOf(intDev.tag, alpha.tag, beta.tag, rc.tag, rel.tag, stable.tag), allowed("1.0.0-Internal"))
        assertEquals(setOf(alpha.tag, beta.tag, rc.tag, rel.tag, stable.tag), allowed("1.0.0-Alpha1"))
        assertEquals(setOf(beta.tag, rc.tag, rel.tag, stable.tag), allowed("1.0.0-Beta1"))
        assertEquals(setOf(rc.tag, rel.tag, stable.tag), allowed("1.0.0-RC1"))
        assertEquals(setOf(rel.tag, stable.tag), allowed("1.0.0-Release"))
        assertEquals(setOf(rel.tag, stable.tag), allowed("1.0.0-Stable"))
        assertEquals(setOf(rel.tag, stable.tag), allowed("1.0.0-Preview"))
        assertEquals(setOf(rel.tag, stable.tag), allowed("nightly"))
    }

    @Test fun releaseBuildNeverReceivesIntDevAlphaBetaRcOrCompoundDevelopmentTags() {
        val prereleases = listOf(
            release("v9.0.0-IntDev", prerelease = true),
            release("v9.0.0-Alpha1", prerelease = true),
            release("v9.0.0-Beta2", prerelease = true),
            release("v9.0.0-RC1", prerelease = true),
            release("v9.0.0-IntDev", prerelease = false),
            release("v9.0.0-Release-beta", prerelease = false),
            release("v9.0.0-Stable-IntDev", prerelease = false),
            release("v9.0.0-Release-123", prerelease = false),
            release("v9.0.0-RC-IntDev", prerelease = false),
            release("v9.0.0-Beta-IntDev", prerelease = false)
        )
        assertEquals(CheckOutcome.NoEligibleRelease, select(prereleases, "1.0.0-Release"))
        assertEquals(CheckOutcome.NoEligibleRelease, select(prereleases, "1.0.0-Stable"))
        assertEquals(CheckOutcome.NoEligibleRelease, select(listOf(release("v9.0.0-RC-IntDev", prerelease = false)), "1.0.0-RC1"))
        assertEquals(CheckOutcome.NoEligibleRelease, select(listOf(release("v9.0.0-Beta-IntDev", prerelease = false)), "1.0.0-Beta1"))
        // IntDev_RC2 starts with IntDev and remains recognized as IntDev.
        assertEquals(
            "v2.0.0-IntDev_RC2",
            outcomeTag(select(listOf(release("v2.0.0-IntDev_RC2", prerelease = true)), "1.0.0-IntDev_RC1"))
        )
    }

    @Test fun githubPrereleaseFlagPreventsFormalReleaseClassification() {
        val prereleaseTaggedRelease = release("v2.0.0-Release", prerelease = true)
        val prereleaseUntagged = release("v2.0.0", prerelease = true)
        val prereleaseStable = release("v2.0.0-Stable", prerelease = true)
        val releases = listOf(prereleaseTaggedRelease, prereleaseUntagged, prereleaseStable)

        assertEquals(CheckOutcome.NoEligibleRelease, select(releases, "1.0.0-Release"))
        assertEquals(
            CheckOutcome.NoEligibleRelease,
            select(releases, "1.0.0-IntDev", UpdatePolicies.Standard.copy(id = "stable", channels = ChannelPolicy.StableOnly))
        )
        assertEquals(CheckOutcome.NoEligibleRelease, select(releases, "1.0.0-Beta"))
        assertEquals(CheckOutcome.NoEligibleRelease, select(releases, "1.0.0-IntDev"))
        assertEquals(
            "v2.0.0-Release",
            outcomeTag(select(listOf(prereleaseTaggedRelease), "1.0.0-Release",
                UpdatePolicies.Standard.copy(id = "all", channels = ChannelPolicy.AllPublished)))
        )
    }

    @Test fun betaPromotesToRcAndReleaseAndAlphaPromotesToBeta() {
        val catalog = listOf(
            release("v1.0.0-Alpha2", prerelease = true),
            release("v1.0.0-Beta1", prerelease = true),
            release("v1.0.0-RC1", prerelease = true),
            release("v1.0.0-Release", prerelease = false)
        )
        assertEquals("v1.0.0-Beta1", outcomeTag(select(listOf(catalog[0], catalog[1]), "1.0.0-Alpha1")))
        assertEquals("v1.0.0-RC1", outcomeTag(select(listOf(catalog[1], catalog[2]), "1.0.0-Beta1")))
        assertEquals("v1.0.0-Release", outcomeTag(select(catalog, "1.0.0-Beta1")))
        assertEquals("v1.0.0-RC1", outcomeTag(select(listOf(catalog[2]), "1.0.0-RC0")))
    }

    @Test fun candidateIncomparableWithInstalledNeverMeansUpToDate() {
        val partial = object : VersionPolicy by VersionPolicies.Common {
            override fun compare(left: String, right: String, leftPrerelease: Boolean, rightPrerelease: Boolean) =
                if (left == right) 0 else null
        }
        val candidate = release("2.0")
        assertEquals(CheckOutcome.UnsupportedVersion,
            select(listOf(candidate), "1.0", UpdatePolicy(versions = partial)))
        val assets = candidate.assets + candidate.assets.first().copy(id = 888, name = "other.apk")
        val multi = candidate.copy(assets = assets)
        assertEquals(CheckOutcome.NoCompatibleApk(multi, ApkSelectionFailure.SelectionRejected),
            select(listOf(multi), "1.0", UpdatePolicy(apkSelection = ApkSelectionPolicy { null })))
    }

    @Test fun highestVersionWinsOverPublicationDateEvenInPreviewMode() {
        val releases = listOf(
            release("v9.0.0-Release", published = 100),
            release("v0.5.0-Release", published = 999)
        )
        assertEquals("v9.0.0-Release", outcomeTag(select(releases, "1.0.0-Release")))
        assertEquals(
            "v9.0.0-Release",
            outcomeTag(select(releases, "10.0.0-IntDev", developer = DeveloperOptions(ignoreVersionComparison = true)))
        )
    }

    @Test fun equalVersionsBreakTiesByPublishedAtThenReleaseId() {
        val older = release("v2.0.0-Release", published = 100, id = 99)
        val newer = release("v2.0.0-Stable", published = 200, id = 10)
        assertEquals(newer.tag, outcomeTag(select(listOf(older, newer), "1.0.0-Release")))

        val lowerId = release("v2.0.0-Release", published = 200, id = 10)
        val higherId = release("v2.0.0", published = 200, id = 50)
        assertEquals(higherId.tag, outcomeTag(select(listOf(lowerId, higherId), "1.0.0-Release")))
    }

    @Test fun incomparableAndUnknownVersionsNeverBecomeLatestEvenInPreviewOrAllPublished() {
        val allPublished = UpdatePolicies.Standard.copy(id = "all", channels = ChannelPolicy.AllPublished)
        val releases = listOf(
            release("nightly", published = 9999),
            release("v1.0.0-Release", published = 100)
        )
        assertEquals("v1.0.0-Release", outcomeTag(select(releases, "2.0.0-IntDev", allPublished, DeveloperOptions(ignoreVersionComparison = true))))
        assertEquals(CheckOutcome.NoEligibleRelease, select(listOf(release("nightly")), "1.0.0-IntDev", allPublished, DeveloperOptions(ignoreVersionComparison = true)))
        assertEquals(CheckOutcome.NoEligibleRelease, select(listOf(release("v2.0.0-Preview")), "1.0.0-IntDev"))
        assertEquals(CheckOutcome.UnsupportedVersion, select(listOf(release("v2.0.0-Release")), "development"))
    }

    @Test fun intermediateReleasesAreDescendingDeduplicatedFilteredAndAbsentOnOlderPreview() {
        val filterPolicy = UpdatePolicies.Standard.copy(
            id = "filtered",
            releaseFilter = { !it.tag.startsWith("ai-runtime-", true) }
        )
        val releases = listOf(
            release("ai-runtime-999.0.0", published = 9999),
            release("v1.1.0-Release", published = 100, id = 1),
            release("v1.2.0-Stable", published = 150, id = 2),
            release("v1.2.0-Release", published = 250, id = 3),
            release("v1.3.0-Release", published = 300, id = 4),
            release("v1.3.0", published = 100, id = 5)
        )
        val outcome = select(releases, "1.0.0-Release", filterPolicy) as CheckOutcome.Available
        assertEquals("v1.3.0-Release", outcome.update.release.tag)
        // Equivalent v1.2.0-Stable / v1.2.0-Release deduplicated to the newer publishedAt (v1.2.0-Release);
        // v1.3.0 equivalent to selected v1.3.0-Release is excluded; ai-runtime excluded by filter.
        assertEquals(listOf("v1.2.0-Release", "v1.1.0-Release"), outcome.update.intermediateReleases.map { it.tag })

        // Preview selecting an older/equal version must not fabricate intermediate history.
        val olderPreview = select(
            listOf(release("v1.0.0-Release", published = 100), release("v1.5.0-Release", published = 200)),
            "2.0.0-IntDev",
            developer = DeveloperOptions(ignoreVersionComparison = true)
        ) as CheckOutcome.Available
        assertEquals("v1.5.0-Release", olderPreview.update.release.tag)
        assertTrue(olderPreview.update.intermediateReleases.isEmpty())
    }

    @Test fun apkSelectionDistinguishesMissingAssetNoMatchingAssetAndAmbiguousAssets() {
        val noApk = release("v2.0.0-Release", assets = emptyList())
        assertEquals(CheckOutcome.NoCompatibleApk(noApk, ApkSelectionFailure.NoApkAsset), select(listOf(noApk), "1.0.0-Release"))

        val singleApk = release("v2.0.0-Release", assets = listOf(apkAsset("v2.0.0-Release", "only.apk")))
        assertEquals("v2.0.0-Release", outcomeTag(select(listOf(singleApk), "1.0.0-Release")))

        // Strict matching policy with a single non-matching APK reports NoMatchingApk, not AmbiguousApkAssets.
        val strictArm64 = UpdatePolicy(id = "strict-arm64", apkSelection = ApkSelectionPolicies.matching { it.name == "arm64.apk" })
        assertEquals(
            CheckOutcome.NoCompatibleApk(singleApk, ApkSelectionFailure.NoMatchingApk),
            select(listOf(singleApk), "1.0.0-Release", strictArm64)
        )

        // Custom lambda rejecting a single APK also leaves its reason unspecified.
        val customReject = UpdatePolicy(id = "custom-reject", apkSelection = ApkSelectionPolicy { null })
        assertEquals(
            CheckOutcome.NoCompatibleApk(singleApk, ApkSelectionFailure.SelectionRejected),
            select(listOf(singleApk), "1.0.0-Release", customReject)
        )

        val multiApk = release(
            "v2.0.0-Release",
            assets = listOf(apkAsset("v2.0.0-Release", "app-arm64.apk", 1), apkAsset("v2.0.0-Release", "app-x86.apk", 2))
        )
        assertEquals(CheckOutcome.NoCompatibleApk(multiApk, ApkSelectionFailure.AmbiguousApkAssets), select(listOf(multiApk), "1.0.0-Release"))

        // Explicit host selector disambiguates multiple APKs.
        val hostPolicy = UpdatePolicy(
            id = "arm64",
            apkSelection = ApkSelectionPolicies.singleOrMatching { it.name.contains("arm64") }
        )
        assertEquals("v2.0.0-Release", outcomeTag(select(listOf(multiApk), "1.0.0-Release", hostPolicy)))

        // Multiple APKs where 0 match host predicate reports NoMatchingApk.
        val multiNonMatching = release(
            "v2.0.0-Release",
            assets = listOf(apkAsset("v2.0.0-Release", "app-x86.apk", 1), apkAsset("v2.0.0-Release", "app-x86_64.apk", 2))
        )
        assertEquals(
            CheckOutcome.NoCompatibleApk(multiNonMatching, ApkSelectionFailure.NoMatchingApk),
            select(listOf(multiNonMatching), "1.0.0-Release", hostPolicy)
        )

        // Still fails closed as AmbiguousApkAssets when host selector matches multiple APKs.
        val stillAmbiguous = release(
            "v2.0.0-Release",
            assets = listOf(apkAsset("v2.0.0-Release", "app-arm64-a.apk", 1), apkAsset("v2.0.0-Release", "app-arm64-b.apk", 2))
        )
        assertEquals(
            CheckOutcome.NoCompatibleApk(stillAmbiguous, ApkSelectionFailure.AmbiguousApkAssets),
            select(listOf(stillAmbiguous), "1.0.0-Release", hostPolicy)
        )

        // If a higher release has no APK, an older installable newer release can still be selected.
        val installable = release("v1.5.0-Release", assets = listOf(apkAsset("v1.5.0-Release", "app.apk")))
        assertEquals("v1.5.0-Release", outcomeTag(select(listOf(noApk, installable), "1.0.0-Release")))

        // Equal/older release without APK is genuinely UpToDate, not NoCompatibleApk.
        assertEquals(CheckOutcome.UpToDate, select(listOf(release("v1.0.0-Release", assets = emptyList())), "1.0.0-Release"))
    }

    @Test fun customPartialOrderVersionPolicyFailsClosedOnIncomparableCandidatesAndIntermediates() {
        val partialCandidates = object : VersionPolicy {
            override fun compare(left: String, right: String, leftPrerelease: Boolean, rightPrerelease: Boolean): Int? = when {
                left == right -> 0
                right == "base" -> 1
                left == "base" -> -1
                else -> null
            }
            override fun channel(version: String, prerelease: Boolean) = ReleaseChannel.Release
        }
        val outcome = select(
            listOf(release("x", id = 1), release("y", id = 2)),
            "base",
            UpdatePolicy(id = "partial", versions = partialCandidates)
        )
        assertEquals(CheckOutcome.UnsupportedVersion, outcome)

        val partialIntermediates = object : VersionPolicy {
            override fun compare(left: String, right: String, leftPrerelease: Boolean, rightPrerelease: Boolean): Int? = when {
                left == right -> 0
                left == "top" -> 1
                right == "top" -> -1
                left == "base" -> -1
                right == "base" -> 1
                else -> null
            }
            override fun channel(version: String, prerelease: Boolean) = ReleaseChannel.Release
        }
        val intermediateOutcome = select(
            listOf(release("top", id = 3), release("midA", id = 1), release("midB", id = 2)),
            "base",
            UpdatePolicy(id = "partial-mid", versions = partialIntermediates)
        )
        assertEquals(CheckOutcome.UnsupportedVersion, intermediateOutcome)
    }

    @Test fun intermediateHistoryDeduplicationScalesNearLinearlyNotQuadratically() {
        var compareCalls = 0
        val countingPolicy = object : VersionPolicy by VersionPolicies.Common {
            override fun compare(left: String, right: String, leftPrerelease: Boolean, rightPrerelease: Boolean): Int? {
                compareCalls++
                return VersionPolicies.Common.compare(left, right, leftPrerelease, rightPrerelease)
            }
        }
        val releases = (1..500).map { i -> release("v$i.0.0-Release", id = i.toLong()) }
        val result = select(releases, "0.0.0-Release", UpdatePolicy(id = "perf", versions = countingPolicy)) as CheckOutcome.Available
        assertEquals("v500.0.0-Release", result.update.release.tag)
        assertEquals(499, result.update.intermediateReleases.size)
        // O(n log n) is ~7,000 calls; O(n^2) was ~130,000 calls.
        assertTrue("Expected near-linear comparisons, got $compareCalls", compareCalls < 20_000)
    }

    @Test fun hostReleaseFilterExcludesNonAppReleasesEverywhere() {
        val policy = UpdatePolicy(
            id = "scheduler-filter",
            releaseFilter = { !it.tag.startsWith("ai-runtime-", true) },
            apkSelection = ApkSelectionPolicies.singleOrMatching { it.name.startsWith("nittcsc_", true) }
        )
        val runtime = release("AI-RUNTIME-999.0.0", published = 9999)
        assertEquals(
            CheckOutcome.NoEligibleRelease,
            select(listOf(runtime), "1.0.0-IntDev", policy, DeveloperOptions(ignoreVersionComparison = true, currentVersionOverride = "0"))
        )
    }

    @Test fun nonIntDevCannotUseDeveloperOverrides() {
        for (installed in listOf("2.0", "2.0-Release", "2.0-Stable", "2.0-Alpha1", "2.0-Beta", "2.0-RC1", "2.0-Preview")) {
            assertEquals(
                CheckOutcome.UpToDate,
                select(
                    listOf(release("v1.0-Release")),
                    installed,
                    developer = DeveloperOptions(
                        ignoreVersionComparison = true,
                        ignoreCheckInterval = true,
                        currentVersionOverride = "0.0-IntDev",
                        ignoreIgnoredVersions = true
                    )
                )
            )
        }
    }

    @Test fun incompleteCatalogIsNeverReportedAsCompleteOrUpToDate() {
        assertTrue(select(emptyList(), "1.0", complete = false) is CheckOutcome.Incomplete)
        assertEquals(CheckOutcome.NoPublishedReleases, select(emptyList(), "1.0"))
        val incomplete = select(listOf(release("v2.0-Release")), "1.0-Release", complete = false) as CheckOutcome.Incomplete
        assertEquals("v2.0-Release", incomplete.update?.release?.tag)
        assertFalse(incomplete.update!!.catalogComplete)
    }
}
