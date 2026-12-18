package com.vervenest.mnc.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.vervenest.mnc.data.CommentEntity
import com.vervenest.mnc.data.PostEntity
import com.vervenest.mnc.data.UserSessionEntity
import com.vervenest.mnc.ui.theme.MyApplicationTheme

private val samplePost1 = PostEntity(
    id = 101L,
    type = "POST",
    authorName = "Mission Leader",
    authorTitle = "Community Organizer",
    timeAgo = "10 mins ago",
    title = "Mission No Caste Equality Rally",
    content = "Stand together for human equality, dignity, and unity across communities.",
    category = "General",
    likesCount = 24,
    commentsCount = 5,
    sharesCount = 3,
    isLiked = true
)

private val samplePost2WithImage = PostEntity(
    id = 102L,
    type = "POST",
    authorName = "Equality Forum",
    authorTitle = "Community Voice",
    timeAgo = "2 hours ago",
    title = "Constitutional Rights & Harmony Assembly",
    content = "Citizens gathered to discuss equal opportunities, social reform, and constitutional safeguards.",
    imageUrl = "https://images.unsplash.com/photo-1540575467063-178a50c2df87",
    category = "Story",
    likesCount = 58,
    commentsCount = 12,
    sharesCount = 8
)

private val sampleComments = listOf(
    CommentEntity(
        id = 1L,
        postId = 101L,
        authorName = "Citizen Voice",
        authorPhone = "9876543210",
        commentText = "Inspiring mission! Equality and human dignity are the foundation of a progressive society.",
        timeAgo = "5 mins ago",
        likesCount = 4
    ),
    CommentEntity(
        id = 2L,
        postId = 101L,
        authorName = "Reform Leader",
        authorPhone = "9876543211",
        commentText = "Great initiative. Looking forward to attending the next unity gathering.",
        timeAgo = "2 mins ago",
        parentCommentId = 1L,
        replyToAuthorName = "Citizen Voice",
        likesCount = 2
    )
)

// ==========================================
// 1. MOBILE PREVIEWS (412 x 915 dp)
// ==========================================

@Preview(name = "Mobile_01_AppLaunch", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile01_AppLaunch() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = null,
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = false,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost1,
                comments = sampleComments,
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {}
            )
        }
    }
}

@Preview(name = "Mobile_02_AdminLogin", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile02_AdminLogin() {
    MyApplicationTheme {
        AdminLoginDialog(
            isAdminLoggedIn = false,
            adminName = "vervenest",
            onAdminNameChange = {},
            adminPassword = "••••••••",
            onAdminPasswordChange = {},
            loginError = null,
            onLoginSubmit = {},
            onLogout = {},
            onDismiss = {}
        )
    }
}

@Preview(name = "Mobile_03_AdminUnlockedFeed", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile03_AdminUnlockedFeed() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = UserSessionEntity(isAdmin = true, isSessionRegistered = true, userName = "Admin vervenest"),
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = true,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost1,
                comments = sampleComments,
                userSession = UserSessionEntity(isAdmin = true),
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {},
                showDeleteAction = true
            )
        }
    }
}

@Preview(name = "Mobile_04_CreatePostForm", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile04_CreatePostForm() {
    MyApplicationTheme {
        CreatePostDialog(
            userSession = UserSessionEntity(isAdmin = true, userName = "Admin vervenest"),
            existingPosts = emptyList(),
            onDismiss = {},
            onSubmitPost = { _, _, _, _, _, _, _ -> }
        )
    }
}

@Preview(name = "Mobile_05_SelectAndPreviewImage", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile05_SelectAndPreviewImage() {
    MyApplicationTheme {
        CreatePostDialog(
            userSession = UserSessionEntity(isAdmin = true, userName = "Admin vervenest"),
            existingPosts = emptyList(),
            onDismiss = {},
            onSubmitPost = { _, _, _, _, _, _, _ -> }
        )
    }
}

@Preview(name = "Mobile_06_PublishedPostInFeed", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile06_PublishedPostInFeed() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = UserSessionEntity(isAdmin = true, isSessionRegistered = true, userName = "Admin vervenest"),
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = true,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost2WithImage,
                comments = emptyList(),
                userSession = UserSessionEntity(isAdmin = true),
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {},
                showDeleteAction = true
            )
        }
    }
}

@Preview(name = "Mobile_07_PostInteractions", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile07_PostInteractions() {
    MyApplicationTheme {
        PostCard(
            post = samplePost1,
            comments = sampleComments,
            userSession = UserSessionEntity(isSessionRegistered = true, userName = "Citizen Voice"),
            onCardClick = {},
            onCommentClick = {},
            onLikeClick = {}
        )
    }
}

@Preview(name = "Mobile_08_StoryDetailAndComments", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
fun Mobile08_StoryDetailAndComments() {
    MyApplicationTheme {
        ExpandedPostDialog(
            post = samplePost1,
            comments = sampleComments,
            userSession = UserSessionEntity(isSessionRegistered = true, userName = "Citizen Voice"),
            onClose = {},
            onLikeClick = {},
            onCommentPromptClick = {},
            onInlineCommentSubmit = { _, _ -> }
        )
    }
}

// ==========================================
// 2. TABLET 7 INCH PREVIEWS (600 x 960 dp)
// ==========================================

@Preview(name = "Tablet7_01_AppLaunch", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_01_AppLaunch() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = null,
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = false,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost1,
                comments = sampleComments,
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {}
            )
        }
    }
}

@Preview(name = "Tablet7_02_AdminLogin", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_02_AdminLogin() {
    MyApplicationTheme {
        AdminLoginDialog(
            isAdminLoggedIn = false,
            adminName = "vervenest",
            onAdminNameChange = {},
            adminPassword = "••••••••",
            onAdminPasswordChange = {},
            loginError = null,
            onLoginSubmit = {},
            onLogout = {},
            onDismiss = {}
        )
    }
}

@Preview(name = "Tablet7_03_AdminUnlockedFeed", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_03_AdminUnlockedFeed() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = UserSessionEntity(isAdmin = true, isSessionRegistered = true, userName = "Admin vervenest"),
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = true,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost1,
                comments = sampleComments,
                userSession = UserSessionEntity(isAdmin = true),
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {},
                showDeleteAction = true
            )
        }
    }
}

@Preview(name = "Tablet7_04_CreatePostForm", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_04_CreatePostForm() {
    MyApplicationTheme {
        CreatePostDialog(
            userSession = UserSessionEntity(isAdmin = true, userName = "Admin vervenest"),
            existingPosts = emptyList(),
            onDismiss = {},
            onSubmitPost = { _, _, _, _, _, _, _ -> }
        )
    }
}

@Preview(name = "Tablet7_05_SelectAndPreviewImage", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_05_SelectAndPreviewImage() {
    MyApplicationTheme {
        CreatePostDialog(
            userSession = UserSessionEntity(isAdmin = true, userName = "Admin vervenest"),
            existingPosts = emptyList(),
            onDismiss = {},
            onSubmitPost = { _, _, _, _, _, _, _ -> }
        )
    }
}

@Preview(name = "Tablet7_06_PublishedPostInFeed", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_06_PublishedPostInFeed() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = UserSessionEntity(isAdmin = true, isSessionRegistered = true, userName = "Admin vervenest"),
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = true,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost2WithImage,
                comments = emptyList(),
                userSession = UserSessionEntity(isAdmin = true),
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {},
                showDeleteAction = true
            )
        }
    }
}

@Preview(name = "Tablet7_07_PostInteractions", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_07_PostInteractions() {
    MyApplicationTheme {
        PostCard(
            post = samplePost1,
            comments = sampleComments,
            userSession = UserSessionEntity(isSessionRegistered = true, userName = "Citizen Voice"),
            onCardClick = {},
            onCommentClick = {},
            onLikeClick = {}
        )
    }
}

@Preview(name = "Tablet7_08_StoryDetailAndComments", widthDp = 600, heightDp = 960, showBackground = true)
@Composable
fun Tablet7_08_StoryDetailAndComments() {
    MyApplicationTheme {
        ExpandedPostDialog(
            post = samplePost1,
            comments = sampleComments,
            userSession = UserSessionEntity(isSessionRegistered = true, userName = "Citizen Voice"),
            onClose = {},
            onLikeClick = {},
            onCommentPromptClick = {},
            onInlineCommentSubmit = { _, _ -> }
        )
    }
}

// ==========================================
// 3. TABLET 10 INCH PREVIEWS (800 x 1280 dp)
// ==========================================

@Preview(name = "Tablet10_01_AppLaunch", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_01_AppLaunch() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = null,
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = false,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost1,
                comments = sampleComments,
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {}
            )
        }
    }
}

@Preview(name = "Tablet10_02_AdminLogin", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_02_AdminLogin() {
    MyApplicationTheme {
        AdminLoginDialog(
            isAdminLoggedIn = false,
            adminName = "vervenest",
            onAdminNameChange = {},
            adminPassword = "••••••••",
            onAdminPasswordChange = {},
            loginError = null,
            onLoginSubmit = {},
            onLogout = {},
            onDismiss = {}
        )
    }
}

@Preview(name = "Tablet10_03_AdminUnlockedFeed", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_03_AdminUnlockedFeed() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = UserSessionEntity(isAdmin = true, isSessionRegistered = true, userName = "Admin vervenest"),
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = true,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost1,
                comments = sampleComments,
                userSession = UserSessionEntity(isAdmin = true),
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {},
                showDeleteAction = true
            )
        }
    }
}

@Preview(name = "Tablet10_04_CreatePostForm", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_04_CreatePostForm() {
    MyApplicationTheme {
        CreatePostDialog(
            userSession = UserSessionEntity(isAdmin = true, userName = "Admin vervenest"),
            existingPosts = emptyList(),
            onDismiss = {},
            onSubmitPost = { _, _, _, _, _, _, _ -> }
        )
    }
}

@Preview(name = "Tablet10_05_SelectAndPreviewImage", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_05_SelectAndPreviewImage() {
    MyApplicationTheme {
        CreatePostDialog(
            userSession = UserSessionEntity(isAdmin = true, userName = "Admin vervenest"),
            existingPosts = emptyList(),
            onDismiss = {},
            onSubmitPost = { _, _, _, _, _, _, _ -> }
        )
    }
}

@Preview(name = "Tablet10_06_PublishedPostInFeed", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_06_PublishedPostInFeed() {
    MyApplicationTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            TopMissionBar(
                userSession = UserSessionEntity(isAdmin = true, isSessionRegistered = true, userName = "Admin vervenest"),
                searchQuery = "",
                onSearchChange = {},
                onResetSessionClick = {},
                isAdminLoggedIn = true,
                onAdminClick = {}
            )
            PostCard(
                post = samplePost2WithImage,
                comments = emptyList(),
                userSession = UserSessionEntity(isAdmin = true),
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {},
                showDeleteAction = true
            )
        }
    }
}

@Preview(name = "Tablet10_07_PostInteractions", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_07_PostInteractions() {
    MyApplicationTheme {
        PostCard(
            post = samplePost1,
            comments = sampleComments,
            userSession = UserSessionEntity(isSessionRegistered = true, userName = "Citizen Voice"),
            onCardClick = {},
            onCommentClick = {},
            onLikeClick = {}
        )
    }
}

@Preview(name = "Tablet10_08_StoryDetailAndComments", widthDp = 800, heightDp = 1280, showBackground = true)
@Composable
fun Tablet10_08_StoryDetailAndComments() {
    MyApplicationTheme {
        ExpandedPostDialog(
            post = samplePost1,
            comments = sampleComments,
            userSession = UserSessionEntity(isSessionRegistered = true, userName = "Citizen Voice"),
            onClose = {},
            onLikeClick = {},
            onCommentPromptClick = {},
            onInlineCommentSubmit = { _, _ -> }
        )
    }
}
