package com.azzahid.jezail

import android.content.Context
import android.util.Log
import com.azzahid.jezail.core.api.authBypassPaths
import com.azzahid.jezail.core.api.configureRouting
import com.azzahid.jezail.core.api.configureServer
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P0.7 a: the real route tree behind the real `AuthPlugin`. Every route the server registers is requested with no
 * credentials; only the exact bypass paths may answer, everything else must be refused (401 for `/api`, a redirect to
 * the pairing page elsewhere) before any handler runs. Registering a route under a new open path fails this test.
 */
class AllRoutesRequireAuthTest {

    private val field = JezailApp::class.java.getDeclaredField("appContext").apply { isAccessible = true }
    private var previousContext: Any? = null

    @Before
    fun setup() {
        // Static asset providers read JezailApp.appContext when the routes are registered; no asset is ever served here.
        previousContext = runCatching { field.get(null) }.getOrNull()
        val context = mockk<Context>()
        every { context.assets } throws java.io.IOException("no assets in unit tests")
        field.set(null, context)
        mockkStatic(Log::class)
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @After
    fun teardown() {
        field.set(null, previousContext)
        unmockkStatic(Log::class)
    }

    private data class Endpoint(val method: HttpMethod, val path: String)

    /** Every (method, concrete path) the router can match; parameters and tail wildcards become a literal `x`. */
    private fun endpoints(node: RoutingNode, segments: List<String> = emptyList()): List<Endpoint> {
        val selector = node.selector
        val here = when (selector) {
            is PathSegmentConstantRouteSelector -> segments + selector.value
            is HttpMethodRouteSelector -> segments
            else -> if (selector.toString().startsWith("{")) segments + "x" else segments
        }
        val own = if (selector is HttpMethodRouteSelector) listOf(Endpoint(selector.method, "/" + here.filter { it.isNotEmpty() }.joinToString("/"))) else emptyList()
        return own + node.children.flatMap { endpoints(it, here) }
    }

    @Test
    fun everyRegisteredRouteRefusesAnUnauthenticatedCallerExceptTheBypassPaths() = testApplication {
        lateinit var found: List<Endpoint>
        application {
            configureServer()
            configureRouting()
            found = endpoints(routing { })
        }
        startApplication() // the application block runs lazily; the route tree exists only after it has run
        val client = createClient { followRedirects = false }
        val endpoints = found.filter { it.method != HttpMethod.Options && it.method != HttpMethod.Head }.distinct()
        assertTrue("route enumeration found only ${endpoints.size} endpoints", endpoints.size >= 25)
        assertTrue(endpoints.any { it.path.startsWith("/api/frida") })
        assertTrue(endpoints.any { it.path.startsWith("/api/mcp") || it.path.startsWith("/mcp") })
        // Frida lifecycle actions are POST; GET remains only for the pinned web UI release, which still sends GET.
        for (action in listOf("start", "stop", "install", "update")) {
            assertTrue("POST /api/frida/$action", Endpoint(HttpMethod.Post, "/api/frida/$action") in endpoints)
            assertTrue("GET /api/frida/$action (legacy UI)", Endpoint(HttpMethod.Get, "/api/frida/$action") in endpoints)
        }

        val open = mutableListOf<String>()
        for (endpoint in endpoints) {
            if (endpoint.path in authBypassPaths) continue
            val response = client.request(endpoint.path) { method = endpoint.method }
            val refused = if (endpoint.path.startsWith("/api/")) response.status == HttpStatusCode.Unauthorized
            else response.status == HttpStatusCode.Found && response.headers["Location"] == "/pair"
            if (!refused) open += "${endpoint.method.value} ${endpoint.path} -> ${response.status}"
        }
        assertEquals("routes reachable without credentials: $open", emptyList<String>(), open)
    }

    @Test
    fun theBypassPathsAreExactlyThePairingEndpointAndLiveness() {
        assertEquals(setOf("/pair", "/api/status"), authBypassPaths)
    }

    @Test
    fun lookalikePathsAndOtherMethodsOnBypassPathsStayClosed() = testApplication {
        application { configureServer(); configureRouting() }
        val client = createClient { followRedirects = false }
        for (path in listOf("/pair/", "/pair/x", "/api/status/", "/api/status/x", "/api/statu", "/api//status", "/api/../api/frida/start")) {
            val response = client.request(path)
            assertTrue("$path -> ${response.status}", response.status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Found, HttpStatusCode.NotFound))
            assertTrue("$path must not be served: ${response.status}", response.status != HttpStatusCode.OK)
        }
        val post = client.request("/api/status") { method = HttpMethod.Post }
        assertTrue("POST /api/status -> ${post.status}", post.status != HttpStatusCode.OK)
    }

    @Test
    fun foreignOriginsAreRefusedOnEveryKindOfRequestEvenWithoutNeedingAToken() = testApplication {
        application { configureServer(); configureRouting() }
        val client = createClient { followRedirects = false }
        for (origin in listOf("https://evil.example", "http://localhost:9999", "null", "http://attacker.test")) {
            for ((method, path) in listOf(
                HttpMethod.Get to "/api/status", HttpMethod.Get to "/pair", HttpMethod.Post to "/pair",
                HttpMethod.Get to "/api/frida/start", HttpMethod.Options to "/api/frida/start",
                HttpMethod.Post to "/api/device/reboot", HttpMethod.Get to "/index.html"
            )) {
                val response = client.request(path) {
                    this.method = method
                    header(HttpHeaders.Origin, origin)
                    if (method == HttpMethod.Options) {
                        header(HttpHeaders.AccessControlRequestMethod, "POST")
                        header(HttpHeaders.AccessControlRequestHeaders, "authorization")
                    }
                }
                assertEquals("${method.value} $path from $origin", HttpStatusCode.Forbidden, response.status)
                assertTrue("a refusal must not grant cross-origin access", response.headers[HttpHeaders.AccessControlAllowOrigin] == null)
            }
        }
    }

    @Test
    fun noResponseOffersCrossOriginAccess() = testApplication {
        application { configureServer(); configureRouting() }
        val client = createClient { followRedirects = false }
        for (path in listOf("/api/status", "/api/frida/start", "/pair", "/index.html")) {
            val response = client.request(path)
            assertTrue(path, response.headers[HttpHeaders.AccessControlAllowOrigin] == null)
            assertTrue(path, response.headers[HttpHeaders.AccessControlAllowCredentials] == null)
        }
    }
}
