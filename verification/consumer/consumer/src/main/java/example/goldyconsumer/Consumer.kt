package example.goldyconsumer

import android.content.Context
import jp.linkserver.goldy.*
import kotlinx.coroutines.flow.StateFlow

/** Compiled against the published AAR, not a project dependency or included source. */
class Consumer(context: Context) {
    private val customPolicy = UpdatePolicy(
        id = "consumer-filtered-v1",
        releaseFilter = { !it.tag.startsWith("runtime-", ignoreCase = true) },
        apkSelection = ApkSelectionPolicies.singleOrMatching { it.name.startsWith("app_", ignoreCase = true) }
    )
    val standard = Goldy.create(context, GoldyConfig(GitHubRepository("example", "app")))
    val filtered = Goldy.create(context, GoldyConfig(GitHubRepository("example", "filtered"), customPolicy))
    val manualOnly = Goldy.create(
        context,
        GoldyConfig(
            GitHubRepository("example", "manual"),
            initialOptions = RuntimeOptions(automaticChecksEnabled = false)
        )
    )
    val state: StateFlow<GoldyState> = standard.state
    val commonComparison = VersionPolicies.Common.compare("1.0-IntDev_rev2", "1.0-IntDev_rev10")

    suspend fun checkManually(): CheckOutcome = standard.check(CheckTrigger.Manual)
    suspend fun ignore(tag: String) = standard.ignoreVersion(tag)
    suspend fun showBanner() = standard.showBanner()
}

// Download policy compilation against only the published AAR.
fun apkDownloader(context: android.content.Context, repository: jp.linkserver.goldy.GitHubRepository) =
    jp.linkserver.goldy.ApkDownloader.create(
        context,
        jp.linkserver.goldy.GoldyConfig(repository).toApkDownloadConfig()
    )

fun installer(context: android.content.Context): jp.linkserver.goldy.ApkInstaller = jp.linkserver.goldy.ApkInstaller.create(context)
