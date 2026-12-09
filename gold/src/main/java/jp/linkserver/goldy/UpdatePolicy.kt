package jp.linkserver.goldy

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

enum class ChannelPolicy { InstalledTrack, StableOnly, AllPublished }

sealed interface ReleaseFeed {
    data class ListReleases(val perPage: Int = 100, val maxPages: Int = 5) : ReleaseFeed {
        init { require(perPage in 1..100); require(maxPages in 1..100) }
    }
}

/**
 * Immutable update policy shared across hosts.
 * Change [id] whenever custom [versions], [channels], [releaseFilter], or [apkSelection] rules change
 * so previously cached catalogs are re-evaluated safely.
 */
data class UpdatePolicy(
    val id: String = UpdatePolicies.STANDARD_ID,
    val versions: VersionPolicy = VersionPolicies.Common,
    val channels: ChannelPolicy = ChannelPolicy.InstalledTrack,
    val feed: ReleaseFeed.ListReleases = ReleaseFeed.ListReleases(),
    val releaseFilter: (GitHubRelease) -> Boolean = { true },
    val apkSelection: ApkSelectionPolicy = ApkSelectionPolicies.Single
) {
    init { require(id.isNotBlank()) }
}

object UpdatePolicies {
    internal const val STANDARD_ID = "standard-v3"

    val Standard: UpdatePolicy = UpdatePolicy(id = STANDARD_ID)
}

data class GoldyConfig(
    val repository: GitHubRepository,
    val policy: UpdatePolicy = UpdatePolicies.Standard,
    val checkInterval: Duration = 8.hours,
    val initialOptions: RuntimeOptions = RuntimeOptions(),
    val userAgent: String = "Goldy/0.1.0",
    val maxResponseBytes: Int = 2 * 1024 * 1024,
    val maxCatalogBytes: Int = 8 * 1024 * 1024
) {
    init {
        require(checkInterval.isFinite() && checkInterval.isPositive())
        require(userAgent.isNotBlank() && '\r' !in userAgent && '\n' !in userAgent)
        require(maxResponseBytes in 1..16 * 1024 * 1024)
        require(maxCatalogBytes >= maxResponseBytes && maxCatalogBytes <= 64 * 1024 * 1024)
    }

    /** Creates an [ApkDownloadConfig] sharing this config's repository, APK selection, and user agent. */
    fun toApkDownloadConfig(
        versionBinding: ApkVersionBinding = ApkVersionBindings.Published,
        maxBytes: Long = 256L * 1024 * 1024,
        maxAttempts: Int = 3
    ): ApkDownloadConfig = ApkDownloadConfig(
        repository = repository,
        selection = policy.apkSelection,
        versionBinding = versionBinding,
        maxBytes = maxBytes,
        maxAttempts = maxAttempts,
        userAgent = userAgent
    )
}

internal fun UpdatePolicy.effectiveDeveloper(installed: InstalledVersion, options: RuntimeOptions): DeveloperOptions =
    if (versions.channel(installed.name) == ReleaseChannel.IntDev) options.developer else DeveloperOptions()
