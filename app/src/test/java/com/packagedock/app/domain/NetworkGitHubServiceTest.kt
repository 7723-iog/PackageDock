package com.packagedock.app.domain

import com.packagedock.app.data.github.GitHubRequestException
import com.packagedock.app.data.github.NetworkGitHubService
import com.packagedock.app.domain.model.AppErrorKind
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class NetworkGitHubServiceTest {
    private lateinit var server: MockWebServer
    private lateinit var service: NetworkGitHubService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        service = NetworkGitHubService(baseUrl = server.url("/").toString().toHttpUrl())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `maps search response and sends bearer token only to configured endpoint`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"items":[{"id":7,"name":"Demo","full_name":"alice/Demo","owner":{"login":"alice"},"description":"A demo","stargazers_count":42,"updated_at":"2026-12-01T10:00:00Z","default_branch":"main","html_url":"https://github.com/alice/Demo","license":{"spdx_id":"MIT","name":"MIT License"}}]}"""
            )
        )

        val items = service.searchRepositories("demo", "secret-token")

        assertEquals(1, items.size)
        assertEquals("alice/Demo", items.single().fullName)
        assertEquals(42, items.single().stars)
        assertEquals("MIT", items.single().licenseName)
        val request = server.takeRequest()
        assertEquals("Bearer secret-token", request.getHeader("Authorization"))
        assertEquals("demo", request.requestUrl?.queryParameter("q"))
    }

    @Test
    fun `maps primary rate limit to actionable error`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .addHeader("X-RateLimit-Remaining", "0")
                .addHeader("Retry-After", "60")
                .setBody("""{"message":"API rate limit exceeded"}""")
        )

        try {
            service.searchRepositories("demo", null)
            fail("Expected GitHubRequestException")
        } catch (error: GitHubRequestException) {
            assertEquals(AppErrorKind.RATE_LIMITED, error.error.kind)
            assertEquals(60L, error.error.retryAfterSeconds)
        }
    }

    @Test
    fun `maps invalid token to unauthorized`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))

        try {
            service.searchRepositories("demo", "bad")
            fail("Expected GitHubRequestException")
        } catch (error: GitHubRequestException) {
            assertEquals(AppErrorKind.UNAUTHORIZED, error.error.kind)
        }
    }
}
