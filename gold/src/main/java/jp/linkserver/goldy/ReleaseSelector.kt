package jp.linkserver.goldy

object ReleaseSelector {
    private class IncomparableVersionException : Exception()

    fun select(
        catalog: ReleaseCatalog,
        installed: InstalledVersion,
        policy: UpdatePolicy = UpdatePolicies.Standard,
        options: RuntimeOptions = RuntimeOptions()
    ): CheckOutcome {
        val developer = policy.effectiveDeveloper(installed, options)
        val current = developer.currentVersionOverride?.trim()?.takeIf { it.isNotEmpty() } ?: installed.name
        if (catalog.complete && catalog.releases.isEmpty()) return CheckOutcome.NoPublishedReleases
        val currentComparable = policy.versions.compare(current, current) != null
        if (!developer.ignoreVersionComparison && !currentComparable) {
            return CheckOutcome.UnsupportedVersion
        }
        val published = catalog.releases.filter(policy.releaseFilter)
        val eligible = published.filter { release ->
            accepts(release, installed.name, policy) &&
                policy.versions.compare(release.tag, release.tag, release.prerelease, release.prerelease) != null
        }
        val versionMatched = eligible.filter { release ->
            developer.ignoreVersionComparison ||
                (policy.versions.compare(release.tag, current, release.prerelease) ?: return CheckOutcome.UnsupportedVersion) > 0
        }
        val installable = versionMatched.filter { policy.apkSelection.selectValid(it) != null }
        val selected = try {
            selectHighest(installable, policy.versions)
        } catch (_: IncomparableVersionException) {
            return CheckOutcome.UnsupportedVersion
        }
        val notes = if (selected == null || !currentComparable ||
            (policy.versions.compare(selected.tag, current, selected.prerelease) ?: return CheckOutcome.UnsupportedVersion) <= 0
        ) {
            emptyList()
        } else {
            val intermediate = eligible.filter { release ->
                val aboveCurrent = policy.versions.compare(release.tag, current, release.prerelease)
                val belowSelected = policy.versions.compare(release.tag, selected.tag, release.prerelease, selected.prerelease)
                if (aboveCurrent == null || belowSelected == null) return CheckOutcome.UnsupportedVersion
                aboveCurrent > 0 && belowSelected < 0
            }
            val descending = try {
                sortDescendingStrict(intermediate, policy.versions)
            } catch (_: IncomparableVersionException) {
                return CheckOutcome.UnsupportedVersion
            }
            buildList<GitHubRelease> {
                for (release in descending) {
                    val previous = lastOrNull()
                    val equivalent = previous != null &&
                        policy.versions.compare(previous.tag, release.tag, previous.prerelease, release.prerelease) == 0
                    if (!equivalent) add(release)
                }
            }
        }
        val candidate = selected?.let { UpdateCandidate(it, notes, catalog.complete) }
        if (!catalog.complete) return CheckOutcome.Incomplete(candidate)
        if (candidate != null) return CheckOutcome.Available(candidate)
        val unselectable = try {
            selectHighest(versionMatched, policy.versions)
        } catch (_: IncomparableVersionException) {
            return CheckOutcome.UnsupportedVersion
        }
        if (unselectable != null) {
            return CheckOutcome.NoCompatibleApk(unselectable, policy.apkSelection.diagnose(unselectable))
        }
        return if (eligible.isEmpty()) CheckOutcome.NoEligibleRelease else CheckOutcome.UpToDate
    }

    private fun compareStrict(left: GitHubRelease, right: GitHubRelease, versions: VersionPolicy): Int {
        val order = versions.compare(left.tag, right.tag, left.prerelease, right.prerelease)
            ?: throw IncomparableVersionException()
        if (order != 0) return order
        return compareValues(left.publishedAt, right.publishedAt).takeIf { it != 0 }
            ?: left.id.compareTo(right.id)
    }

    /** O(n) maximum selection that fails closed when candidates are mutually incomparable. */
    private fun selectHighest(releases: List<GitHubRelease>, versions: VersionPolicy): GitHubRelease? {
        if (releases.isEmpty()) return null
        var best = releases[0]
        for (index in 1 until releases.size) {
            val candidate = releases[index]
            if (compareStrict(candidate, best, versions) > 0) best = candidate
        }
        // Verify best is comparable with and >= every release (handles custom partial orders).
        for (release in releases) {
            if (release !== best && compareStrict(best, release, versions) < 0) {
                throw IncomparableVersionException()
            }
        }
        return best
    }

    /** Sorts descending while failing closed on an observed incomparable pair or ordering violation. */
    private fun sortDescendingStrict(releases: List<GitHubRelease>, versions: VersionPolicy): List<GitHubRelease> {
        if (releases.size <= 1) return releases
        return try {
            val sorted = releases.sortedWith { a, b -> compareStrict(b, a, versions) }
            // Adjacent check guarantees every neighbor is mutually comparable and non-increasing.
            for (index in 1 until sorted.size) {
                if (compareStrict(sorted[index - 1], sorted[index], versions) < 0) {
                    throw IncomparableVersionException()
                }
            }
            sorted
        } catch (_: IllegalArgumentException) {
            throw IncomparableVersionException()
        }
    }

    internal fun accepts(release: GitHubRelease, installed: String, policy: UpdatePolicy): Boolean {
        val channel = policy.versions.channel(release.tag, release.prerelease)
        val formalRelease = !release.prerelease &&
            (channel == ReleaseChannel.Release || channel == ReleaseChannel.Stable)
        return when (policy.channels) {
            ChannelPolicy.AllPublished -> true
            ChannelPolicy.StableOnly -> formalRelease
            ChannelPolicy.InstalledTrack -> when (policy.versions.channel(installed)) {
                ReleaseChannel.IntDev -> channel in INTDEV_TRACK || formalRelease
                ReleaseChannel.Alpha -> channel in ALPHA_TRACK || formalRelease
                ReleaseChannel.Beta -> channel in BETA_TRACK || formalRelease
                ReleaseChannel.Rc -> channel == ReleaseChannel.Rc || formalRelease
                ReleaseChannel.Release,
                ReleaseChannel.Stable,
                ReleaseChannel.PreRelease,
                ReleaseChannel.Unknown -> formalRelease
            }
        }
    }

    private val INTDEV_TRACK = setOf(ReleaseChannel.IntDev, ReleaseChannel.Alpha, ReleaseChannel.Beta, ReleaseChannel.Rc)
    private val ALPHA_TRACK = setOf(ReleaseChannel.Alpha, ReleaseChannel.Beta, ReleaseChannel.Rc)
    private val BETA_TRACK = setOf(ReleaseChannel.Beta, ReleaseChannel.Rc)
}
