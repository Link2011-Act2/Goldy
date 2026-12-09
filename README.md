# Project Goldy

Goldy is a general-purpose Android library for in-app updates backed by GitHub Releases.
**`gold`** is the Core module (metadata, release selection, resumable APK download, signature/identity verification, and safe installer handoff); **`elief`** is the optional Jetpack Compose UI module. Both require Android API 26 or newer. Gold has no Compose or Markdown dependency, and Elief inherits the host's Material 3 theme and typography.

## Quick Start

For a standard Android app publishing one APK per GitHub Release, only the repository is required:

```kotlin
val config = GoldyConfig(
    repository = GitHubRepository("owner", "repo")
)
val goldy = Goldy.create(context, config)
val downloader = ApkDownloader.create(context, config.toApkDownloadConfig())
val installer = ApkInstaller.create(context)

// In your ViewModel / lifecycle scope:
goldy.restoreCachedState()
val outcome = goldy.check(CheckTrigger.Automatic) // or CheckTrigger.Manual
```

Gold does not start background workers, services, or automatic network requests on its own. The host owns coroutine scopes, navigation, notification preferences, and Activity launching.

## Unified Update Policy

By default, `GoldyConfig` uses `UpdatePolicies.Standard`:

- **Release feed**: Paginated GitHub Releases list API (`ReleaseFeed.ListReleases(perPage = 100, maxPages = 5)`) with ETag caching, strict same-repository HTTPS URL validation (including GitHub's canonical `/repositories/<id>/releases` pagination `Link` URLs with repository-ID pinning across pages), and bounded response/catalog sizes. Drafts and blank `tag_name` entries are ignored. Incomplete paginated catalogs are reported as `CheckOutcome.Incomplete` instead of being treated as complete.
- **Version ordering**: `VersionPolicies.Common` (semantic numeric core + natural channel/revision suffix ordering). Among eligible installable releases, the highest version is selected; equal versions break ties by `publishedAt` (newest), then Release `id` (highest). Incomparable versions (including custom `VersionPolicy` implementations that return `null`) fail closed as `CheckOutcome.UnsupportedVersion` and are never treated as equal or latest.
- **Channel tracks** (`ChannelPolicy.InstalledTrack`, default):
  | Installed channel | Allowed update channels |
  |---|---|
  | `IntDev` / `Internal` | `IntDev`, `Alpha`, `Beta`, `RC`, `Release` / `Stable` |
  | `Alpha` | `Alpha`, `Beta`, `RC`, `Release` / `Stable` |
  | `Beta` | `Beta`, `RC`, `Release` / `Stable` |
  | `RC` | `RC`, `Release` / `Stable` |
  | `Release` / `Stable` / `Unknown` | `Release` / `Stable` only |
  GitHub releases marked `prerelease = true` are never treated as formal `Release` / `Stable` releases. Contradictory or compound channel tags (such as `2.0-Release-beta` or `2.0-Stable-IntDev`) classify as `ReleaseChannel.Unknown` and are never delivered to `Release`/`Stable` tracks. `ChannelPolicy.StableOnly` and `ChannelPolicy.AllPublished` are also available.
- **Intermediate release notes**: Eligible releases strictly between the comparison version and the selected update are returned newest-first, deduplicated by version equivalence, with host `releaseFilter` applied. When a preview selects an equal or older release, no intermediate history is fabricated.
- **APK selection & version binding**:
  - `ApkSelectionPolicies.Single` (default) auto-selects when exactly one `.apk` asset exists, and rejects 0 or multiple `.apk` assets.
  - Releases without a uniquely selectable APK are never treated as installable candidates; if newer eligible releases exist without a selectable APK, `CheckOutcome.NoCompatibleApk` is returned with `ApkSelectionFailure.NoApkAsset`, `NoMatchingApk`, `AmbiguousApkAssets`, or `SelectionRejected` instead of `CheckOutcome.UpToDate`.
  - `ApkVersionBindings.Published` is the standard identity binding: it strips at most one leading lowercase `v` before a digit and requires exact `versionName` equality. Version ordering equality never authenticates an APK.
- **Notifications & check interval**: Default automatic check interval is 8 hours (configurable via `GoldyConfig.checkInterval`). `hideBanner()`, `showBanner()`, `ignoreVersion(tag)`, `resetIgnoredVersions()`, and `updateOptions(...)` keep temporary banner hiding, persistent per-version ignoring, notification enablement, and manual inspection cleanly separated.
- **Developer options** (`DeveloperOptions`, active only when the *actually installed* package version is `IntDev`):
  - `ignoreVersionComparison` — allow selecting the highest eligible installable release even if equal or older.
  - `ignoreCheckInterval` — bypass automatic cache interval (never bypasses HTTP rate limits / `Retry-After`).
  - `ignoreIgnoredVersions` — include ignored versions in `notificationUpdate` (never overrides `notificationsEnabled = false` or `hideBanner()`).
  - `currentVersionOverride` — temporarily override the comparison version only (never unlocks developer options, channel tracks, or APK security checks).

## Extending Goldy (Filters, Multi-APK Selection, Custom Version Policies)

```kotlin
val customPolicy = UpdatePolicy(
    id = "my-app-v1", // Change id whenever custom filtering/selection/version rules change.
    versions = VersionPolicies.Common, // Or supply a custom VersionPolicy.
    channels = ChannelPolicy.InstalledTrack,
    releaseFilter = { release -> !release.tag.startsWith("runtime-", ignoreCase = true) },
    apkSelection = ApkSelectionPolicies.singleOrMatching { asset ->
        asset.name.contains("arm64-v8a", ignoreCase = true)
    }
)

val config = GoldyConfig(
    repository = GitHubRepository("owner", "repo"),
    policy = customPolicy,
    userAgent = "MyApp/1.0.0"
)
val goldy = Goldy.create(context, config)
val downloader = ApkDownloader.create(context, config.toApkDownloadConfig())
```

Use `ApkSelectionPolicies.singleOrMatching { ... }` to auto-select a single APK and disambiguate when multiple APKs exist, or `ApkSelectionPolicies.matching { ... }` to always require matching a predicate.

## Compose UI (`elief`)

```kotlin
MaterialTheme {
    UpdateOverviewScreen(
        state = goldyState.toUpdateUiState(config.policy, transferState),
        onBack = navigateBack,
        onOpenUrl = openApprovedWebUrl,
        onAction = handleUpdateAction,
        strings = UpdateStrings(title = "App update", back = "Back")
    )
}
```

Notification components (`UpdateNotificationBanner`, `UpdateNotificationIcon`, `UpdateCheckDialog`) connect to `Goldy.state` and host callbacks. See [Compose API](docs/compose-api.md) and [Update Notifications](docs/update-notifications.md).

## Installation & Security

Hosts that enable APK installation declare:

```xml
<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />
```

Gold's manifest merges `INTERNET`, a system-installer query, and a non-exported `GoldyFileProvider` at `${applicationId}.goldy.fileprovider`. Every downloaded APK is verified for package name, authenticated current signing certificate set (or verified forward rotation), non-decreasing `versionCode`, strict tag-to-`versionName` binding, size, and SHA-256 digest before installation preparation and again before installer launch and URI open. **Developer options never bypass any APK or installer security check.** See [Installer API](docs/installer-api.md) and [Signature Rotation](docs/signature-rotation.md).

## Breaking Changes & Migration

This unified release intentionally breaks source and JVM binary compatibility with older app-specific Goldy releases. Existing consumers must migrate to the unified API and **recompile against the new AARs** (persisted user preferences, ignored tags, APK signing compatibility, and security guarantees remain preserved):

- **Removed app-specific APIs**: `UpdatePolicies.{shutUp,nittcScheduler,glyphBarty,beastLocator}()`, `VersionPolicies.{ShutUp,NittcScheduler,GlyphBarty,BeastLocator}`, `ApkSelectionPolicies.{ShutUp,NittcScheduler,GlyphBarty}`, `ApkVersionBindings.{ShutUp,NittcScheduler,GlyphBarty,BeastLocator}`, and internal `ShutUpVersionsKt` forwarding methods were removed. Inject host rules via `UpdatePolicy(id, releaseFilter, apkSelection)` and `ApkVersionBindings.Published` (or `Exact`).
- **Removed legacy feed/policy flags**: `ReleaseFeed.Latest`, `SelectionMode`, `previewBypassesInterval`, `previewBypassesDismissal`, `developerSelection`, `publicationTieBreak`, and `GitHubReleaseParser.parse`'s name-as-tag fallback were removed.
- **Independent developer options**: `DeveloperOptions` now takes `ignoreVersionComparison`, `ignoreCheckInterval`, `ignoreIgnoredVersions`, and `currentVersionOverride`.
- **Exhaustive `CheckOutcome` & Elief strings**: Handle `CheckOutcome.NoCompatibleApk` (with `ApkSelectionFailure.{NoApkAsset,NoMatchingApk,AmbiguousApkAssets,SelectionRejected}`) and supply `UpdateNotificationStrings.noCompatibleApk` where localized.

See [Version Ordering & Migration Guide](docs/version-policies.md) for the complete migration table.

## Dependency Coordinates

Standalone builds should pin a published JitPack commit SHA under `com.github.Link2011-Act2.Goldy:{gold,elief}:<commit-sha>` (see [verification tools](verification/README.md)). Consumers require `compileSdk` 37+ and `minSdk` 26+.

For **opt-in local development** against an unpublished Goldy checkout, publish the release AARs into `build/consumer-repository`:

```sh
./gradlew :gold:publishReleasePublicationToConsumerRepository :elief:publishReleasePublicationToConsumerRepository
```

Then gate the local repository in the host's `settings.gradle.kts` and `app/build.gradle.kts` behind a Gradle property (for example `-PuseLocalGoldy=true`) so normal clone-and-build flows continue using the published JitPack coordinate:
- Core only: `jp.linkserver.goldy:gold:0.1.0-SNAPSHOT`
- Core + Compose UI: `jp.linkserver.goldy:elief:0.1.0-SNAPSHOT`

After publishing a new Goldy commit to GitHub/JitPack, update the host's default JitPack SHA to that published commit and remove `-PuseLocalGoldy=true` from routine builds.

## Build & Verification

```sh
./gradlew :gold:testDebugUnitTest :elief:testDebugUnitTest :app:testDebugUnitTest :gold:lintRelease :elief:lintRelease :app:assembleDebug
```

## Documentation

- [Public API Contracts](docs/public-api-contracts.md)
- [Version Ordering & Migration Guide](docs/version-policies.md)
- [Update Notifications](docs/update-notifications.md)
- [Compose UI (`elief`)](docs/compose-api.md)
- [Installer & Transfer Lifecycle](docs/installer-api.md)
- [Signature Verification & Rotation](docs/signature-rotation.md)

MIT License; see [LICENSE](LICENSE), [NOTICE](NOTICE), and [third-party licenses](docs/third-party-licenses.md).
