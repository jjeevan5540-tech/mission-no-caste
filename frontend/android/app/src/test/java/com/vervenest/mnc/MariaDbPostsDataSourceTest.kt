package com.vervenest.mnc

import com.vervenest.mnc.data.CommentEntity
import com.vervenest.mnc.data.MariaDbApiConfig
import com.vervenest.mnc.data.MariaDbPostsDataSource
import com.vervenest.mnc.data.PostEntity
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MariaDbPostsDataSourceTest {

    private fun buildMockClient(
        handler: (Request, String) -> Pair<Int, String>
    ): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val request = chain.request()
            val bodyText = request.body?.let { body ->
                val buffer = Buffer()
                body.writeTo(buffer)
                buffer.readUtf8()
            }.orEmpty()
            val (code, responseBody) = handler(request, bodyText)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code in 200..299) "OK" else "Error")
                .body(responseBody.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    @Test
    fun configValidation_acceptsHttpsAndEmulatorLoopback_rejectsPhpMyAdminAndPlaceholders() {
        assertTrue(MariaDbApiConfig("https://api.example.org/mission-api", "secret").isValid)
        assertTrue(MariaDbApiConfig("https://example.com:8080/mission-api", "secret").isValid)

        assertFalse(MariaDbApiConfig("", "").isValid)
        assertFalse(MariaDbApiConfig("MARIADB_API_BASE_URL_PLACEHOLDER", "").isValid)
        assertFalse(MariaDbApiConfig("http://127.0.0.1/phpmyadmin/index.php", "").isValid)
        assertFalse(MariaDbApiConfig("https://example.org/phpmyadmin/index.php", "").isValid)
        assertFalse(MariaDbApiConfig("http://localhost/mission-api", "").isValid)
        assertFalse(MariaDbApiConfig("http://api.example.org/mission-api", "").isValid)
    }

    @Test
    fun fetchLatestPosts_parsesAndSortsDescending() = runTest {
        var capturedUrl = ""
        val client = buildMockClient { req, _ ->
            capturedUrl = req.url.toString()
            200 to """
                {
                  "posts": [
                    {
                      "id": "p-older",
                      "type": "POST",
                      "authorName": "Jeevan",
                      "title": "Older",
                      "content": "First",
                      "imageUrl": "https://ik.imagekit.io/e4ospls4j/a.jpg",
                      "likesCount": 2,
                      "commentsCount": 1,
                      "createdAtMillis": 1000
                    },
                    {
                      "id": "p-newer",
                      "type": "STORY",
                      "authorName": "Jeevan",
                      "title": "Newer",
                      "content": "Second",
                      "videoUrl": "https://ik.imagekit.io/e4ospls4j/v.mp4",
                      "likesCount": 7,
                      "commentsCount": 3,
                      "createdAtMillis": 5000
                    }
                  ]
                }
            """.trimIndent()
        }

        val dataSource = MariaDbPostsDataSource(
            config = MariaDbApiConfig("https://api.example.org/mission-api/", "token-123"),
            httpClient = client
        )

        val result = dataSource.fetchLatestPostsFromServer(limit = 40)
        assertTrue(result.isSuccess)
        assertEquals("https://api.example.org/mission-api/posts?limit=40", capturedUrl)
        val posts = result.getOrThrow()
        assertEquals(2, posts.size)
        assertEquals("p-newer", posts[0].id)
        assertEquals("STORY", posts[0].type)
        assertEquals("p-older", posts[1].id)
    }

    @Test
    fun publishAndDeletePost_sendAdminBearerHeader() = runTest {
        val headersSeen = mutableListOf<String?>()
        val methodsSeen = mutableListOf<String>()
        val client = buildMockClient { req, _ ->
            headersSeen += req.header("Authorization")
            methodsSeen += "${req.method} ${req.url.encodedPath}"
            when (req.method) {
                "POST" -> 201 to """{"id":"post-uuid-42"}"""
                "DELETE" -> 200 to """{"ok":true}"""
                else -> 404 to """{"error":"not found"}"""
            }
        }

        val dataSource = MariaDbPostsDataSource(
            config = MariaDbApiConfig("https://api.example.org/mission-api", "admin-secret-xyz"),
            httpClient = client
        )

        val post = PostEntity(
            type = "POST",
            authorName = "Jeevan",
            authorTitle = "Organizer",
            title = "Unity Rally",
            content = "Community update",
            category = "Community",
            imageUrl = "https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/poster_1234567890abcdef.jpg"
        )
        val publishResult = dataSource.publishPost(post)
        assertEquals("post-uuid-42", publishResult.getOrThrow())

        val deleteResult = dataSource.deletePost("post-uuid-42")
        assertTrue(deleteResult.isSuccess)

        assertEquals(listOf("Bearer admin-secret-xyz", "Bearer admin-secret-xyz"), headersSeen)
        assertEquals(
            listOf("POST /mission-api/posts", "DELETE /mission-api/posts/post-uuid-42"),
            methodsSeen
        )
    }

    @Test
    fun likesCommentsAndUsers_matchApiContractAndPrivacyRules() = runTest {
        val requests = mutableListOf<Triple<String, String?, String>>()
        val client = buildMockClient { req, body ->
            requests += Triple("${req.method} ${req.url.encodedPath}", req.header("Authorization"), body)
            when {
                req.url.encodedPath.endsWith("/likes") -> 200 to """{"ok":true}"""
                req.url.encodedPath.endsWith("/comments-count") -> 200 to """{"ok":true}"""
                req.method == "POST" && req.url.encodedPath.endsWith("/comments") -> 201 to """{"id":"c-99"}"""
                req.method == "GET" && req.url.encodedPath.endsWith("/comments") -> 200 to """
                    {"comments":[{"id":"c-99","authorName":"Asha","commentText":"Great work","createdAtMillis":2000}]}
                """.trimIndent()
                req.method == "DELETE" && req.url.encodedPath.contains("/comments/") -> 200 to """{"ok":true}"""
                req.url.encodedPath.endsWith("/users") -> 201 to """{"id":"9876543210","saved":true}"""
                else -> 404 to """{"error":"unknown"}"""
            }
        }

        val dataSource = MariaDbPostsDataSource(
            config = MariaDbApiConfig("https://api.example.org/mission-api", "admin-token"),
            httpClient = client
        )

        assertTrue(dataSource.updateLikesCount("p1", 11).isSuccess)
        assertTrue(dataSource.updateCommentsCount("p1", 4).isSuccess)

        val commentRes = dataSource.publishComment(
            postRemoteId = "p1",
            comment = CommentEntity(
                postId = 1L,
                authorName = "Asha",
                authorPhone = "9876543210",
                commentText = "Great work"
            ),
            parentRemoteId = ""
        )
        assertEquals("c-99", commentRes.getOrThrow())

        val fetchedComments = dataSource.fetchCommentsForPost("p1", 50).getOrThrow()
        assertEquals(1, fetchedComments.size)
        assertEquals("Asha", fetchedComments[0].authorName)

        assertTrue(dataSource.deleteComment("p1", "c-99").isSuccess)

        val userRes = dataSource.saveUserContact("Asha Devi", "+91 98765-43210")
        assertEquals("919876543210", userRes.getOrThrow())

        // Public endpoints do not send admin Bearer token; DELETE comment does
        assertNull(requests[0].second)
        assertNull(requests[1].second)
        assertNull(requests[2].second)
        assertFalse(requests[2].third.contains("phoneNumber"))
        assertEquals("Bearer admin-token", requests[4].second)
        assertNull(requests[5].second)
        assertTrue(requests[5].third.contains("919876543210"))
    }
}
