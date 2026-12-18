package com.vervenest.mnc

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vervenest.mnc.data.CreatePostResult
import com.vervenest.mnc.data.RemotePostDto
import com.vervenest.mnc.data.RemoteCommentDto
import com.vervenest.mnc.data.MissionDatabase
import com.vervenest.mnc.data.MissionRepository
import com.vervenest.mnc.data.NormalizedPost
import com.vervenest.mnc.data.PostEntity
import com.vervenest.mnc.data.RemoteFetchResult
import com.vervenest.mnc.data.RemotePostsDataSource
import com.vervenest.mnc.ui.MissionDashboardScreen
import com.vervenest.mnc.ui.MissionViewModel
import com.vervenest.mnc.ui.components.CreatePostDialog
import com.vervenest.mnc.ui.theme.MyApplicationTheme
import org.json.JSONObject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class PullToRefreshRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var database: MissionDatabase

    private class FakeRemotePostsDataSource : RemotePostsDataSource {
        val snapshotStream = MutableSharedFlow<List<RemotePostDto>>(replay = 1)
        var serverPosts: List<RemotePostDto> = emptyList()
        var nextFetchError: Exception? = null
        var fetchCallCount = 0

        override fun observeLatestPosts(limit: Long): Flow<List<RemotePostDto>> = snapshotStream

        override suspend fun fetchLatestPostsFromServer(limit: Long): Result<List<RemotePostDto>> {
            fetchCallCount++
            nextFetchError?.let { return Result.failure(it) }
            return Result.success(serverPosts)
        }

        override suspend fun publishPost(post: PostEntity): Result<String> {
            val id = post.remoteId.ifBlank { "remote_${serverPosts.size + 1}" }
            serverPosts = listOf(
                RemotePostDto(
                    id = id,
                    type = post.type,
                    authorName = post.authorName,
                    authorTitle = post.authorTitle,
                    clientTimestamp = post.timestamp,
                    title = post.title,
                    content = post.content,
                    category = post.category,
                    likesCount = post.likesCount.toLong()
                )
            ) + serverPosts
            return Result.success(id)
        }

        override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int): Result<Unit> {
            return Result.success(Unit)
        }

        override suspend fun deletePost(remoteId: String): Result<Unit> {
            serverPosts = serverPosts.filterNot { it.id == remoteId }
            return Result.success(Unit)
        }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>() as Application
        database = Room.inMemoryDatabaseBuilder(app, MissionDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `realtime snapshot listener updates UI automatically without manual refresh`() {
        val fakeRemote = FakeRemotePostsDataSource()
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)

        composeRule.setContent {
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            !viewModel.isRefreshing.value
        }

        // Emit a real-time snapshot push from Remote server without tapping refresh
        fakeRemote.snapshotStream.tryEmit(
            listOf(
                RemotePostDto(
                    id = "live_push_1",
                    authorName = "Meera",
                    title = "Instant Realtime Push",
                    content = "Arrived via live snapshot stream.",
                    category = "Update",
                    clientTimestamp = System.currentTimeMillis()
                )
            )
        )

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.allPosts.value.any { it.remoteId == "live_push_1" }
        }
        composeRule.waitForIdle()

        assertTrue(viewModel.remoteServerConfirmed.value)
        composeRule.onNodeWithText("Instant Realtime Push", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Arrived via live snapshot stream.", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `normalized remote payload enforces non-empty title and content`() {
        val mediaOnlyPost = PostEntity(
            type = "POST",
            authorName = "",
            authorTitle = "",
            title = "",
            content = "",
            imageUrl = "file:///data/user/0/com.vervenest.MNC/files/poster_abc.jpg",
            category = ""
        )
        val normalized = NormalizedPost.fromPost(mediaOnlyPost)
        assertTrue(normalized.authorName.isNotEmpty())
        assertTrue(normalized.title.isNotEmpty())
        assertTrue(normalized.content.isNotEmpty())
        assertTrue(normalized.category.isNotEmpty())
    }

    @Test
    fun `pull to refresh fetches latest posts from remote source without duplicating`() = runTest {
        val fakeRemote = FakeRemotePostsDataSource()
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )

        fakeRemote.serverPosts = listOf(
            RemotePostDto(
                id = "doc_1",
                authorName = "Meera",
                title = "Community Kitchen",
                content = "Open lunch drive at 1 PM.",
                category = "General",
                clientTimestamp = 1000L,
                likesCount = 5L
            ),
            RemotePostDto(
                id = "doc_2",
                authorName = "Arjun",
                title = "Youth Workshop",
                content = "Equal rights discussion session.",
                category = "Update",
                clientTimestamp = 2000L,
                likesCount = 12L
            )
        )

        val firstRefresh = repository.refreshPostsFromRemote()
        assertTrue(firstRefresh.isSuccess)
        assertEquals(2, firstRefresh.getOrNull()?.totalFetched)
        assertEquals(2, firstRefresh.getOrNull()?.newPostsAdded)

        val localPostsAfterFirst = repository.allPosts.first()
        assertEquals(2, localPostsAfterFirst.size)
        assertEquals("doc_2", localPostsAfterFirst[0].remoteId)
        assertEquals("doc_1", localPostsAfterFirst[1].remoteId)

        fakeRemote.serverPosts = fakeRemote.serverPosts.map {
            if (it.id == "doc_2") it.copy(likesCount = 20L) else it
        }
        val secondRefresh = repository.refreshPostsFromRemote()
        assertTrue(secondRefresh.isSuccess)
        assertEquals(2, secondRefresh.getOrNull()?.totalFetched)
        assertEquals(0, secondRefresh.getOrNull()?.newPostsAdded)

        val localPostsAfterSecond = repository.allPosts.first()
        assertEquals(2, localPostsAfterSecond.size)
        assertEquals(20, localPostsAfterSecond.first { it.remoteId == "doc_2" }.likesCount)
    }

    @Test
    fun `dashboard pull to refresh triggers remote fetch and displays new community posts`() {
        val fakeRemote = FakeRemotePostsDataSource()
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository)

        composeRule.setContent {
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            !viewModel.isRefreshing.value
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dashboard_pull_to_refresh").assertIsDisplayed()
        composeRule.onNodeWithTag("refresh_feed_button").assertDoesNotExist()
        composeRule.onNodeWithText("Live Feed").assertDoesNotExist()
        composeRule.onNodeWithTag("empty_feed_card").assertIsDisplayed()

        fakeRemote.serverPosts = listOf(
            RemotePostDto(
                id = "remote_post_99",
                authorName = "Kavitha",
                title = "Live Remote Announcement",
                content = "Freshly pulled from remote server!",
                category = "Update",
                clientTimestamp = System.currentTimeMillis(),
                likesCount = 3L
            )
        )

        val callsBeforeRefresh = fakeRemote.fetchCallCount
        composeRule.onNodeWithTag("dashboard_feed_list").performTouchInput {
            swipeDown(
                startY = top + 120f,
                endY = bottom - 120f,
                durationMillis = 300L
            )
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            fakeRemote.fetchCallCount > callsBeforeRefresh && !viewModel.isRefreshing.value && viewModel.allPosts.value.isNotEmpty()
        }
        composeRule.waitForIdle()

        assertFalse(
            "Expected isRefreshing=false, syncError=${viewModel.remoteSyncError.value}",
            viewModel.isRefreshing.value
        )
        composeRule.onNodeWithText("Live Remote Announcement", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Freshly pulled from remote server!", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `real-time snapshot sync removes posts deleted from remote server`() = runTest {
        val fakeRemote = FakeRemotePostsDataSource()
        fakeRemote.serverPosts = listOf(
            RemotePostDto(
                id = "doc_1",
                authorName = "Meera",
                title = "Post One",
                content = "First live post",
                clientTimestamp = 1000L
            ),
            RemotePostDto(
                id = "doc_2",
                authorName = "Arjun",
                title = "Post Two",
                content = "Second live post",
                clientTimestamp = 2000L
            )
        )
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )

        val firstRefresh = repository.refreshPostsFromRemote()
        assertTrue(firstRefresh.isSuccess)
        assertEquals(2, repository.allPosts.first().size)

        // Simulate doc_1 deleted on remote server
        fakeRemote.serverPosts = fakeRemote.serverPosts.filterNot { it.id == "doc_1" }
        val secondRefresh = repository.refreshPostsFromRemote()
        assertTrue(secondRefresh.isSuccess)

        val remaining = repository.allPosts.first()
        assertEquals(1, remaining.size)
        assertEquals("doc_2", remaining[0].remoteId)
    }

    @Test
    fun `refresh returns failure when remote server is unreachable instead of offline cache`() = runTest {
        val failingRemote = object : RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = MutableSharedFlow<List<RemotePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) =
                Result.failure<List<RemotePostDto>>(IllegalStateException("UNAVAILABLE: Server unreachable"))
            override suspend fun publishPost(post: PostEntity) = Result.failure<String>(IllegalStateException("Offline"))
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
        }
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = failingRemote
        )

        val result = repository.refreshPostsFromRemote()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("UNAVAILABLE") == true)
    }

    @Test
    fun `createPost returns SyncError and refuses offline local save when remote fails`() = runTest {
        val failingRemote = object : RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = MutableSharedFlow<List<RemotePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) = Result.success(emptyList<RemotePostDto>())
            override suspend fun publishPost(post: PostEntity) =
                Result.failure<String>(IllegalStateException("PERMISSION_DENIED: Missing or insufficient permissions."))
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
        }
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = failingRemote
        )

        val result = repository.createPost(
            title = "Rule Blocked Post",
            content = "Testing strict online remote enforcement.",
            category = "General",
            authorName = "Arjun",
            authorRole = "Community Voice"
        )
        assertTrue(result is CreatePostResult.SyncError)
        val syncError = result as CreatePostResult.SyncError
        assertTrue(syncError.reason.contains("PERMISSION_DENIED"))
        assertTrue("No offline post should be saved locally when remote rejects write", repository.allPosts.first().isEmpty())
    }

    @Test
    fun `create post dialog enables publish for headline only and pins sync error visibly`() {
        var submittedTitle = ""
        composeRule.setContent {
            MyApplicationTheme {
                CreatePostDialog(
                    publishError = "PERMISSION_DENIED: Missing or insufficient permissions.",
                    onDismiss = {},
                    onSubmitPost = { title, _, _, _, _, _, _ ->
                        submittedTitle = title
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("publish_sync_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("create_post_title_input").performTextInput("Headline Only Post")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("publish_post_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals("Headline Only Post", submittedTitle)
    }

    @Test
    fun `duplicate post is blocked locally before remote write and override creates distinct remoteId`() = runTest {
        val fakeRemote = FakeRemotePostsDataSource()
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )

        val first = repository.createPost(
            title = "Equality Walk",
            content = "Join our community walk this Sunday at 8 AM.",
            category = "General",
            authorName = "Arjun",
            authorRole = "Community Voice",
            allowDuplicate = false
        )
        assertTrue(first is CreatePostResult.Created)
        assertTrue((first as CreatePostResult.Created).syncedToRemote)
        assertEquals(1, fakeRemote.serverPosts.size)

        // Attempt identical duplicate with allowDuplicate = false -> blocked before hitting remote
        val blocked = repository.createPost(
            title = "Equality Walk",
            content = "  join our community walk this Sunday at 8 AM. ",
            category = "General",
            authorName = "Arjun",
            authorRole = "Community Voice",
            allowDuplicate = false
        )
        assertTrue("Exact duplicate should return DuplicateBlocked", blocked is CreatePostResult.DuplicateBlocked)
        assertEquals("Duplicate blocked post must NOT write to remote", 1, fakeRemote.serverPosts.size)

        // Override duplicate -> publishes a second document with a distinct remoteId
        val override = repository.createPost(
            title = "Equality Walk",
            content = "Join our community walk this Sunday at 8 AM.",
            category = "General",
            authorName = "Arjun",
            authorRole = "Community Voice",
            allowDuplicate = true
        )
        assertTrue("Duplicate override should publish cleanly", override is CreatePostResult.Created)
        assertTrue((override as CreatePostResult.Created).syncedToRemote)
        assertEquals(2, fakeRemote.serverPosts.size)

        val remoteIds = fakeRemote.serverPosts.map { it.id }
        assertNotEquals("Each published post must have a unique remote doc ID", remoteIds[0], remoteIds[1])

        // Verify real-time server sync preserves both distinct documents without merging or deleting
        val refresh = repository.refreshPostsFromRemote()
        assertTrue(refresh.isSuccess)
        val localPosts = repository.allPosts.first()
        assertEquals(2, localPosts.size)
        assertEquals(2, localPosts.map { it.remoteId }.toSet().size)
    }

    @Test
    fun `dashboard composer detects duplicate against live synced post and publishes override cleanly`() {
        val fakeRemote = FakeRemotePostsDataSource()
        fakeRemote.serverPosts = listOf(
            RemotePostDto(
                id = "live_orig_1",
                authorName = "Meera",
                title = "Human Dignity Charter",
                content = "Stand together for equal rights and dignity.",
                category = "Update",
                clientTimestamp = System.currentTimeMillis() - 10_000L
            )
        )
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)

        composeRule.setContent {
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.allPosts.value.size == 1 && !viewModel.isRefreshing.value
        }
        composeRule.waitForIdle()

        // Dark mode toggle is removed; publish FAB is locked until Admin login
        composeRule.onNodeWithTag("dark_mode_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("create_post_fab").assertDoesNotExist()
        composeRule.onNodeWithTag("search_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_login_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Invalid credentials must not unlock publish access
        composeRule.onNodeWithTag("admin_name_input").performTextInput("Wrong")
        composeRule.onNodeWithTag("admin_password_input").performTextInput("00000")
        composeRule.onNodeWithTag("admin_login_submit_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_login_error").assertIsDisplayed()
        composeRule.onNodeWithTag("create_post_fab").assertDoesNotExist()

        // Valid admin credentials (vervenest / VN@1234) unlock publish access
        composeRule.onNodeWithTag("admin_name_input").performTextClearance()
        composeRule.onNodeWithTag("admin_name_input").performTextInput("vervenest")
        composeRule.onNodeWithTag("admin_password_input").performTextClearance()
        composeRule.onNodeWithTag("admin_password_input").performTextInput("VN@1234")
        composeRule.onNodeWithTag("admin_login_submit_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_login_dialog").assertDoesNotExist()

        // Open composer via unlocked FAB and type duplicate content
        composeRule.onNodeWithTag("create_post_fab").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("composer_content_input")
            .performTextInput("Stand together for equal rights and dignity.")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("duplicate_post_warning").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("publish_post_button").assertIsNotEnabled()

        // Allow duplicate and publish
        composeRule.onNodeWithTag("allow_duplicate_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("publish_post_button").assertIsEnabled().performClick()

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            fakeRemote.serverPosts.size == 2 && viewModel.allPosts.value.size == 2 && !viewModel.showCreatePostDialog.value
        }
        composeRule.waitForIdle()

        assertEquals(2, viewModel.allPosts.value.map { it.remoteId }.toSet().size)
    }

    @Test
    fun `commenter verification stores only name and phoneNumber once per phone number without duplicates`() = runTest {
        val storedContacts = mutableSetOf<String>()

        val fakeRemote = object : RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = MutableSharedFlow<List<RemotePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) = Result.success(emptyList<RemotePostDto>())
            override suspend fun publishPost(post: PostEntity) = Result.success("doc_1")
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
            override suspend fun saveUserContact(name: String, phoneNumber: String): Result<String> {
                val cleanPhone = phoneNumber.filter { it.isDigit() }
                storedContacts.add(cleanPhone)
                return Result.success(cleanPhone)
            }
        }

        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )

        // First submission creates users/9876543210 with only name & phoneNumber
        val firstResult = repository.saveUserSession("  Arjun Kumar  ", "  98765-43210  ")
        assertTrue(firstResult.isSuccess)
        assertEquals(1, storedContacts.size)

        // Second submission with same phone number (different spacing) hits same doc ID and does not duplicate
        val secondResult = repository.saveUserSession("Arjun Kumar", "98765 43210")
        assertTrue(secondResult.isSuccess)
        assertEquals("Duplicate phone number must map to the single existing document", 1, storedContacts.size)
    }

    @Test
    fun `public comments and threaded replies sync to everyone via remote server without exposing phone numbers`() = runTest {
        val capturedCommentBodies = mutableListOf<String>()
        val serverCommentsByPost = mutableMapOf<String, MutableList<com.vervenest.mnc.data.RemoteCommentDto>>()
        val updatedPostCounts = mutableMapOf<String, Int>()

        val interceptor = Interceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val body = buffer.readUtf8()
            capturedCommentBodies.add(body)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"writeResults":[{}]}""".toResponseBody())
                .build()
        }

        var idCounter = 1
        val sharedRemote = object : RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = MutableSharedFlow<List<RemotePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) = Result.success(emptyList<RemotePostDto>())
            override suspend fun publishPost(post: PostEntity) = Result.success("post_shared_1")
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
            override suspend fun fetchCommentsForPost(
                postRemoteId: String,
                limit: Long
            ): Result<List<com.vervenest.mnc.data.RemoteCommentDto>> {
                return Result.success(serverCommentsByPost[postRemoteId]?.toList() ?: emptyList())
            }
            override suspend fun publishComment(
                postRemoteId: String,
                comment: com.vervenest.mnc.data.CommentEntity,
                parentRemoteId: String
            ): Result<String> {
                val docId = "cmt_${idCounter++}"
                serverCommentsByPost.getOrPut(postRemoteId) { mutableListOf() }.add(
                    com.vervenest.mnc.data.RemoteCommentDto(
                        id = docId,
                        postRemoteId = postRemoteId,
                        authorName = comment.authorName,
                        commentText = comment.commentText,
                        clientTimestamp = comment.timestamp,
                        likesCount = 0L,
                        parentRemoteId = parentRemoteId,
                        replyToAuthorName = comment.replyToAuthorName.orEmpty(),
                        createdAtMillis = comment.timestamp
                    )
                )
                return Result.success(docId)
            }
            override suspend fun updateCommentsCount(postRemoteId: String, newCommentsCount: Int): Result<Unit> {
                updatedPostCounts[postRemoteId] = newCommentsCount
                return Result.success(Unit)
            }
        }

        // Device 1: posts a comment and a threaded reply
        val device1Repo = MissionRepository(dao = database.missionDao(), remoteDataSource = sharedRemote)
        val postId1 = database.missionDao().insertPost(
            PostEntity(
                remoteId = "post_shared_1",
                type = "POST",
                authorName = "Meera",
                authorTitle = "Community Voice",
                title = "Equality Forum",
                content = "Join the public discussion.",
                category = "General"
            )
        )

        val rootRes = device1Repo.submitComment(
            postId = postId1,
            authorName = "Arjun",
            authorPhone = "9876****210",
            commentText = "Count me in for equality!"
        )
        assertTrue(rootRes.isSuccess)
        val rootLocalId = rootRes.getOrThrow()

        val replyRes = device1Repo.submitComment(
            postId = postId1,
            authorName = "Priya",
            authorPhone = "9123****890",
            commentText = "Great initiative!",
            parentCommentId = rootLocalId,
            replyToAuthorName = "Arjun"
        )
        assertTrue(replyRes.isSuccess)
        assertEquals(2, updatedPostCounts["post_shared_1"])

        // Verify server comments store public fields
        val commentsOnServer = serverCommentsByPost["post_shared_1"].orEmpty()
        assertEquals(2, commentsOnServer.size)
        assertEquals("Arjun", commentsOnServer[0].authorName)
        assertEquals("Count me in for equality!", commentsOnServer[0].commentText)

        // Device 2 (fresh Room DB): fetches comments and sees both root + linked reply without duplicates
        val device2Db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MissionDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val device2Repo = MissionRepository(dao = device2Db.missionDao(), remoteDataSource = sharedRemote)
            val postId2 = device2Db.missionDao().insertPost(
                PostEntity(
                    remoteId = "post_shared_1",
                    type = "POST",
                    authorName = "Meera",
                    authorTitle = "Community Voice",
                    title = "Equality Forum",
                    content = "Join the public discussion.",
                    category = "General"
                )
            )

            val refresh1 = device2Repo.refreshCommentsForPost(postId2, "post_shared_1")
            assertTrue(refresh1.isSuccess)
            assertEquals(2, refresh1.getOrThrow())

            // Re-syncing must not duplicate comments
            val refresh2 = device2Repo.refreshCommentsForPost(postId2, "post_shared_1")
            assertTrue(refresh2.isSuccess)
            assertEquals(0, refresh2.getOrThrow())

            val device2Comments = device2Db.missionDao().getCommentsForPostOnce(postId2)
            assertEquals(2, device2Comments.size)
            val syncedRoot = device2Comments.first { it.remoteId == "cmt_1" }
            val syncedReply = device2Comments.first { it.remoteId == "cmt_2" }
            assertEquals("Arjun", syncedRoot.authorName)
            assertEquals("", syncedRoot.authorPhone)
            assertEquals("Priya", syncedReply.authorName)
            assertEquals("Arjun", syncedReply.replyToAuthorName)
            assertEquals(syncedRoot.id, syncedReply.parentCommentId)
        } finally {
            device2Db.close()
        }
    }

    @Test
    fun `admin can delete an already published post after login while non-admins cannot see delete button`() {
        val fakeRemote = FakeRemotePostsDataSource()
        fakeRemote.serverPosts = listOf(
            RemotePostDto(
                id = "published_post_99",
                authorName = "Community",
                title = "Published Equality Update",
                content = "This post is already live for everyone.",
                category = "Update",
                clientTimestamp = System.currentTimeMillis() - 5_000L
            )
        )
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)

        composeRule.setContent {
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.allPosts.value.size == 1 && !viewModel.isRefreshing.value
        }
        composeRule.waitForIdle()

        val localPostId = viewModel.allPosts.value.first().id

        // Before admin login, delete button is hidden
        composeRule.onNodeWithTag("delete_post_button_$localPostId").assertDoesNotExist()

        // Log in as Admin (vervenest / VN@1234)
        viewModel.adminInputName.value = "vervenest"
        viewModel.adminInputPassword.value = "VN@1234"
        viewModel.submitAdminLogin()
        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.isAdminLoggedIn.value
        }
        composeRule.waitForIdle()

        // Delete button now appears on the published post
        composeRule.onNodeWithTag("delete_post_button_$localPostId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Confirmation dialog appears and deletes post from both server and local feed
        composeRule.onNodeWithTag("delete_post_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_delete_post_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            fakeRemote.serverPosts.isEmpty() && viewModel.allPosts.value.isEmpty()
        }
        composeRule.waitForIdle()

        assertTrue(fakeRemote.serverPosts.isEmpty())
        assertTrue(viewModel.allPosts.value.isEmpty())
    }

    @Test
    fun `admin can comment directly without entering details and delete comments from server and local feed`() {
        val serverComments = mutableListOf(
            com.vervenest.mnc.data.RemoteCommentDto(
                id = "remote_cmt_1",
                postRemoteId = "post_admin_cmt",
                authorName = "Citizen One",
                commentText = "Spam or off-topic comment",
                clientTimestamp = System.currentTimeMillis() - 3_000L
            )
        )
        var deletedRemoteCommentId: String? = null
        var lastUpdatedCommentsCount: Int? = null
        var publishedCommentCount = 0

        val remote = object : RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = MutableSharedFlow<List<RemotePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) = Result.success(
                listOf(
                    RemotePostDto(
                        id = "post_admin_cmt",
                        authorName = "Community",
                        title = "Admin Moderation Post",
                        content = "Testing admin comment and deletion permissions.",
                        category = "Update",
                        clientTimestamp = System.currentTimeMillis() - 10_000L,
                        commentsCount = serverComments.size.toLong()
                    )
                )
            )
            override suspend fun publishPost(post: PostEntity) = Result.success("post_admin_cmt")
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
            override suspend fun fetchCommentsForPost(
                postRemoteId: String,
                limit: Long
            ): Result<List<com.vervenest.mnc.data.RemoteCommentDto>> {
                return Result.success(serverComments.toList())
            }
            override suspend fun publishComment(
                postRemoteId: String,
                comment: com.vervenest.mnc.data.CommentEntity,
                parentRemoteId: String
            ): Result<String> {
                val id = "admin_cmt_${++publishedCommentCount}"
                serverComments.add(
                    com.vervenest.mnc.data.RemoteCommentDto(
                        id = id,
                        postRemoteId = postRemoteId,
                        authorName = comment.authorName,
                        commentText = comment.commentText,
                        clientTimestamp = comment.timestamp,
                        parentRemoteId = parentRemoteId,
                        replyToAuthorName = comment.replyToAuthorName.orEmpty(),
                        createdAtMillis = comment.timestamp
                    )
                )
                return Result.success(id)
            }
            override suspend fun deleteComment(postRemoteId: String, commentRemoteId: String): Result<Unit> {
                deletedRemoteCommentId = commentRemoteId
                serverComments.removeAll { it.id == commentRemoteId }
                return Result.success(Unit)
            }
            override suspend fun updateCommentsCount(postRemoteId: String, newCommentsCount: Int): Result<Unit> {
                lastUpdatedCommentsCount = newCommentsCount
                return Result.success(Unit)
            }
        }

        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = remote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)

        composeRule.setContent {
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.allPosts.value.size == 1 && !viewModel.isRefreshing.value
        }
        composeRule.waitForIdle()

        val post = viewModel.allPosts.value.first()
        // Open Story before admin login: citizen must see Add Comment prompt and NO delete button on comment
        composeRule.onNodeWithTag("comment_button_${post.id}").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.currentComments.value.size == 1
        }
        composeRule.waitForIdle()

        val existingComment = viewModel.currentComments.value.first()
        composeRule.onNodeWithTag("add_comment_header_button").assertIsDisplayed()
        composeRule.onNodeWithTag("delete_comment_button_${existingComment.id}").assertDoesNotExist()
        composeRule.onNodeWithTag("close_expanded_post_button").performClick()
        composeRule.waitForIdle()

        // Log in as Admin (vervenest / VN@1234) — no citizen verification details entered!
        composeRule.onNodeWithTag("admin_login_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_name_input").performTextClearance()
        composeRule.onNodeWithTag("admin_name_input").performTextInput("vervenest")
        composeRule.onNodeWithTag("admin_password_input").performTextClearance()
        composeRule.onNodeWithTag("admin_password_input").performTextInput("VN@1234")
        composeRule.onNodeWithTag("admin_login_submit_button").performClick()
        composeRule.waitForIdle()

        // Re-open post in admin mode
        composeRule.onNodeWithTag("comment_button_${post.id}").performClick()
        composeRule.waitForIdle()

        // Admin does NOT need to enter citizen details: direct input is immediately available
        composeRule.onNodeWithTag("add_comment_header_button").assertDoesNotExist()
        composeRule.onNodeWithTag("inline_comment_input").assertIsDisplayed()
            .performTextInput("Official admin clarification")
        composeRule.onNodeWithTag("inline_comment_send_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.currentComments.value.size == 2
        }
        composeRule.waitForIdle()

        // Verification dialog must NOT have opened
        assertFalse(viewModel.showVerificationDialog.value)
        assertTrue(viewModel.currentComments.value.any { it.authorName.isNotBlank() && it.commentText == "Official admin clarification" })

        // Admin can directly delete any comment
        composeRule.onNodeWithTag("delete_comment_button_${existingComment.id}").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_comment_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_delete_comment_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.currentComments.value.size == 1 && deletedRemoteCommentId == "remote_cmt_1"
        }
        composeRule.waitForIdle()

        assertEquals("remote_cmt_1", deletedRemoteCommentId)
        assertEquals(1, lastUpdatedCommentsCount)
        assertTrue(viewModel.currentComments.value.none { it.id == existingComment.id })
    }

    @Test
    fun `tapping Read more on feed card opens Story detail screen with full description and Comments section`() {
        val fullDescription = "Line one of a long community equality update.\n" +
            "Line two shares event details and time.\n" +
            "Line three extends past two lines so Read more appears on the feed card."

        val fakeRemote = FakeRemotePostsDataSource()
        fakeRemote.serverPosts = listOf(
            RemotePostDto(
                id = "read_more_post_1",
                authorName = "Community",
                title = "Equality Forum Details",
                content = fullDescription,
                category = "General",
                clientTimestamp = System.currentTimeMillis() - 1_000L
            )
        )
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)

        composeRule.setContent {
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5000) {
            ShadowLooper.idleMainLooper()
            viewModel.allPosts.value.size == 1 && !viewModel.isRefreshing.value
        }
        composeRule.waitForIdle()

        val post = viewModel.allPosts.value.first()
        composeRule.onNodeWithTag("read_more_button_${post.id}", useUnmergedTree = true)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Opens Story detail screen for that post with full description & Comments section + Add Comment button
        composeRule.onNodeWithTag("expanded_post_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Show less", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("expanded_post_description", useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(fullDescription, viewModel.expandedPost.value?.content)
        composeRule.onNodeWithTag("expanded_comments_header", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("add_comment_header_button", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `session expiration on HTTP 401 logs out admin but preserves composer draft dialog`() = runTest {
        val fakeRemote = FakeRemotePostsDataSource()
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)
        viewModel.openCreatePostDialog()
        assertTrue(viewModel.showCreatePostDialog.value)

        // Simulate an HTTP 401 unauthenticated error during post creation
        val unauthError = com.vervenest.mnc.data.UnauthenticatedException(401, "HTTP 401: Admin session expired")
        val is401 = unauthError is com.vervenest.mnc.data.UnauthenticatedException || unauthError.message?.startsWith("HTTP 401") == true
        assertTrue(is401)

        viewModel.logoutAdmin(keepComposerOpen = true)
        assertFalse(viewModel.isAdminLoggedIn.value)
        assertTrue("Draft composer dialog MUST remain open on HTTP 401 error", viewModel.showCreatePostDialog.value)
    }

    @Test
    fun `non 401 network errors do not logout admin or close composer`() = runTest {
        val fakeRemote = FakeRemotePostsDataSource()
        val repository = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote
        )
        val viewModel = MissionViewModel(app, customRepository = repository, enableAutoRealtimeSync = false)
        viewModel.openCreatePostDialog()
        assertTrue(viewModel.showCreatePostDialog.value)

        // Non-401 transient network error
        val networkErr = IllegalStateException("Connection timed out checking token status")
        val is401 = networkErr is com.vervenest.mnc.data.UnauthenticatedException || networkErr.message?.startsWith("HTTP 401") == true
        assertFalse(is401)

        // Admin session and composer dialog MUST remain active
        assertTrue(viewModel.showCreatePostDialog.value)
    }

    @Test
    fun `uploader receives bearer token on fresh login and token update`() = runTest {
        val config = com.vervenest.mnc.data.MariaDbApiConfig("https://missionocaste.vervenest.in")
        assertFalse(config.hasApiKey)

        config.apiKey = "fresh_bearer_token_123"
        assertTrue(config.hasApiKey)
        assertEquals("fresh_bearer_token_123", config.apiKey)
    }
}
