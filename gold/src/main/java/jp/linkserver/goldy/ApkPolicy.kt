package jp.linkserver.goldy

/** Selection never grants trust: the selected member is still fully verified. */
fun interface ApkSelectionPolicy {
    fun select(release: GitHubRelease): GitHubAsset?
}

internal interface DiagnosingApkSelectionPolicy : ApkSelectionPolicy {
    fun diagnose(release: GitHubRelease): ApkSelectionFailure
}

object ApkSelectionPolicies {
    /** Selects the sole `.apk` asset automatically; returns null when zero or multiple APKs exist. */
    val Single: ApkSelectionPolicy = object : DiagnosingApkSelectionPolicy {
        override fun select(release: GitHubRelease): GitHubAsset? =
            apkAssets(release).singleOrNull()

        override fun diagnose(release: GitHubRelease): ApkSelectionFailure =
            if (validApkAssets(release).isEmpty()) ApkSelectionFailure.NoApkAsset
            else ApkSelectionFailure.AmbiguousApkAssets
    }

    /**
     * Selects the sole `.apk` asset automatically; when multiple APKs exist, selects the unique
     * `.apk` matching [predicate], or returns null if zero or multiple APKs match.
     */
    fun singleOrMatching(predicate: (GitHubAsset) -> Boolean): ApkSelectionPolicy = object : DiagnosingApkSelectionPolicy {
        override fun select(release: GitHubRelease): GitHubAsset? {
            val apks = apkAssets(release)
            return apks.singleOrNull() ?: apks.filter(predicate).singleOrNull()
        }

        override fun diagnose(release: GitHubRelease): ApkSelectionFailure {
            val apks = validApkAssets(release)
            if (apks.isEmpty()) return ApkSelectionFailure.NoApkAsset
            val matched = apks.filter(predicate)
            return if (matched.isEmpty()) ApkSelectionFailure.NoMatchingApk
            else ApkSelectionFailure.AmbiguousApkAssets
        }
    }

    /** Selects the unique `.apk` asset matching [predicate], even when only one APK exists. */
    fun matching(predicate: (GitHubAsset) -> Boolean): ApkSelectionPolicy = object : DiagnosingApkSelectionPolicy {
        override fun select(release: GitHubRelease): GitHubAsset? =
            apkAssets(release).filter(predicate).singleOrNull()

        override fun diagnose(release: GitHubRelease): ApkSelectionFailure {
            val apks = validApkAssets(release)
            if (apks.isEmpty()) return ApkSelectionFailure.NoApkAsset
            val matched = apks.filter(predicate)
            return if (matched.isEmpty()) ApkSelectionFailure.NoMatchingApk
            else ApkSelectionFailure.AmbiguousApkAssets
        }
    }
}

private fun apkAssets(release: GitHubRelease): List<GitHubAsset> =
    release.assets.filter { it.name.endsWith(".apk", true) }

private fun validApkAssets(release: GitHubRelease): List<GitHubAsset> =
    release.assets.filter { it.id > 0 && it.name.endsWith(".apk", true) }

internal fun ApkSelectionPolicy.selectValid(release: GitHubRelease): GitHubAsset? {
    val asset = select(release) ?: return null
    return asset.takeIf { it in release.assets && it.id > 0 && it.name.endsWith(".apk", true) }
}

internal fun ApkSelectionPolicy.diagnose(release: GitHubRelease): ApkSelectionFailure {
    if (this is DiagnosingApkSelectionPolicy) return diagnose(release)
    return if (validApkAssets(release).isEmpty()) ApkSelectionFailure.NoApkAsset
    else ApkSelectionFailure.SelectionRejected
}

/** Identity, independent of the ordering-only VersionPolicy. Unknown mappings must return false. */
fun interface ApkVersionBinding {
    fun matches(release: GitHubRelease, apk: ApkMetadata): Boolean
}

object ApkVersionBindings {
    val Exact = ApkVersionBinding { release, apk -> release.tag == apk.versionName }
    /** Standard binding: remove only one lowercase `v` immediately before a numeric version. All other bytes are identity. */
    val Published = ApkVersionBinding { release, apk ->
        val tag = release.tag
        val name = if (tag.startsWith('v') && tag.getOrNull(1) in '0'..'9') tag.substring(1) else tag
        // No whitespace, path components, empty segments, repeated v, or inferred channel aliases.
        name.matches(Regex("V?[0-9]+(?:\\.[0-9]+)*(?:[-_+][A-Za-z0-9]+(?:[._+-][A-Za-z0-9]+)*)?")) &&
            name.length <= 512 && name == apk.versionName
    }
}

/** SHA-256 of each current signing certificate. History intersection is deliberately insufficient. */
data class ApkSigners(val currentSha256: Set<String>, val multiple: Boolean) {
    // Deliberately outside the primary constructor: retain constructor/copy/component JVM ABI.
    // A copy or caller-created value carries no cryptographic rotation authority.
    internal var authenticatedHistory: AuthenticatedSigningHistory? = null
    /** Oldest to current, only when established by Android or verified APK signatures. */
    val certificateHistorySha256: List<String> get() = authenticatedHistory?.certificates?.toList().orEmpty()
}
data class ApkMetadata(val packageName: String, val versionName: String, val versionCode: Long, val signers: ApkSigners)

/** Implementations must authenticate the archive's signatures, not merely extract certificate bytes. */
interface ApkInspector {
    fun installed(): ApkMetadata
    fun inspect(file: java.io.File): ApkMetadata?
}

enum class ApkFailure {
    NoAsset, InvalidUrl, RedirectLimit, Http, Network, TooLarge, SizeMismatch, DigestMismatch,
    InvalidDigest, InvalidApk, PackageMismatch, SignerMismatch, VersionCodeTooLow, VersionMismatch, Storage
}
class ApkException(val reason: ApkFailure, val status: Int? = null, cause: Throwable? = null) :
    Exception(reason.name + (status?.let { " (HTTP $it)" } ?: ""), cause)

/** Fail-closed checks shared by Android production code and JVM tests. */
object ApkVerifier {
    fun verify(installed: ApkMetadata, archive: ApkMetadata?, release: GitHubRelease,
               binding: ApkVersionBinding = ApkVersionBindings.Published): ApkMetadata {
        val apk = verifyInstalled(installed, archive)
        if (apk.versionName.isBlank() || !binding.matches(release, apk)) throw ApkException(ApkFailure.VersionMismatch)
        return apk
    }

    internal fun verifyInstalled(installed: ApkMetadata, archive: ApkMetadata?): ApkMetadata {
        val apk = archive ?: throw ApkException(ApkFailure.InvalidApk)
        if (apk.packageName != installed.packageName || apk.packageName.isBlank()) throw ApkException(ApkFailure.PackageMismatch)
        fun valid(s: ApkSigners): Boolean = s.currentSha256.isNotEmpty() &&
            s.currentSha256.all { it.matches(Regex("[0-9a-f]{64}")) } &&
            s.multiple == (s.currentSha256.size > 1)
        if (!valid(apk.signers) || !valid(installed.signers) || !acceptsSigningUpdate(installed.signers, apk.signers))
            throw ApkException(ApkFailure.SignerMismatch)
        if (installed.versionCode < 0 || apk.versionCode < installed.versionCode) throw ApkException(ApkFailure.VersionCodeTooLow)
        return apk
    }
}
