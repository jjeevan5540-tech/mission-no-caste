package com.example

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.CreatePostResult
import com.example.data.DuplicateMatchType
import com.example.data.DuplicatePostChecker
import com.example.data.MissionDatabase
import com.example.data.MissionRepository
import com.example.data.PostEntity
import com.example.ui.components.CreatePostDialog
import com.example.ui.components.PostCard
import com.example.ui.components.formatFileSize
import com.example.ui.components.isLocalOrDirectVideo
import com.example.ui.components.persistMediaToAppStorage
import com.example.ui.theme.MyApplicationTheme
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class ComposerAndUploadRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: MissionDatabase
    private lateinit var repository: MissionRepository
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MissionDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = MissionRepository(database.missionDao())
    }

    @After
    fun tearDown() {
        database.close()
        tempFiles.forEach { it.delete() }
        File(context.filesDir, "composer_media").deleteRecursively()
    }

    private fun createTempPngFile(name: String, colorArgb: Int): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(colorArgb)
        }
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        tempFiles.add(file)
        return file
    }

    private fun createTempVideoFile(name: String, byteFill: Int): File {
        val file = File(context.cacheDir, name)
        // Write valid non-empty MP4 header-like bytes for upload/hash verification
        val payload = ByteArray(4096) { ((it + byteFill) % 251).toByte() }
        payload[4] = 'f'.code.toByte()
        payload[5] = 't'.code.toByte()
        payload[6] = 'y'.code.toByte()
        payload[7] = 'p'.code.toByte()
        file.writeBytes(payload)
        tempFiles.add(file)
        return file
    }

    @Test
    fun `image upload persists deterministically and rejects empty files`() = runTest {
        val posterA = createTempPngFile("poster_source_1.png", android.graphics.Color.BLUE)
        val posterCopy = createTempPngFile("poster_source_2.png", android.graphics.Color.BLUE)
        val emptyFile = File(context.cacheDir, "empty_poster.png").apply {
            writeBytes(ByteArray(0))
            tempFiles.add(this)
        }

        val res1 = persistMediaToAppStorage(context, Uri.fromFile(posterA), "poster", "jpg")
        val res2 = persistMediaToAppStorage(context, Uri.fromFile(posterCopy), "poster", "jpg")
        val resEmpty = persistMediaToAppStorage(context, Uri.fromFile(emptyFile), "poster", "jpg")

        assertTrue("First poster upload must succeed", res1.isValid)
        assertTrue("Duplicate copy upload must succeed", res2.isValid)
        assertEquals("Identical image bytes must share SHA-256 hash", res1.sha256, res2.sha256)
        assertEquals("Identical image bytes must map to the same persisted URI", res1.uriString, res2.uriString)
        assertTrue("Persisted poster URI must be a file:// URI", res1.uriString.startsWith("file://"))
        assertTrue("File size label should be formatted", formatFileSize(res1.sizeBytes).isNotBlank())

        assertFalse("0-byte file must be rejected", resEmpty.isValid)
        assertTrue("Rejected file should provide an error message", !resEmpty.errorMessage.isNullOrBlank())
    }

    @Test
    fun `posting duplicate poster is blocked by repository unless explicitly allowed`() = runTest {
        val posterFile1 = createTempPngFile("event_poster.png", android.graphics.Color.GREEN)
        val posterFile2Duplicate = createTempPngFile("event_poster_copy.png", android.graphics.Color.GREEN)
        val posterFile3Different = createTempPngFile("other_poster.png", android.graphics.Color.RED)

        val uploaded1 = persistMediaToAppStorage(context, Uri.fromFile(posterFile1), "poster", "jpg")
        val uploaded2Dup = persistMediaToAppStorage(context, Uri.fromFile(posterFile2Duplicate), "poster", "jpg")
        val uploaded3Diff = persistMediaToAppStorage(context, Uri.fromFile(posterFile3Different), "poster", "jpg")

        // 1. Publish original poster post
        val firstResult = repository.createPost(
            title = "Equality Poster",
            content = "Community gathering this Sunday",
            category = "Photo",
            authorName = "Citizen A",
            authorRole = "Community Voice",
            imageUrl = uploaded1.uriString
        )
        assertTrue(firstResult is CreatePostResult.Created)
        assertEquals(1, repository.allPosts.first().size)

        // 2. Attempt to publish duplicate poster (same bytes from a different source file)
        val duplicateResult = repository.createPost(
            title = "Different Title",
            content = "Different caption text",
            category = "Photo",
            authorName = "Citizen A",
            authorRole = "Community Voice",
            imageUrl = uploaded2Dup.uriString,
            allowDuplicate = false
        )
        assertTrue("Duplicate poster must be blocked by default", duplicateResult is CreatePostResult.DuplicateBlocked)
        val blocked = duplicateResult as CreatePostResult.DuplicateBlocked
        assertEquals(DuplicateMatchType.DUPLICATE_POSTER, blocked.match.matchType)
        assertEquals(1, repository.allPosts.first().size)

        // 3. Allow posting duplicate poster explicitly when user overrides
        val overrideResult = repository.createPost(
            title = "Repost Poster",
            content = "Reposting intentionally",
            category = "Photo",
            authorName = "Citizen A",
            authorRole = "Community Voice",
            imageUrl = uploaded2Dup.uriString,
            allowDuplicate = true
        )
        assertTrue("Explicit duplicate override should succeed", overrideResult is CreatePostResult.Created)
        assertEquals(2, repository.allPosts.first().size)

        // 4. Posting a distinct poster image succeeds cleanly without override
        val distinctResult = repository.createPost(
            title = "New Poster",
            content = "Fresh event announcement",
            category = "Photo",
            authorName = "Citizen A",
            authorRole = "Community Voice",
            imageUrl = uploaded3Diff.uriString
        )
        assertTrue("Distinct poster should publish cleanly", distinctResult is CreatePostResult.Created)
        assertEquals(3, repository.allPosts.first().size)
    }

    @Test
    fun `video upload persists locally and blocks duplicate video`() = runTest {
        val video1 = createTempVideoFile("clip_one.mp4", byteFill = 7)
        val video1Copy = createTempVideoFile("clip_one_reupload.mp4", byteFill = 7)

        val uploadedVideo1 = persistMediaToAppStorage(context, Uri.fromFile(video1), "video", "mp4")
        val uploadedVideoCopy = persistMediaToAppStorage(context, Uri.fromFile(video1Copy), "video", "mp4")

        assertTrue(uploadedVideo1.isValid)
        assertTrue(isLocalOrDirectVideo(uploadedVideo1.uriString))

        val firstVideoPost = repository.createPost(
            title = "Uploaded Video",
            content = "Testing local video upload",
            category = "Video",
            authorName = "Citizen B",
            authorRole = "Video Contributor",
            videoUrl = uploadedVideo1.uriString,
            videoDuration = "00:12"
        )
        assertTrue(firstVideoPost is CreatePostResult.Created)

        val savedPosts = repository.allPosts.first()
        assertEquals(1, savedPosts.size)
        assertEquals("VIDEO", savedPosts[0].type)
        assertEquals(uploadedVideo1.uriString, savedPosts[0].videoUrl)

        val duplicateVideoAttempt = repository.createPost(
            title = "Another Title",
            content = "Another description",
            category = "Video",
            authorName = "Citizen B",
            authorRole = "Video Contributor",
            videoUrl = uploadedVideoCopy.uriString,
            allowDuplicate = false
        )
        assertTrue(duplicateVideoAttempt is CreatePostResult.DuplicateBlocked)
        assertEquals(
            DuplicateMatchType.DUPLICATE_VIDEO,
            (duplicateVideoAttempt as CreatePostResult.DuplicateBlocked).match.matchType
        )
    }

    @Test
    fun `composer UI detects duplicate content, allows override, and enforces 1000 char counter`() {
        val existingPost = PostEntity(
            id = 42L,
            type = "POST",
            authorName = "Community Citizen",
            authorTitle = "Community Voice",
            title = "Unity March",
            content = "Join our community walk for equality.",
            imageUrl = "file:///data/user/0/com.vervenest.MNC/files/composer_media/poster_abcdef1234567890.png",
            category = "General"
        )

        var submittedDuplicateFlag: Boolean? = null
        var submittedContent: String? = null

        composeRule.setContent {
            MyApplicationTheme {
                CreatePostDialog(
                    existingPosts = listOf(existingPost),
                    onDismiss = {},
                    onSubmitPost = { _, content, _, _, _, _, allowDuplicate ->
                        submittedContent = content
                        submittedDuplicateFlag = allowDuplicate
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("create_post_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("publish_post_button").assertIsNotEnabled()

        // Enter duplicate content matching existingPost
        composeRule.onNodeWithTag("composer_content_input")
            .performTextInput("Join our community walk for equality.")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("duplicate_post_warning").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("publish_post_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("composer_char_counter", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("37 / 1000")

        // Verify 1000-character limit cap
        val longText = "a".repeat(1050)
        composeRule.onNodeWithTag("composer_content_input").performScrollTo().performTextReplacement(longText)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("composer_char_counter", useUnmergedTree = true)
            .performScrollTo()
            .assertTextEquals("1000 / 1000")

        // Switch back to duplicate content and verify override flow
        composeRule.onNodeWithTag("composer_content_input")
            .performScrollTo()
            .performTextReplacement("Join our community walk for equality.")
        composeRule.waitForIdle()

        // Allow duplicate override via UI button
        composeRule.onNodeWithTag("allow_duplicate_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("publish_post_button").assertIsEnabled()

        composeRule.onNodeWithTag("publish_post_button").performClick()
        composeRule.waitForIdle()

        assertEquals("Join our community walk for equality.", submittedContent)
        assertEquals(true, submittedDuplicateFlag)
    }

    @Test
    fun `post card renders uploaded poster image and video preview`() {
        val poster = createTempPngFile("card_poster.png", android.graphics.Color.CYAN)
        val postWithPosterAndVideo = PostEntity(
            id = 77L,
            type = "VIDEO",
            authorName = "Tester",
            authorTitle = "Video Contributor",
            title = "Poster and Video Check",
            content = "Verifying both poster and video preview on card",
            imageUrl = Uri.fromFile(poster).toString(),
            videoUrl = "file:///data/user/0/com.vervenest.MNC/files/composer_media/video_1234.mp4",
            videoDuration = "00:15",
            videoTagline = "Video • Live Video",
            category = "Video"
        )

        composeRule.setContent {
            MyApplicationTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PostCard(
                        post = postWithPosterAndVideo,
                        onCardClick = {},
                        onCommentClick = {},
                        onLikeClick = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("post_card_77").assertIsDisplayed()
        composeRule.onNodeWithTag("post_poster_image_77", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("video_preview_77").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Poster and Video Check", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `duplicate checker normalizes whitespace and case for content`() {
        val existing = listOf(
            PostEntity(
                id = 1L,
                type = "POST",
                authorName = "A",
                authorTitle = "Voice",
                title = "Hello",
                content = "Equality   for   all   citizens",
                category = "General"
            )
        )
        val match = DuplicatePostChecker.check(
            title = "New Title",
            content = "  equality for all citizens ",
            imageUrl = "",
            videoUrl = "",
            existingPosts = existing
        )
        assertTrue(match.isDuplicate)
        assertEquals(DuplicateMatchType.DUPLICATE_CONTENT, match.matchType)
    }

    @Test
    fun `imagekit uploader compresses images, uses signed auth endpoint, and saves ik_imagekit_io url to Firestore`() = runTest {
        assertEquals("e4ospls4j", com.example.data.IMAGEKIT_ID)
        assertEquals("https://ik.imagekit.io/e4ospls4j", com.example.data.IMAGEKIT_URL_ENDPOINT)

        val largeFile = File(context.cacheDir, "large_poster.png")
        val largeBitmap = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.MAGENTA)
        }
        FileOutputStream(largeFile).use { out ->
            largeBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        largeBitmap.recycle()
        tempFiles.add(largeFile)

        val compressed = com.example.data.ImageKitMediaUploader.compressImageToJpeg(context, Uri.fromFile(largeFile))
        tempFiles.add(compressed)
        assertTrue("Compressed JPEG must be non-empty", compressed.length() > 0L)

        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(compressed.absolutePath, bounds)
        assertTrue("Compressed width must be <= 1280, was ${bounds.outWidth}", bounds.outWidth <= 1280)
        assertTrue("Compressed height must be <= 1280, was ${bounds.outHeight}", bounds.outHeight <= 1280)

        val imageKitImageUrl = "https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/poster_test.jpg"
        val imageKitVideoUrl = "https://ik.imagekit.io/e4ospls4j/mission_no_caste/videos/video_test.mp4"
        val legacyCloudinaryVideoUrl = "https://res.cloudinary.com/wl9nw0ok/video/upload/v1700000000/video_test.mp4"
        assertTrue("ImageKit video URL must use direct ExoPlayer playback", isLocalOrDirectVideo(imageKitVideoUrl))
        assertTrue("Legacy Cloudinary video URL must stay playable in ExoPlayer", isLocalOrDirectVideo(legacyCloudinaryVideoUrl))

        val authEndpointUrl = "https://auth.example.com/imagekit-auth"
        val capturedUploadUrls = mutableListOf<String>()
        val capturedAuthHeaders = mutableListOf<String?>()
        val capturedBodies = mutableListOf<String>()
        var uploadCallIndex = 0

        val mockHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val reqUrl = req.url.toString()
                if (reqUrl == authEndpointUrl) {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"token":"tok_123","expire":1999999999,"signature":"sig_abc"}""".let {
                                okhttp3.ResponseBody.create(null, it)
                            }
                        )
                        .build()
                } else {
                    capturedUploadUrls.add(reqUrl)
                    capturedAuthHeaders.add(req.header("Authorization"))
                    val buffer = okio.Buffer()
                    req.body?.writeTo(buffer)
                    capturedBodies.add(buffer.readUtf8())
                    val responseUrl = if (uploadCallIndex++ == 0) imageKitImageUrl else imageKitVideoUrl
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"fileId":"ik_file_1","url":"$responseUrl"}""".let {
                                okhttp3.ResponseBody.create(null, it)
                            }
                        )
                        .build()
                }
            }
            .build()

        val uploader = com.example.data.ImageKitMediaUploader(
            context = context,
            publicKey = "public_test_key",
            authEndpoint = authEndpointUrl,
            privateKey = "",
            httpClient = mockHttpClient
        )

        var publishedPost: PostEntity? = null
        val progressEvents = mutableListOf<Float>()
        val fakeRemote = object : com.example.data.RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = kotlinx.coroutines.flow.MutableSharedFlow<List<com.example.data.FirestorePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) = Result.success(emptyList<com.example.data.FirestorePostDto>())
            override suspend fun publishPost(post: PostEntity): Result<String> {
                publishedPost = post
                return Result.success("remote_imagekit_post_1")
            }
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
        }

        val sampleVideo = createTempVideoFile("imagekit_sample.mp4", byteFill = 3)
        val cloudRepo = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote,
            mediaUploader = uploader
        )
        val result = cloudRepo.createPost(
            title = "ImageKit Media Post",
            content = "Photo and video uploaded to ImageKit",
            category = "Video",
            authorName = "Citizen",
            authorRole = "Video Contributor",
            imageUrl = Uri.fromFile(largeFile).toString(),
            videoUrl = Uri.fromFile(sampleVideo).toString(),
            videoDuration = "00:10",
            onUploadProgress = { progressEvents.add(it) }
        )

        assertTrue("Expected Created result, got $result", result is CreatePostResult.Created)
        assertEquals(2, capturedUploadUrls.size)
        assertTrue(capturedUploadUrls.all { it == "https://upload.imagekit.io/api/v1/files/upload" })
        assertTrue("Signed client uploads must not send Authorization header", capturedAuthHeaders.all { it == null })
        assertTrue(capturedBodies.all { it.contains("public_test_key") && it.contains("tok_123") && it.contains("sig_abc") })
        assertTrue("Upload progress should be reported", progressEvents.isNotEmpty())
        assertEquals(imageKitImageUrl, publishedPost?.imageUrl)
        assertEquals(imageKitVideoUrl, publishedPost?.videoUrl)
    }

    @Test
    fun `imagekit uploader supports prototype Basic Auth fallback and fails gracefully when unconfigured`() = runTest {
        val poster = createTempPngFile("ik_basic_auth.png", android.graphics.Color.YELLOW)

        var capturedAuthHeader: String? = null
        val mockHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedAuthHeader = req.header("Authorization")
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"filePath":"/mission_no_caste/images/fallback_poster.jpg"}""".let {
                            okhttp3.ResponseBody.create(null, it)
                        }
                    )
                    .build()
            }
            .build()

        val basicAuthUploader = com.example.data.ImageKitMediaUploader(
            context = context,
            publicKey = "",
            authEndpoint = "IMAGEKIT_AUTH_ENDPOINT_PLACEHOLDER",
            privateKey = "private_demo_key_123",
            httpClient = mockHttpClient
        )
        val basicResult = basicAuthUploader.uploadImage(Uri.fromFile(poster).toString())
        assertTrue("Basic Auth fallback should succeed", basicResult.isSuccess)
        assertEquals(
            "https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/fallback_poster.jpg",
            basicResult.getOrNull()
        )
        assertEquals(okhttp3.Credentials.basic("private_demo_key_123", ""), capturedAuthHeader)

        val unconfiguredUploader = com.example.data.ImageKitMediaUploader(
            context = context,
            publicKey = "IMAGEKIT_PUBLIC_KEY_PLACEHOLDER",
            authEndpoint = "IMAGEKIT_AUTH_ENDPOINT_PLACEHOLDER",
            privateKey = "IMAGEKIT_PRIVATE_KEY_PLACEHOLDER",
            httpClient = mockHttpClient
        )
        val unconfiguredResult = unconfiguredUploader.uploadImage(Uri.fromFile(poster).toString())
        assertTrue("Unconfigured uploader must fail gracefully", unconfiguredResult.isFailure)

        // When IMAGEKIT_AUTH_ENDPOINT is mistakenly set to the CDN URL-endpoint (https://ik.imagekit.io/e4ospls4j)
        // alongside IMAGEKIT_PRIVATE_KEY, uploader must skip calling ik.imagekit.io and upload via Basic Auth.
        val visitedUrls = mutableListOf<String>()
        val cdnGuardHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                visitedUrls.add(req.url.toString())
                assertEquals(okhttp3.Credentials.basic("private_demo_key_123", ""), req.header("Authorization"))
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        okhttp3.ResponseBody.create(
                            null,
                            """{"url":"https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/cdn_guard.jpg"}"""
                        )
                    )
                    .build()
            }
            .build()

        val cdnMisconfigUploader = com.example.data.ImageKitMediaUploader(
            context = context,
            publicKey = "public_demo_key_123",
            authEndpoint = "https://ik.imagekit.io/e4ospls4j",
            privateKey = "private_demo_key_123",
            httpClient = cdnGuardHttpClient
        )
        val cdnGuardResult = cdnMisconfigUploader.uploadImage(Uri.fromFile(poster).toString())
        assertTrue("Uploader must succeed via Basic Auth when authEndpoint is CDN URL", cdnGuardResult.isSuccess)
        assertEquals(listOf("https://upload.imagekit.io/api/v1/files/upload"), visitedUrls)
    }

    @Test
    fun `duplicate image upload against ImageKit blocks redundant upload by default and allows explicit override`() = runTest {
        val originalImage = createTempPngFile("rally_banner.png", android.graphics.Color.rgb(25, 118, 210))
        val duplicateImageCopy = createTempPngFile("rally_banner_copy.png", android.graphics.Color.rgb(25, 118, 210))

        val persistedOriginal = persistMediaToAppStorage(context, Uri.fromFile(originalImage), "poster", "jpg")
        val persistedDuplicate = persistMediaToAppStorage(context, Uri.fromFile(duplicateImageCopy), "poster", "jpg")
        assertTrue(persistedOriginal.isValid)
        assertTrue(persistedDuplicate.isValid)
        assertEquals(persistedOriginal.sha256, persistedDuplicate.sha256)

        val expectedToken = "poster_${persistedOriginal.sha256.take(16)}"
        var imageKitUploadCalls = 0
        val capturedFileNames = mutableListOf<String>()

        val mockHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val reqUrl = req.url.toString()
                if (reqUrl == "https://auth.example.com/imagekit-auth") {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            okhttp3.ResponseBody.create(
                                null,
                                """{"token":"tok_dup_$imageKitUploadCalls","expire":1999999999,"signature":"sig_dup"}"""
                            )
                        )
                        .build()
                } else {
                    imageKitUploadCalls++
                    val multipart = req.body as okhttp3.MultipartBody
                    val fileNamePart = multipart.parts.firstOrNull { part ->
                        part.headers?.get("Content-Disposition")?.contains("""name="fileName"""") == true
                    }
                    val partBuffer = okio.Buffer()
                    fileNamePart?.body?.writeTo(partBuffer)
                    val sentFileName = partBuffer.readUtf8().trim()
                    capturedFileNames.add(sentFileName)

                    // Simulate ImageKit useUniqueFileName=true appending a unique suffix
                    val base = sentFileName.substringBeforeLast('.')
                    val uniqueUrl = "https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/${base}_ik${imageKitUploadCalls}.jpg"
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            okhttp3.ResponseBody.create(
                                null,
                                """{"fileId":"ik_dup_$imageKitUploadCalls","url":"$uniqueUrl"}"""
                            )
                        )
                        .build()
                }
            }
            .build()

        val uploader = com.example.data.ImageKitMediaUploader(
            context = context,
            publicKey = "public_test_key",
            authEndpoint = "https://auth.example.com/imagekit-auth",
            privateKey = "",
            httpClient = mockHttpClient
        )

        val publishedRemotePosts = mutableListOf<PostEntity>()
        val fakeRemote = object : com.example.data.RemotePostsDataSource {
            override fun observeLatestPosts(limit: Long) = kotlinx.coroutines.flow.MutableSharedFlow<List<com.example.data.FirestorePostDto>>()
            override suspend fun fetchLatestPostsFromServer(limit: Long) = Result.success(emptyList<com.example.data.FirestorePostDto>())
            override suspend fun publishPost(post: PostEntity): Result<String> {
                publishedRemotePosts.add(post)
                return Result.success("remote_post_${publishedRemotePosts.size}")
            }
            override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int) = Result.success(Unit)
        }

        val cloudRepo = MissionRepository(
            dao = database.missionDao(),
            remoteDataSource = fakeRemote,
            mediaUploader = uploader
        )

        // 1. Upload first post with original image -> uploads to ImageKit and stores ik.imagekit.io URL
        val firstResult = cloudRepo.createPost(
            title = "First Banner Post",
            content = "Original equality campaign poster",
            category = "Photo",
            authorName = "Admin",
            authorRole = "Community Voice",
            imageUrl = persistedOriginal.uriString,
            allowDuplicate = false
        )
        assertTrue("First image upload must succeed, got $firstResult", firstResult is CreatePostResult.Created)
        assertEquals(1, imageKitUploadCalls)
        assertEquals(listOf("$expectedToken.jpg"), capturedFileNames)
        assertEquals(
            "https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/${expectedToken}_ik1.jpg",
            publishedRemotePosts.first().imageUrl
        )

        // 2. Attempt to upload duplicate image (different filename, different title/content) -> MUST be blocked BEFORE hitting ImageKit
        val duplicateBlockedResult = cloudRepo.createPost(
            title = "Completely Different Title",
            content = "Completely different description text",
            category = "Photo",
            authorName = "Admin",
            authorRole = "Community Voice",
            imageUrl = persistedDuplicate.uriString,
            allowDuplicate = false
        )
        assertTrue(
            "Duplicate image must be blocked even after first image was stored as an ImageKit URL, got $duplicateBlockedResult",
            duplicateBlockedResult is CreatePostResult.DuplicateBlocked
        )
        val blocked = duplicateBlockedResult as CreatePostResult.DuplicateBlocked
        assertEquals(DuplicateMatchType.DUPLICATE_POSTER, blocked.match.matchType)
        assertEquals("Blocked duplicate must NOT perform a second ImageKit upload", 1, imageKitUploadCalls)
        assertEquals(1, cloudRepo.allPosts.first().size)

        // 3. Verify DuplicatePostChecker directly recognizes local duplicate URI against stored ImageKit URL
        val storedPosts = cloudRepo.allPosts.first()
        val liveCheck = DuplicatePostChecker.check(
            title = "Another Title",
            content = "Another Caption",
            imageUrl = persistedDuplicate.uriString,
            videoUrl = "",
            existingPosts = storedPosts
        )
        assertTrue("Live composer duplicate check must match ImageKit URL", liveCheck.isDuplicate)
        assertEquals(DuplicateMatchType.DUPLICATE_POSTER, liveCheck.matchType)

        // 4. Explicit override (allowDuplicate = true) uploads cleanly with unique suffix and saves 2nd post
        val overrideResult = cloudRepo.createPost(
            title = "Intentional Repost",
            content = "Sharing this poster again intentionally",
            category = "Photo",
            authorName = "Admin",
            authorRole = "Community Voice",
            imageUrl = persistedDuplicate.uriString,
            allowDuplicate = true
        )
        assertTrue("Override duplicate image upload must succeed, got $overrideResult", overrideResult is CreatePostResult.Created)
        assertEquals(2, imageKitUploadCalls)
        assertEquals(2, cloudRepo.allPosts.first().size)
        assertEquals(
            "https://ik.imagekit.io/e4ospls4j/mission_no_caste/images/${expectedToken}_ik2.jpg",
            publishedRemotePosts[1].imageUrl
        )
    }

    @Test
    fun `post card removes author header, category tag, and hardcoded placeholders while showing title and overflow-based read more`() {
        val longDescription = "Line one of a detailed equality announcement for the community.\n" +
            "Line two continues with key details about the upcoming gathering.\n" +
            "Line three extends beyond two lines so overflow triggers Read more cleanly."
        val shortDescription = "Short two-line-safe update."

        val longPost = PostEntity(
            id = 101L,
            type = "POST",
            authorName = "Community",
            authorTitle = "Community Voice",
            title = "Annual Equality Summit",
            content = longDescription,
            category = "General",
            likesCount = 12,
            commentsCount = 4
        )
        val shortPost = PostEntity(
            id = 102L,
            type = "POST",
            authorName = "Community",
            authorTitle = "Community Voice",
            title = "Short Update",
            content = shortDescription,
            category = "General",
            likesCount = 3,
            commentsCount = 0
        )
        val emptyDescAndLegacyPlaceholderPost = PostEntity(
            id = 103L,
            type = "POST",
            authorName = "Community",
            authorTitle = "Community Voice",
            title = "Community Update",
            content = "Shared a community update",
            category = "General",
            likesCount = 1,
            commentsCount = 0
        )

        var openedPostId: Long? = null
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PostCard(
                        post = longPost,
                        onCardClick = { openedPostId = longPost.id },
                        onCommentClick = {},
                        onLikeClick = {}
                    )
                    PostCard(
                        post = shortPost,
                        onCardClick = { openedPostId = shortPost.id },
                        onCommentClick = {},
                        onLikeClick = {}
                    )
                    PostCard(
                        post = emptyDescAndLegacyPlaceholderPost,
                        onCardClick = { openedPostId = emptyDescAndLegacyPlaceholderPost.id },
                        onCommentClick = {},
                        onLikeClick = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()

        // Removed header, subtitle, category tag, and hardcoded fallback text must never appear
        composeRule.onNodeWithText("Community", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Community Voice", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("General", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Community Update", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shared a community update", useUnmergedTree = true).assertDoesNotExist()

        // Post 101: Title + overflowing description shows "Read more" (never expands inline / no "Show less")
        composeRule.onNodeWithTag("post_title_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("post_description_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("read_more_button_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Read more", useUnmergedTree = true).assertIsDisplayed()

        // Tapping "Read more" opens Story detail for Post 101 and never shows "Show less"
        composeRule.onNodeWithTag("read_more_button_101", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        assertEquals(101L, openedPostId)
        composeRule.onNodeWithText("Show less", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Read more", useUnmergedTree = true).assertIsDisplayed()

        // Tapping title on Post 102 also opens Story detail for Post 102
        composeRule.onNodeWithTag("post_title_102", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        assertEquals(102L, openedPostId)

        // Action row intact on Post 101
        composeRule.onNodeWithTag("like_button_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("comment_button_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("share_button_101", useUnmergedTree = true).assertIsDisplayed()

        // Post 102: Short description fits in <= 2 lines, so NO Read more link
        composeRule.onNodeWithTag("post_title_102", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("post_description_102", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("read_more_button_102", useUnmergedTree = true).assertDoesNotExist()

        // Post 103: Legacy placeholder title & description are completely hidden
        composeRule.onNodeWithTag("post_title_103", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("post_description_103", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("read_more_button_103", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `story detail screen removes author card, category tag, and placeholders while keeping image, timestamp, title, full description, stats, and comments`() {
        val poster = createTempPngFile("story_poster.png", android.graphics.Color.BLUE)
        val fullDescription = "Paragraph one with complete details about the equality summit.\n\n" +
            "Paragraph two with venue, schedule, and speakers.\n\n" +
            "Paragraph three ensuring multi-paragraph full description displays with no truncation."

        val storyPost = PostEntity(
            id = 201L,
            type = "POST",
            authorName = "Community",
            authorTitle = "Community Voice",
            timestamp = System.currentTimeMillis() - (18L * 60L * 60L * 1000L),
            title = "Equality Charter Gathering",
            content = fullDescription,
            imageUrl = Uri.fromFile(poster).toString(),
            category = "General",
            likesCount = 9,
            commentsCount = 2
        )

        composeRule.setContent {
            MyApplicationTheme {
                com.example.ui.components.ExpandedPostDialog(
                    post = storyPost,
                    comments = emptyList(),
                    userSession = null,
                    showDeleteAction = true,
                    isAdminLoggedIn = false,
                    onClose = {},
                    onLikeClick = {},
                    onCommentPromptClick = {},
                    onInlineCommentSubmit = { _, _ -> }
                )
            }
        }

        composeRule.waitForIdle()

        // Removed elements must not exist
        composeRule.onNodeWithText("Community", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Community Voice", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("General", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Community Update", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shared a community update", useUnmergedTree = true).assertDoesNotExist()

        // Top bar intact
        composeRule.onNodeWithTag("close_expanded_post_button", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Story", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_delete_button", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_share_button", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_like_button", useUnmergedTree = true).assertIsDisplayed()

        // Shown from published post data: Image, Posted 18h ago, Title, Full Description, Stats, Comments header + Add Comment
        composeRule.onNodeWithTag("expanded_post_image", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_post_time", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Posted 18h ago", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_post_title", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Equality Charter Gathering", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_post_description", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(fullDescription, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Comments (0)", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("add_comment_header_button", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `story detail screen hides image, legacy placeholder title, and empty description cleanly`() {
        val placeholderOnlyPost = PostEntity(
            id = 202L,
            type = "POST",
            authorName = "Community",
            authorTitle = "Community Voice",
            timestamp = System.currentTimeMillis() - (2L * 60L * 60L * 1000L),
            title = "Community Update",
            content = "Shared a community update",
            imageUrl = "",
            category = "General",
            likesCount = 1,
            commentsCount = 0
        )

        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                com.example.ui.components.ExpandedPostDialog(
                    post = placeholderOnlyPost,
                    comments = emptyList(),
                    userSession = null,
                    onClose = {},
                    onLikeClick = {},
                    onCommentPromptClick = {},
                    onInlineCommentSubmit = { _, _ -> }
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithTag("expanded_post_image", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("expanded_post_title", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("expanded_post_description", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Community Update", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shared a community update", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Posted 2h ago", useUnmergedTree = true).assertIsDisplayed()
    }
}
