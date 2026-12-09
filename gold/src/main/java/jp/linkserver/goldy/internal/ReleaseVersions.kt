// Derived from the MIT-licensed app implementations; see META-INF/goldy/LICENSE and NOTICE.
package jp.linkserver.goldy.internal

import jp.linkserver.goldy.ReleaseChannel

private data class ReleaseVersion(val numbers: List<Long>, val suffix: List<String>)

private fun parseReleaseVersion(value: String): ReleaseVersion? {
    val match = Regex(
        """^v?(\d+(?:\.\d+)*)(?:-([0-9A-Za-z._-]+))?(?:\+[0-9A-Za-z.-]+)?$""",
        RegexOption.IGNORE_CASE
    ).matchEntire(value.trim()) ?: return null
    val parts = match.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
    val suffix = match.groupValues[2].lowercase(java.util.Locale.ROOT)
        .takeUnless { it == "release" || it == "stable" }.orEmpty()
    val tokens = suffix.replace(Regex("([a-z])(?=[0-9])"), "$1.")
        .split(Regex("[._-]")).filter { it.isNotEmpty() }
    return ReleaseVersion(parts, tokens)
}

/** Null means the release tag cannot safely be compared to the installed version. */
internal fun compareReleaseVersions(remoteTag: String, installedVersion: String): Int? {
    val remote = parseReleaseVersion(remoteTag) ?: return null
    val installed = parseReleaseVersion(installedVersion) ?: return null
    for (index in 0 until maxOf(remote.numbers.size, installed.numbers.size)) {
        val result = remote.numbers.getOrElse(index) { 0 }.compareTo(installed.numbers.getOrElse(index) { 0 })
        if (result != 0) return result
    }
    if (remote.suffix.isEmpty()) return if (installed.suffix.isEmpty()) 0 else 1
    if (installed.suffix.isEmpty()) return -1
    fun rank(suffix: List<String>) = when (suffix.first()) {
        "intdev", "internal" -> 0
        "alpha" -> 1
        "beta" -> 2
        "rc" -> 3
        else -> 1
    }
    val rankOrder = rank(remote.suffix).compareTo(rank(installed.suffix))
    if (rankOrder != 0) return rankOrder
    for (index in 0 until minOf(remote.suffix.size, installed.suffix.size)) {
        val a = remote.suffix[index]
        val b = installed.suffix[index]
        val numberA = a.toLongOrNull()
        val numberB = b.toLongOrNull()
        val result = when {
            numberA != null && numberB != null -> numberA.compareTo(numberB)
            numberA != null -> -1
            numberB != null -> 1
            else -> a.compareTo(b)
        }
        if (result != 0) return result
    }
    return remote.suffix.size.compareTo(installed.suffix.size)
}

/**
 * Channel classification for update tracks and display.
 * Ordering in [compareReleaseVersions] is unchanged.
 * Formal Release/Stable requires either no prerelease suffix or an exact "release"/"stable" suffix.
 * Contradictory compound suffixes (for example "Release-beta", "Stable-IntDev", or "RC-IntDev")
 * fail closed as [ReleaseChannel.Unknown].
 */
internal fun commonReleaseChannel(value: String): ReleaseChannel {
    val parsed = parseReleaseVersion(value) ?: return ReleaseChannel.Unknown
    val rawSuffix = value.trim().substringBefore('+').substringAfter('-', "")
    if (rawSuffix.isEmpty() || rawSuffix.equals("release", ignoreCase = true)) return ReleaseChannel.Release
    if (rawSuffix.equals("stable", ignoreCase = true)) return ReleaseChannel.Stable
    if (parsed.suffix.isEmpty()) return ReleaseChannel.Unknown

    fun channelOfToken(token: String): ReleaseChannel? = when (token) {
        "intdev", "internal" -> ReleaseChannel.IntDev
        "alpha" -> ReleaseChannel.Alpha
        "beta" -> ReleaseChannel.Beta
        "rc" -> ReleaseChannel.Rc
        else -> null
    }
    fun channelRank(channel: ReleaseChannel): Int = when (channel) {
        ReleaseChannel.IntDev -> 0
        ReleaseChannel.Alpha -> 1
        ReleaseChannel.Beta -> 2
        ReleaseChannel.Rc -> 3
        else -> 4
    }

    val primary = channelOfToken(parsed.suffix.first()) ?: return ReleaseChannel.Unknown
    val primaryRank = channelRank(primary)
    for (index in 1 until parsed.suffix.size) {
        val secondary = channelOfToken(parsed.suffix[index]) ?: continue
        if (channelRank(secondary) < primaryRank) return ReleaseChannel.Unknown
    }
    return primary
}
