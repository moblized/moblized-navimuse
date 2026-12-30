package app.navimuse

import app.navimuse.net.NavidromeApi
import app.navimuse.net.NavidromeLibrary
import app.navimuse.net.NavidromeNative
import app.navimuse.net.NewAccount
import app.navimuse.net.SafetyGuard
import app.navimuse.net.ServerLogin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Random

class NavidromeAccountsTest {
    private val server = MockWebServer()

    @Before
    fun start() {
        SafetyGuard.withdrawAccountCreate()
        server.start()
    }

    @After
    fun stop() {
        SafetyGuard.withdrawAccountCreate()
        server.shutdown()
    }

    private fun native() = NavidromeNative(OkHttpClient(), ServerLogin(server.url("/").toString(), "boss", "pw", "salt"))

    @Test
    fun aNewAccountIsSentLikeNavidromesOwnPage() {
        val o = NavidromeApi.newUser(NewAccount(" sam ", "secret", ""), listOf(1, 2))
        assertEquals("sam", o.getString("userName"))
        assertEquals("sam", o.getString("name"))
        assertEquals("secret", o.getString("password"))
        assertFalse(o.getBoolean("isAdmin"))
        assertEquals(2, o.getJSONArray("libraryIds").length())
        val admin = NavidromeApi.newUser(NewAccount("kim", "pw", "Kim Lee", isAdmin = true), listOf(1))
        assertEquals("Kim Lee", admin.getString("name"))
        assertTrue(admin.getBoolean("isAdmin"))
        assertFalse("an admin sees every library anyway", admin.has("libraryIds"))
        assertEquals("""{"libraryIds":[3,4]}""", NavidromeApi.libraryIds(listOf(3, 4)).toString())
    }

    @Test
    fun aBadAccountIsCaughtBeforeItsSent() {
        assertEquals("Give it a username.", NavidromeApi.check(NewAccount(" ", "pw")))
        assertEquals("A username can't have spaces.", NavidromeApi.check(NewAccount("sam lee", "pw")))
        assertEquals("Give it a password.", NavidromeApi.check(NewAccount("sam", "")))
        assertNull(NavidromeApi.check(NewAccount("sam", "pw")))
    }

    @Test
    fun answersAreRead() {
        assertEquals("u-1", NavidromeApi.id("""{"id":"u-1","userName":"sam"}"""))
        assertNull(NavidromeApi.id("""{"userName":"sam"}"""))
        assertNull(NavidromeApi.id("not json"))
        assertEquals(
            listOf(NavidromeLibrary(1, "Music"), NavidromeLibrary(2, "Library 2")),
            NavidromeApi.libraries("""[{"id":1,"name":"Music"},{"id":2},{"name":"no id"}]"""),
        )
        assertEquals(emptyList<NavidromeLibrary>(), NavidromeApi.libraries("{}"))
        assertEquals("That username is taken.", NavidromeApi.problem("""{"errors":{"userName":"ra.validation.unique"}}"""))
        assertEquals("That password won't do.", NavidromeApi.problem("""{"errors":{"password":"ra.validation.required"}}"""))
        assertEquals("nope", NavidromeApi.problem("""{"error":"nope"}"""))
        assertNull(NavidromeApi.problem("<html>"))
    }

    @Test
    fun aMadeUpPasswordIsEasyToRead() {
        val p = NavidromeApi.makePassword(Random(7))
        assertTrue(p, Regex("[a-zA-Z2-9]{4}-[a-zA-Z2-9]{4}-[a-zA-Z2-9]{4}").matches(p))
        assertFalse(p.any { it in "0O1lI" })
        assertTrue(NavidromeApi.makePassword(Random(1)) != NavidromeApi.makePassword(Random(2)))
    }

    @Test
    fun anAdminCreatesAnAccountWithEveryLibrary() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"token":"t1","isAdmin":true}"""))
        server.enqueue(MockResponse().setBody("""[{"id":1,"name":"Music"},{"id":2,"name":"Kids"}]"""))
        server.enqueue(MockResponse().setBody("""{"id":"new-1"}"""))
        server.enqueue(MockResponse().setBody("{}"))
        SafetyGuard.permitAccountCreate()
        assertEquals("new-1", native().createAccount(NewAccount("sam", "secret", "Sam")))
        assertEquals("/auth/login", server.takeRequest().path)
        val libs = server.takeRequest()
        assertEquals("GET /api/library", "${libs.method} ${libs.path}")
        assertEquals("Bearer t1", libs.getHeader("X-ND-Authorization"))
        val create = server.takeRequest()
        assertEquals("POST /api/user", "${create.method} ${create.path}")
        val body = JSONObject(create.body.readUtf8())
        assertEquals("sam", body.getString("userName"))
        assertEquals("Sam", body.getString("name"))
        val grant = server.takeRequest()
        assertEquals("PUT /api/user/new-1/library", "${grant.method} ${grant.path}")
        assertEquals("""{"libraryIds":[1,2]}""", grant.body.readUtf8())
    }

    @Test
    fun aServerWithOneLibraryNeedsNoGrant() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"token":"t1","isAdmin":true}"""))
        server.enqueue(MockResponse().setBody("""{"id":"new-2"}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        SafetyGuard.permitAccountCreate()
        assertEquals("new-2", native().createAccount(NewAccount("sam", "secret"), listOf(1)))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun aTakenUsernameSaysSo() {
        server.enqueue(MockResponse().setBody("""{"token":"t1","isAdmin":true}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errors":{"userName":"ra.validation.unique"}}"""))
        SafetyGuard.permitAccountCreate()
        try {
            runBlocking { native().createAccount(NewAccount("sam", "secret", isAdmin = true)) }
            fail("made a second sam")
        } catch (e: IOException) {
            assertEquals("That username is taken.", e.message)
            assertFalse(e is NavidromeNative.PartlyMadeException)
        }
    }

    @Test
    fun aGrantThatFailsStillSaysTheAccountWasMade() {
        server.enqueue(MockResponse().setBody("""{"token":"t1","isAdmin":true}"""))
        server.enqueue(MockResponse().setBody("""{"id":"new-3"}"""))
        server.enqueue(MockResponse().setResponseCode(500))
        SafetyGuard.permitAccountCreate()
        try {
            runBlocking { native().createAccount(NewAccount("sam", "secret"), listOf(1, 2)) }
            fail("no error")
        } catch (e: NavidromeNative.PartlyMadeException) {
            assertTrue(e.message!!.contains("was made"))
        }
    }

    @Test
    fun onlyAnAdminCanCreate() {
        server.enqueue(MockResponse().setBody("""{"token":"t1","isAdmin":false}"""))
        SafetyGuard.permitAccountCreate()
        try {
            runBlocking { native().createAccount(NewAccount("sam", "secret")) }
            fail("a regular account made one")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("admin"))
        }
        assertEquals("nothing but the sign-in was sent", 1, server.requestCount)
    }

    @Test
    fun noCreateWithoutConfirming() {
        server.enqueue(MockResponse().setBody("""{"token":"t1","isAdmin":true}"""))
        try {
            runBlocking { native().createAccount(NewAccount("sam", "secret", isAdmin = true)) }
            fail("created without confirming")
        } catch (e: Exception) {
            assertTrue(e is app.navimuse.net.BlockedRequestException)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun theListOfAccountsIsReadByUsername() {
        val json = """[{"id":"1","userName":"sam","name":"Sam","isAdmin":false},{"id":"2","userName":"Anna"},{"id":"3"}]"""
        assertEquals(listOf("Anna", "sam"), NavidromeApi.userNames(json))
        assertEquals(emptyList<String>(), NavidromeApi.userNames("[]"))
    }
}
