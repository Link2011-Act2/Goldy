# バージョン比較・更新ポリシー統一と移行ガイド

Goldy の標準更新ポリシーは **`UpdatePolicies.Standard`**（ID: `standard-v3`）に統一されました。
アプリ固有名に依存する専用ポリシー・エイリアス・セレクター・JVM 転送ファサードは廃止されました。必要なフィルタリングや APK 選択条件はホスト設定として `UpdatePolicy` へ注入し、利用側アプリは新 API へ移行して再コンパイルしてください。

| 設定項目 | 統一仕様の既定値 | ホストでの拡張方法 |
|---|---|---|
| リリース取得 | `ReleaseFeed.ListReleases(perPage = 100, maxPages = 5)` | `feed` でページ件数・上限を調整（Latest API は廃止） |
| バージョン比較 | `VersionPolicies.Common` | `versions` へカスタム `VersionPolicy` を注入 |
| 更新チャンネル | `ChannelPolicy.InstalledTrack` | `channels` で `StableOnly` / `AllPublished` を選択可能 |
| リリース除外 | `{ true }` | `releaseFilter` で非アプリリリース等を除外 |
| APK 選択 | `ApkSelectionPolicies.Single` | `ApkSelectionPolicies.singleOrMatching` / `matching` / カスタム実装 |
| APK 本人性照合 | `ApkVersionBindings.Published` | `ApkDownloadConfig` の `versionBinding` で変更可能 |

### 更新チャンネル許可マトリクス（`InstalledTrack`）

| インストール済みチャンネル | 許可する更新チャンネル |
|---|---|
| `IntDev` / `Internal` | `IntDev`, `Alpha`, `Beta`, `RC`, `Release` / `Stable` |
| `Alpha` | `Alpha`, `Beta`, `RC`, `Release` / `Stable` |
| `Beta` | `Beta`, `RC`, `Release` / `Stable` |
| `RC` | `RC`, `Release` / `Stable` |
| `Release` / `Stable` / `Unknown` | `Release` / `Stable` のみ |

GitHub 上で `prerelease = true` のリリースは正式版として扱いません。`2.0-Release-beta` や `2.0-Stable-IntDev` のような複合・矛盾するチャンネルタグは `ReleaseChannel.Unknown` として分類され、正式版トラックへ誤配信されません。未知チャンネルは既定で通知対象外です。

### 開発者オプション（実インストール版が `IntDev` の場合のみ有効）

4項目は互いに独立しており、いずれも既定は無効です。

- `ignoreVersionComparison`: 同値・旧バージョンも対象にし、条件を満たす最高バージョンを選択（確認間隔・無視設定は変更しない）。
- `ignoreCheckInterval`: 自動確認時のキャッシュ有効期間を無視（レート制限・`Retry-After` は迂回しない）。
- `ignoreIgnoredVersions`: 無視済みバージョンも通知候補に含める（通知全体の無効化や一時バナー非表示は解除しない）。
- `currentVersionOverride`: 比較対象バージョンのみ一時変更（開発者判定・チャンネル・APK検証は変更しない）。

## 共通比較の確定仕様

`VersionPolicies.Common` は `compareReleaseVersions()` の比較規則を使用します。テストでは固定した参照実装、実タグ、境界値を照合します。`_` / `-` / `.` で区切り、文字と数字の境界で分割して rev を数値比較します。

- coreはLong数値列、末尾0を補完。先頭v、大小文字、前後空白、`+metadata`の既存扱いを保持。
- channel順位はIntDev/Internal、Alpha、Beta、RC、正式版の順。ただし同順位aliasの文字列は勝手に同一化しません。
- `IntDev1 < IntDev2`、`Beta2 < Beta10`、`RC1 < RC2`、`IntDev_rev2 < IntDev_rev10`。
- `Beta_rev2 < Beta-rev3`、`Beta10 < RC1 < Release`、`2.1.0-Release < 2.1.1-IntDev_rev0`。
- **`IntDev2 < IntDev_rev2`、`IntDev < IntDev_rev0`**。Beast旧実装の同値化は採用しません。省略番号を推測で0へ変換しません。
- `Beta2_rev3 < Beta2_rev10`。channel順位を先に比較するため、IntDevの大きなrevがBeta/RCを越えることはありません。
- `_rev3` と `-rev3` は同値。Release/Stable/no suffixの同値性も元のShutUpどおり。
- 未知でも構文上有効なsuffixはShutUpの自然順（rank 1）を維持し、表示channelはUnknown。未知suffixを正式版と呼びません。
- 不正core、構文外tag、coreのLong overflowはnull。suffixの数値がLongを越える場合は元の文字列fallbackを保持します。任意精度整数へ変更していません。
- GitHub `prerelease` は順序を変えません。stable-onlyの候補許可には引き続き利用します。

実タグ・Gradle現在版の出典は [four-app-versions.json](../gold/src/test/resources/four-app-versions.json) にあります。これはGitHub上の全Releaseや配布APKの全数調査ではありません。

### 破壊的 API 変更と移行手順

本統一リリースは旧 Goldy とのソースおよび JVM バイナリ互換性を維持しない破壊的変更です。利用側アプリは新 API に移行のうえ **必ず再コンパイル** してください（既存のユーザー設定・無視済みバージョン・APK 署名検証・インストール安全性は維持されます）。

| 旧 API | 移行先 |
|---|---|
| `UpdatePolicies.shutUp()` / `nittcScheduler()` / `glyphBarty()` / `beastLocator()` | `UpdatePolicies.Standard` または `UpdatePolicy(id = "...", releaseFilter = ..., apkSelection = ...)` |
| `VersionPolicies.ShutUp` / `NittcScheduler` / `GlyphBarty` / `BeastLocator` | `VersionPolicies.Common`（または `VersionPolicies.Standard`） |
| `ApkSelectionPolicies.ShutUp` / `NittcScheduler` / `GlyphBarty` | `ApkSelectionPolicies.Single` または `ApkSelectionPolicies.singleOrMatching { ... }` |
| `ApkVersionBindings.ShutUp` / `NittcScheduler` / `GlyphBarty` / `BeastLocator` | `ApkVersionBindings.Published`（完全一致が必要な場合のみ `ApkVersionBindings.Exact`） |
| `ReleaseFeed.Latest` | `ReleaseFeed.ListReleases()`（`UpdatePolicy.feed` の既定値） |
| `SelectionMode` / `previewBypassesInterval` / `previewBypassesDismissal` / `developerSelection` / `publicationTieBreak` | 廃止。`DeveloperOptions` の独立4フラグ（`ignoreVersionComparison`, `ignoreCheckInterval`, `ignoreIgnoredVersions`, `currentVersionOverride`）を使用 |
| `GitHubReleaseParser.parse(repository, body, allowNameAsTag, ...)` | `GitHubReleaseParser.parse(repository, body)`（`name` のタグ代用を廃止） |
| `CheckOutcome` の `when` 分岐 | `CheckOutcome.NoCompatibleApk`（`NoApkAsset` / `NoMatchingApk` / `AmbiguousApkAssets` / `SelectionRejected`）を追加 |
| `UpdateNotificationStrings` | 必要に応じて `noCompatibleApk` を指定し再コンパイル |
| 内部 `ShutUpVersionsKt` 転送メソッド | 廃止（`VersionPolicies.Common` を使用） |

### 旧規則との比較差と互換性

`VersionPolicies.Standard` は `VersionPolicies.Common` を指します。カスタム `VersionPolicy` が `compare(...)` で `null`（比較不能）を返した場合、同値として扱わず安全側（`CheckOutcome.UnsupportedVersion`）へ倒します。

Schedulerのrev無視・RCをBetaより下にする順序、GlyphのBeta2/Beta10同値、compactの `100 == 1.0.0` や独自prefix許容は共通APIでは終了します。`100` は数値100として扱い、`scheduler_120` のような構文外tagは拒否します。Beastのchannel連番=rev同値化、missing=0、RC<Betaも採用しません。旧Scheduler/Glyph比較実装は、共通APIとの違いを確認するテスト参照実装として保持しています。

policy `id`（`standard-v3` またはホスト固有ID）により、旧ポリシーで保存されたキャッシュは自動的に再評価・再取得されますが、無視済みタグ（`ignoredTags`）とユーザー設定は維持されます。CommonはBeta/IntDevという単語をsuffixの途中やmetadata（`+intdev`等）に含むだけのtagや、`2.0-Release-beta` のような複合タグを正式版や開発チャンネルと誤認しません。通常の既存タグに対する比較・installed-track条件は回帰検証します。


## ホストへの接続

- 通信、更新状態、通知の非表示とタグの無視はGoldのAPIへ接続します。
- 転送とインストールの操作はホストが所有し、画面遷移やUI再描画から重複実行しないようにします。
- パッケージ、完全な署名集合、versionCode、tagとAPKの対応、size/digestを検証します。比較の同値性はAPK本人性の代わりになりません。
- `InstallRequest`のURI寿命とインストール結果の照合は[インストーラーAPI](installer-api.md)に従います。

公開APIの所有権は[API契約](public-api-contracts.md)、通知UIの接続は[更新通知](update-notifications.md)を参照してください。
