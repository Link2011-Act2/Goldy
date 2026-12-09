package jp.linkserver.goldy

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class GoldyStateTest {
    @Test fun hidingBeforeExplicitRestoreUsesTheStoredCandidate() = runTest {
        val store = InMemoryUpdateStateStore()
        updater(store).check()
        val restarted = updater(store)
        restarted.hideBanner()
        assertNotNull(restarted.state.value.availableUpdate)
        assertFalse(restarted.state.value.showBanner)
    }

    @Test fun notificationChangesReuseSelectionAndComparisonChangesReplaceIt() = runTest {
        var calls = 0
        val versions = object : VersionPolicy by VersionPolicies.Common {
            override fun compare(left: String, right: String, leftPrerelease: Boolean, rightPrerelease: Boolean): Int? {
                calls++
                return VersionPolicies.Common.compare(left, right, leftPrerelease, rightPrerelease)
            }
        }
        val engine = updater(version = InstalledVersion("1.0-IntDev", 1),
            config = GoldyConfig(testRepository, UpdatePolicy(versions = versions)))
        engine.check()
        assertNotNull(engine.state.value.availableUpdate)
        calls = 0
        engine.hideBanner()
        engine.showBanner()
        engine.ignoreVersion("v2.0")
        engine.updateOptions(RuntimeOptions(notificationsEnabled = false))
        engine.restoreCachedState()
        assertEquals(0, calls)
        engine.updateOptions(RuntimeOptions(developer = DeveloperOptions(currentVersionOverride = "99.0")))
        assertTrue(calls > 0)
        assertEquals(CheckOutcome.UpToDate, engine.state.value.lastOutcome)
        assertNull(engine.state.value.availableUpdate)
    }

    @Test fun explicitBannerRestoreNeverResetsPersistentIgnoreOrNotificationOptions() = runTest {
        val store = InMemoryUpdateStateStore()
        val goldy = updater(store)
        goldy.check(); goldy.hideBanner()
        goldy.ignoreVersion("v2.0"); goldy.showBanner()
        assertNull(goldy.state.value.notificationUpdate)
        assertFalse(goldy.state.value.showBanner)
        goldy.resetIgnoredVersions()
        assertTrue(goldy.state.value.showBanner)
        goldy.hideBanner(); goldy.ignoreVersion("v2.0"); goldy.resetIgnoredVersions()
        assertNotNull(goldy.state.value.notificationUpdate)
        assertFalse(goldy.state.value.showBanner)
        goldy.showBanner()
        assertTrue(goldy.state.value.showBanner)
        goldy.updateOptions(RuntimeOptions(notificationsEnabled = false)); goldy.showBanner()
        assertFalse(goldy.state.value.showBanner)
        assertNotNull(goldy.state.value.availableUpdate)
    }

    @Test fun commonPolicyMigrationInvalidatesOldCacheWithoutDeletingIgnoredVersions() = runTest {
        for (oldId in listOf("shutup-common-v2", "nittc-scheduler-common-v2", "glyph-barty-common-v2", "beastlocator-common-v1")) {
            val cache = UpdateCache(testRepository, oldId, installed, installed.name, false,
                ReleaseCatalog(listOf(release("v2.0"))), clock)
            val store = InMemoryUpdateStateStore(StoredUpdateState(cache, setOf("v2.0"), retryAtMillis = null))
            val goldy = updater(store, config = GoldyConfig(testRepository))
            goldy.restoreCachedState()
            assertNull(oldId, goldy.state.value.availableUpdate)
            goldy.check(CheckTrigger.Manual)
            assertNotNull(oldId, goldy.state.value.availableUpdate)
            assertNull(oldId, goldy.state.value.notificationUpdate)
            assertEquals(oldId, setOf("v2.0"), store.read().ignoredTags)
        }
    }

    @Test fun customMetadataSourceCannotPublishAnotherRepositoryOrUnsafeAsset() = runTest {
        val unsafe = release("v2.0").copy(url = "https://github.com/attacker/other/releases/tag/v2.0")
        val goldy = updater { ReleaseCatalog(listOf(unsafe)) }
        assertTrue(goldy.check(CheckTrigger.Manual) is CheckOutcome.Failure)
        assertNull(goldy.state.value.availableUpdate)
    }
    private val config = GoldyConfig(testRepository)
    private val installed = InstalledVersion("1.0-Release", 1)
    private var clock = 100_000L
    private fun updater(store: UpdateStateStore = InMemoryUpdateStateStore(),
        version: InstalledVersion = installed, config: GoldyConfig = this.config,
        fetch: suspend () -> ReleaseCatalog = { ReleaseCatalog(listOf(release("v2.0"))) }): Goldy =
        Goldy(config, version, store, fetch) { clock }

    @Test fun cacheAvoidsNetworkAndManualForcesRefresh() = runTest {
        var calls = 0
        val goldy = updater { calls++; ReleaseCatalog(listOf(release("v2.0"))) }
        assertTrue(goldy.check() is CheckOutcome.Available)
        assertTrue((goldy.check() as CheckOutcome.Available).fromCache)
        assertEquals(1, calls)
        goldy.check(CheckTrigger.Manual)
        assertEquals(2, calls)
    }

    @Test fun bannerHideIsTemporaryAndIgnoreSurvivesRestartWithManualAccess() = runTest {
        val store = InMemoryUpdateStateStore()
        val first = updater(store)
        first.check()
        first.hideBanner()
        assertFalse(first.state.value.showBanner)
        assertNotNull(first.state.value.notificationUpdate)
        val next = updater(store)
        next.restoreCachedState()
        assertTrue(next.state.value.showBanner)
        next.ignoreVersion("V2.0")
        assertNull(next.state.value.notificationUpdate)
        assertNotNull(next.state.value.availableUpdate)
        val restart = updater(store)
        assertEquals("v2.0", outcomeTag(restart.check(CheckTrigger.Manual)))
        assertNull(restart.state.value.notificationUpdate)
        restart.resetIgnoredVersions()
        assertNotNull(restart.state.value.notificationUpdate)
    }

    @Test fun failedChecksKeepCacheAndSuccessfulTimestamp() = runTest {
        val store = InMemoryUpdateStateStore()
        updater(store).check()
        val before = store.read()
        val failed = updater(store) { throw GitHubException(GoldyError.Network) }
        assertEquals(CheckOutcome.Failure(GoldyError.Network), failed.check(CheckTrigger.Manual))
        assertEquals(before, store.read())
        assertEquals("v2.0", failed.state.value.availableUpdate?.release?.tag)
    }

    @Test fun noUpdateClearsCandidateButNotIgnoredTags() = runTest {
        val store = InMemoryUpdateStateStore()
        val first = updater(store)
        first.check(); first.ignoreVersion("v2.0")
        updater(store) { ReleaseCatalog(emptyList()) }.check(CheckTrigger.Manual)
        val next = updater(store)
        next.restoreCachedState()
        assertNull(next.state.value.availableUpdate)
        assertEquals(setOf("v2.0"), store.read().ignoredTags)
    }

    @Test fun cancellationDoesNotPersistAndClearsChecking() = runTest {
        val store = InMemoryUpdateStateStore()
        updater(store).check()
        val before = store.read()
        val started = CompletableDeferred<Unit>()
        val goldy = updater(store) { started.complete(Unit); awaitCancellation() }
        val pending = async { goldy.check(CheckTrigger.Manual) }
        started.await()
        pending.cancelAndJoin()
        assertEquals(before, store.read())
        assertFalse(goldy.state.value.checking)
        assertNotNull(goldy.state.value.availableUpdate)
    }

    @Test fun ignoreAndOptionsDuringInFlightFetchWin() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val goldy = updater { started.complete(Unit); finish.await(); ReleaseCatalog(listOf(release("v2.0"))) }
        val pending = async { goldy.check() }
        started.await()
        goldy.ignoreVersion("v2.0")
        goldy.updateOptions(RuntimeOptions(notificationsEnabled = false))
        finish.complete(Unit); pending.await()
        assertNotNull(goldy.state.value.availableUpdate)
        assertNull(goldy.state.value.notificationUpdate)
    }

    @Test fun changingPreviewDuringCheckCannotPublishOlderCandidate() = runTest {
        val started = CompletableDeferred<Unit>(); val finish = CompletableDeferred<Unit>()
        val goldy = updater(version = InstalledVersion("2.0-IntDev", 1),
            config = config.copy(initialOptions = RuntimeOptions(developer = DeveloperOptions(true)))) {
            started.complete(Unit); finish.await(); ReleaseCatalog(listOf(release("v1.0", published = 100)))
        }
        val pending = async { goldy.check() }
        started.await(); goldy.updateOptions(RuntimeOptions()); finish.complete(Unit); pending.await()
        assertNull(goldy.state.value.availableUpdate)
    }

    @Test fun intervalBoundaryClockRollbackAndInstalledChangesTriggerChecks() = runTest {
        val store = InMemoryUpdateStateStore()
        var calls = 0
        val goldy = updater(store) { calls++; ReleaseCatalog(listOf(release("v2.0"))) }
        goldy.check()
        clock += config.checkInterval.inWholeMilliseconds - 1
        goldy.check(); assertEquals(1, calls)
        clock++
        goldy.check(); assertEquals(2, calls)
        clock--
        goldy.check(); assertEquals(3, calls)
        updater(store, InstalledVersion("1.0-Release", 2)) { calls++; ReleaseCatalog(emptyList()) }.check()
        assertEquals(4, calls)
    }

    @Test fun automaticOffStillRestoresCacheAndManualWorks() = runTest {
        val store = InMemoryUpdateStateStore()
        updater(store).check()
        var calls = 0
        val goldy = updater(store, config = config.copy(initialOptions = RuntimeOptions(automaticChecksEnabled = false))) {
            calls++; ReleaseCatalog(listOf(release("v2.0")))
        }
        assertEquals(CheckOutcome.Disabled, goldy.check())
        assertNotNull(goldy.state.value.availableUpdate)
        goldy.check(CheckTrigger.Manual)
        assertEquals(1, calls)
    }

    @Test fun rateLimitSurvivesRestartAndManualCannotBypassIt() = runTest {
        val store = InMemoryUpdateStateStore()
        val limited = updater(store) { throw GitHubException(GoldyError.Http(429, clock + 60_000)) }
        assertTrue(limited.check() is CheckOutcome.Failure)
        var calls = 0
        val next = updater(store) { calls++; ReleaseCatalog(emptyList()) }
        assertEquals(CheckOutcome.Throttled(clock + 60_000), next.check(CheckTrigger.Manual))
        assertEquals(0, calls)
        clock += 60_000
        next.check(CheckTrigger.Manual)
        assertEquals(1, calls)
    }

    @Test fun developerOptionsAreStrictlyIndependentAndGatedToIntDev() = runTest {
        var calls = 0
        val store = InMemoryUpdateStateStore()
        val goldy = updater(
            store = store,
            version = InstalledVersion("2.0-IntDev", 1),
            config = config.copy(initialOptions = RuntimeOptions(developer = DeveloperOptions(ignoreVersionComparison = true)))
        ) {
            calls++
            ReleaseCatalog(listOf(release("v1.0-Release", published = 1)))
        }
        // 1. ignoreVersionComparison does NOT bypass check interval or ignored versions.
        assertTrue(goldy.check() is CheckOutcome.Available)
        assertEquals(1, calls)
        goldy.ignoreVersion("v1.0-Release")
        assertNull(goldy.state.value.notificationUpdate)
        assertNotNull(goldy.state.value.availableUpdate)
        assertTrue((goldy.check(CheckTrigger.Automatic) as CheckOutcome.Available).fromCache)
        assertEquals(1, calls)

        // 2. ignoreCheckInterval bypasses cache interval without bypassing ignored versions.
        goldy.updateOptions(RuntimeOptions(developer = DeveloperOptions(
            ignoreVersionComparison = true,
            ignoreCheckInterval = true
        )))
        assertFalse((goldy.check(CheckTrigger.Automatic) as CheckOutcome.Available).fromCache)
        assertEquals(2, calls)
        assertNull(goldy.state.value.notificationUpdate)

        // 3. ignoreIgnoredVersions restores notificationUpdate without disabling notificationsEnabled or hideBanner().
        goldy.updateOptions(RuntimeOptions(developer = DeveloperOptions(
            ignoreVersionComparison = true,
            ignoreIgnoredVersions = true
        )))
        assertNotNull(goldy.state.value.notificationUpdate)
        assertTrue(goldy.state.value.showBanner)
        goldy.hideBanner()
        assertFalse(goldy.state.value.showBanner)
        assertNotNull(goldy.state.value.notificationUpdate)
        goldy.updateOptions(RuntimeOptions(
            notificationsEnabled = false,
            developer = DeveloperOptions(ignoreVersionComparison = true, ignoreIgnoredVersions = true)
        ))
        assertNull(goldy.state.value.notificationUpdate)
        assertFalse(goldy.state.value.showBanner)
        // Turning ignoreIgnoredVersions back off keeps stored ignoredTags intact.
        goldy.updateOptions(RuntimeOptions(
            notificationsEnabled = true,
            developer = DeveloperOptions(ignoreVersionComparison = true, ignoreIgnoredVersions = false)
        ))
        assertNull(goldy.state.value.notificationUpdate)
        assertEquals(setOf("v1.0-release"), store.read().ignoredTags)

        // 4. ignoreCheckInterval NEVER bypasses HTTP rate limit (Retry-After) or automaticChecksEnabled=false.
        val limitedStore = InMemoryUpdateStateStore(StoredUpdateState(retryAtMillis = clock + 60_000))
        var limitedCalls = 0
        val limited = updater(
            store = limitedStore,
            version = InstalledVersion("2.0-IntDev", 1),
            config = config.copy(initialOptions = RuntimeOptions(developer = DeveloperOptions(ignoreCheckInterval = true)))
        ) { limitedCalls++; ReleaseCatalog(emptyList()) }
        assertEquals(CheckOutcome.Throttled(clock + 60_000), limited.check(CheckTrigger.Automatic))
        assertEquals(0, limitedCalls)

        // 5. Non-IntDev build ignores all four developer options.
        var releaseCalls = 0
        val releaseUpdater = updater(
            version = InstalledVersion("2.0-Release", 1),
            config = config.copy(initialOptions = RuntimeOptions(developer = DeveloperOptions(
                ignoreVersionComparison = true,
                ignoreCheckInterval = true,
                currentVersionOverride = "0.1-IntDev",
                ignoreIgnoredVersions = true
            )))
        ) { releaseCalls++; ReleaseCatalog(listOf(release("v1.0-Release"))) }
        assertEquals(CheckOutcome.UpToDate, releaseUpdater.check(CheckTrigger.Automatic))
        assertEquals(CheckOutcome.UpToDate, releaseUpdater.check(CheckTrigger.Automatic))
        assertEquals(1, releaseCalls)
    }

    @Test fun noCompatibleApkIsReportedWithoutExposingInstallableCandidate() = runTest {
        val noApk = release("v2.0-Release", assets = emptyList())
        val goldy = updater { ReleaseCatalog(listOf(noApk)) }
        val outcome = goldy.check(CheckTrigger.Manual)
        assertEquals(CheckOutcome.NoCompatibleApk(noApk, ApkSelectionFailure.NoApkAsset), outcome)
        assertNull(goldy.state.value.availableUpdate)
        assertNull(goldy.state.value.notificationUpdate)
        assertFalse(goldy.state.value.showBanner)
        assertEquals(outcome, goldy.state.value.lastOutcome)
    }

    @Test fun cacheReevaluationAndRestoreSynchronizeLastOutcomeImmediately() = runTest {
        val noApkOlder = release("v1.0-Release", assets = emptyList())
        val store = InMemoryUpdateStateStore()
        val engine = updater(
            store = store,
            version = InstalledVersion("2.0-IntDev", 1)
        ) { ReleaseCatalog(listOf(noApkOlder)) }
        assertEquals(CheckOutcome.UpToDate, engine.check())
        assertEquals(CheckOutcome.UpToDate, engine.state.value.lastOutcome)

        // Enabling ignoreVersionComparison re-evaluates the cached catalog and immediately updates lastOutcome.
        engine.updateOptions(RuntimeOptions(developer = DeveloperOptions(ignoreVersionComparison = true)))
        assertEquals(
            CheckOutcome.NoCompatibleApk(noApkOlder, ApkSelectionFailure.NoApkAsset),
            engine.state.value.lastOutcome
        )

        // Restoring into a fresh session with the same options also populates lastOutcome from cache.
        val restored = updater(
            store = store,
            version = InstalledVersion("2.0-IntDev", 1),
            config = config.copy(initialOptions = RuntimeOptions(developer = DeveloperOptions(ignoreVersionComparison = true)))
        ) { error("must not hit network on restore") }
        restored.restoreCachedState()
        assertEquals(
            CheckOutcome.NoCompatibleApk(noApkOlder, ApkSelectionFailure.NoApkAsset),
            restored.state.value.lastOutcome
        )

        // Restoring an empty store leaves lastOutcome null (idle), never UpToDate.
        val empty = updater(InMemoryUpdateStateStore()) { error("must not hit network") }
        empty.restoreCachedState()
        assertNull(empty.state.value.lastOutcome)
    }

    @Test fun simultaneousManualRequestsShareTheCompletedFetch() = runTest {
        val started = CompletableDeferred<Unit>(); val finish = CompletableDeferred<Unit>()
        var calls = 0
        val goldy = updater { calls++; started.complete(Unit); finish.await(); ReleaseCatalog(listOf(release("v2.0"))) }
        val first = async { goldy.check(CheckTrigger.Manual) }
        started.await()
        withContext(Dispatchers.IO) {
            val second = async(start = CoroutineStart.UNDISPATCHED) { goldy.check(CheckTrigger.Manual) }
            finish.complete(Unit)
            first.await(); second.await()
        }
        assertEquals(1, calls)
    }

    @Test fun storedRuntimeReleaseIsFilteredAgainOnRestore() = runTest {
        val policy = UpdatePolicy(
            id = "filtered-restore",
            releaseFilter = { !it.tag.startsWith("ai-runtime-", true) }
        )
        val cache = UpdateCache(testRepository, policy.id, installed, installed.name, false,
            ReleaseCatalog(listOf(release("ai-runtime-999"))), clock)
        val goldy = updater(InMemoryUpdateStateStore(StoredUpdateState(cache)), config = config.copy(policy = policy))
        goldy.restoreCachedState()
        assertNull(goldy.state.value.availableUpdate)
    }

    @Test fun failedStorageCannotAdvanceLastSuccessOrPublishNewCandidate() = runTest {
        var value = StoredUpdateState()
        val store = object : UpdateStateStore {
            override suspend fun read() = value
            override suspend fun write(state: StoredUpdateState) { throw java.io.IOException() }
        }
        val goldy = updater(store)
        assertEquals(CheckOutcome.Failure(GoldyError.Storage), goldy.check())
        assertNull(goldy.state.value.availableUpdate)
        assertNull(goldy.state.value.lastSuccessMillis)
        assertNull(value.cache)
    }
}
