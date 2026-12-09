package jp.linkserver.goldy

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ApkIdentityFixtureTest {
    @Test fun everyObservedPublicApkKeepsItsIdentity() {
        val fixture = JSONObject(javaClass.getResource("/release-apk-identity.json")!!.readText()).getJSONArray("observations")
        assertEquals(28, fixture.length())
        for (i in 0 until fixture.length()) {
            val row = fixture.getJSONObject(i)
            val release = release(row.getString("tag"))
            val apk = ApkMetadata(row.getString("packageName"), row.getString("versionName"), row.getLong("versionCode"), ApkSigners(setOf("a".repeat(64)), false))
            assertTrue(row.getString("tag"), ApkVersionBindings.Published.matches(release, apk))
            for (name in listOf(apk.versionName + "_rev0", apk.versionName.replace("Release", "Stable"), apk.versionName + "-123", apk.versionName + ".0"))
                if (name != apk.versionName) assertFalse(name, ApkVersionBindings.Published.matches(release, apk.copy(versionName = name)))
        }
    }
    @Test fun exactPublishedSuffixesAreAcceptedWithoutChannelWhitelistAndAliasesFailClosed() {
        for ((tag, name) in listOf("v2.1.0-Stable" to "2.1.0-Stable", "v2.1.0-IntDev" to "2.1.0-IntDev", "v2.1.0-Release_rev0" to "2.1.0-Release_rev0", "v2.1.0-Release-123" to "2.1.0-Release-123")) {
            assertTrue(tag, ApkVersionBindings.Published.matches(release(tag), ApkMetadata("app", name, 1, ApkSigners(emptySet(), false))))
        }
        for (tag in listOf("glyphbarty_v210release", "scheduler_210")) {
            assertFalse(tag, ApkVersionBindings.Published.matches(release(tag), ApkMetadata("app", "2.1.0-Release", 1, ApkSigners(emptySet(), false))))
        }
    }
}
