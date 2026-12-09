package jp.linkserver.goldy

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GitHubReleaseClientTest {
    private val config = GoldyConfig(testRepository)
    private class Scripted(vararg responses: HttpResponse) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        val responses = ArrayDeque(responses.toList())
        override suspend fun execute(request: HttpRequest): HttpResponse { requests += request; return responses.removeFirst() }
    }

    @Test fun parserHandlesDraftNullNotesAndAssets() {
        val json = releaseJson("v2.0").put("body", JSONObject.NULL).put("assets", JSONArray().put(
            JSONObject().put("id", 10).put("name", "app.apk")
                .put("browser_download_url", testRepository.url + "/releases/download/v2.0/app.apk")
                .put("size", 1024).put("digest", "sha256:unverified-metadata")))
        val body = JSONArray().put(releaseJson("v9.0", draft = true)).put(json).toString()
        val release = GitHubReleaseParser.parse(testRepository, body).single()
        assertEquals("", release.notes)
        assertEquals(1024L, release.assets.single().size)
        assertEquals("sha256:unverified-metadata", release.assets.single().digest)
    }

    @Test fun blankTagNeverFallsBackToNameAndInvalidResponseFailsClosed() {
        val json = releaseJson("").put("name", "v2.0").put("html_url", testRepository.url + "/releases/tag/v2.0")
        assertTrue(GitHubReleaseParser.parse(testRepository, JSONArray().put(json).toString()).isEmpty())
        for (body in listOf("not json", "{}", "[{}]",
            JSONArray().put(releaseJson("v2.0").put("html_url", "https://evil.example/release")).toString())) {
            assertThrows(GitHubException::class.java) { GitHubReleaseParser.parse(testRepository, body) }
        }
    }

    @Test fun paginationEtagAndDeduplication() = runTest {
        val next = "https://api.github.com/repos/owner/app/releases?per_page=100&page=2"
        val transport = Scripted(
            HttpResponse(200, response("v2.0"), mapOf("ETag" to "p1", "Link" to "<$next>; rel=\"next\"")),
            HttpResponse(200, response("v1.5", "v2.0"), mapOf("ETag" to "p2")),
            HttpResponse(304, ""), HttpResponse(304, "")
        )
        val client = GitHubReleaseClient(config, transport) { 0 }
        assertEquals(listOf("v2.0", "v1.5"), client.fetch().releases.map { it.tag })
        assertTrue(client.fetch().complete)
        assertEquals("p1", transport.requests[2].headers["If-None-Match"])
        assertEquals("p2", transport.requests[3].headers["If-None-Match"])
        assertEquals("Goldy/0.1.0", transport.requests.first().headers["User-Agent"])
    }

    @Test fun malformedLinkOrChanged304CannotSilentlyEndPagination() = runTest {
        val url = "https://api.github.com/repos/owner/app/releases?per_page=100&page=2"
        for (header in listOf("invalid", "<$url>; rel=", "<$url>; rel=\"prev\", broken")) {
            val client = GitHubReleaseClient(config, Scripted(HttpResponse(200, "[]", mapOf("Link" to header)))) { 0 }
            try { client.fetch(); fail("Invalid Link must not produce a complete catalog") }
            catch (e: GitHubException) { assertEquals(GoldyError.InvalidResponse, e.error) }
        }
        val transport = Scripted(HttpResponse(200, "[]", mapOf("ETag" to "one")),
            HttpResponse(304, "", mapOf("Link" to "<$url>; rel=\"NEXT\"")),
            HttpResponse(200, response("v2.0")))
        val client = GitHubReleaseClient(config, transport) { 0 }
        assertTrue(client.fetch().releases.isEmpty())
        assertEquals("v2.0", client.fetch().releases.single().tag)
        assertEquals(url, transport.requests.last().url)
    }

    @Test fun truncatedCatalogIsMarkedIncomplete() = runTest {
        val transport = Scripted(HttpResponse(200, response("v2.0"),
            mapOf("Link" to "<https://api.github.com/repos/owner/app/releases?per_page=100&page=2>; rel=\"next\"")))
        val singlePage = UpdatePolicies.Standard.copy(id = "single-page", feed = ReleaseFeed.ListReleases(100, 1))
        val client = GitHubReleaseClient(config.copy(policy = singlePage), transport) { 0 }
        assertFalse(client.fetch().complete)
        assertEquals(1, transport.requests.size)
    }

    @Test fun numericLinksUseConfiguredRepositoryEvenOnEmptyPagesAnd304() = runTest {
        val page2 = "https://api.github.com/repositories/1228969196/releases?per_page=100&page=2"
        val page3 = "https://api.github.com/repositories/999999999/releases?page=3&per_page=100"
        val transport = Scripted(
            HttpResponse(200, response("v3.0"), mapOf("ETag" to "a", "Link" to "<$page2>; rel=\"next\"")),
            HttpResponse(200, "[]", mapOf("ETag" to "b", "Link" to "<$page3>; rel=\"next\"")),
            HttpResponse(200, response("v1.0"), mapOf("ETag" to "c")),
            HttpResponse(304, ""), HttpResponse(304, ""), HttpResponse(304, "")
        )
        val client = GitHubReleaseClient(config, transport) { 0 }
        repeat(2) {
            val catalog = client.fetch()
            assertTrue(catalog.complete)
            assertEquals(listOf("v3.0", "v1.0"), catalog.releases.map { it.tag })
        }
        val expected = (1..3).map { "${testRepository.apiUrl}?per_page=100&page=$it" }
        assertEquals(expected + expected, transport.requests.map { it.url })

        // Releases from another repository returned on page 2 are rejected by parser URL checks.
        val foreignBody = JSONArray().put(
            releaseJson("v2.0").put("html_url", "https://github.com/other/repo/releases/tag/v2.0")
        ).toString()
        val foreignTransport = Scripted(
            HttpResponse(200, response("v3.0"), mapOf("Link" to "<$page2>; rel=\"next\"")),
            HttpResponse(200, foreignBody)
        )
        try { GitHubReleaseClient(config, foreignTransport) { 0 }.fetch(); fail("Expected InvalidResponse") }
        catch (error: GitHubException) { assertEquals(GoldyError.InvalidResponse, error.error) }
    }

    @Test fun untrustedPaginationAndRedirectsAreRejected() = runTest {
        val invalid = listOf("https://api.github.com/repositories/123/releases?per_page=100&page=9",
            "https://api.github.com/repos/owner/app/releases?page=1&per_page=100",
            "http://api.github.com/repos/owner/app/releases?per_page=100&page=2",
            "https://api.github.com.evil.example/next", "https://api.github.com/repos/other/app/releases?per_page=100&page=2",
            "https://api.github.com/repositories/0/releases?per_page=100&page=2",
            "https://api.github.com/repositories/abc/releases?per_page=100&page=2",
            "https://api.github.com/repositories/123/tags?per_page=100&page=2",
            "https://api.github.com/repos/owner/app/releases?per_page=100&page=2&token=secret",
            "https://api.github.com/repos/owner/app/releases?per_page=30&page=2")
        for (url in invalid) {
            val transport = Scripted(HttpResponse(200, response("v2.0"), mapOf("Link" to "<$url>; rel=\"next\"")))
            try { GitHubReleaseClient(config, transport) { 0 }.fetch(); fail(url) }
            catch (error: GitHubException) { assertEquals(GoldyError.InvalidUrl, error.error) }
            assertEquals(1, transport.requests.size)
        }
        try { GitHubReleaseClient(config, Scripted(HttpResponse(302, ""))) { 0 }.fetch(); fail() }
        catch (error: GitHubException) { assertEquals(GoldyError.InvalidUrl, error.error) }
    }

    @Test fun httpRateLimitAndNetworkFailuresAreTyped() = runTest {
        for (status in listOf(404, 500, 403, 429)) {
            try {
                GitHubReleaseClient(config, Scripted(HttpResponse(status, "", mapOf("Retry-After" to "60")))) { 1000 }.fetch()
                fail()
            } catch (error: GitHubException) {
                assertEquals(GoldyError.Http(status, if (status == 403 || status == 429) 61000 else null), error.error)
            }
        }
        try { GitHubReleaseClient(config, HttpTransport { throw IOException() }) { 0 }.fetch(); fail() }
        catch (error: GitHubException) { assertEquals(GoldyError.Network, error.error) }
    }

    @Test fun responseBoundsAndUnsolicited304AreRejected() = runTest {
        for (transport in listOf(Scripted(HttpResponse(200, response("v1.0"))), Scripted(HttpResponse(304, "")))) {
            try { GitHubReleaseClient(config.copy(maxResponseBytes = 8), transport) { 0 }.fetch(); fail() }
            catch (error: GitHubException) { assertEquals(GoldyError.InvalidResponse, error.error) }
        }
    }

    @Test fun cancellationIsNotConvertedIntoNetworkFailure() = runTest {
        try {
            GitHubReleaseClient(config, HttpTransport { throw kotlinx.coroutines.CancellationException("cancel") }) { 0 }.fetch()
            fail()
        } catch (_: kotlinx.coroutines.CancellationException) { }
    }

    @Test fun repositoryUrlParsingRejectsLookalikesAndTraversal() {
        assertEquals(testRepository, GitHubRepository.fromUrl("https://github.com/owner/app/releases"))
        for (url in listOf("https://github.com.evil.example/owner/app", "https://evil/github.com/owner/app",
            "http://github.com/owner/app", "https://user@github.com/owner/app",
            "https://github.com/owner/app/../other", "https://github.com/owner/app?token=x",
            "https://github.com/owner/app/releases/download/%2e%2e/x.apk")) {
            assertThrows(IllegalArgumentException::class.java) { GitHubRepository.fromUrl(url) }
        }
    }
}
