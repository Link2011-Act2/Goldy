package jp.linkserver.goldy

import jp.linkserver.goldy.internal.compareReleaseVersions
import jp.linkserver.goldy.internal.commonReleaseChannel

/**
 * Release ordering only. Equality here MUST NOT be used to authenticate an APK versionName.
 * Comparable versions must form a transitive total order, with symmetric equality.
 * Return null for unsupported comparisons.
 * Common ordering supports semantic numeric cores with natural prerelease/revision suffix ordering.
 */
interface VersionPolicy {
    fun compare(left: String, right: String, leftPrerelease: Boolean = false, rightPrerelease: Boolean = false): Int?
    fun channel(version: String, prerelease: Boolean = false): ReleaseChannel
}

object VersionPolicies {
    /** Standard release version ordering and channel classification. GitHub prerelease flags never override tag ordering. */
    val Common: VersionPolicy = object : VersionPolicy {
        override fun compare(left: String, right: String, leftPrerelease: Boolean, rightPrerelease: Boolean): Int? =
            compareReleaseVersions(left, right)
        override fun channel(version: String, prerelease: Boolean): ReleaseChannel =
            commonReleaseChannel(version)
    }

    val Standard: VersionPolicy = Common
}
