package com.vervenest.mnc

import com.vervenest.mnc.data.CommentEntity
import com.vervenest.mnc.data.PostEntity
import com.vervenest.mnc.data.UserSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissionLogicTest {

    @Test
    fun testUserSessionState() {
        val guestSession = UserSessionEntity(
            id = 1,
            isSessionRegistered = false,
            userName = "",
            userPhone = ""
        )
        assertFalse("Guest session must not be registered", guestSession.isSessionRegistered)

        val verifiedSession = guestSession.copy(
            isSessionRegistered = true,
            userName = "Dr. Ambedkar Scholar",
            userPhone = "+91 9876543210"
        )
        assertTrue("Verified session must be registered", verifiedSession.isSessionRegistered)
        assertEquals("Dr. Ambedkar Scholar", verifiedSession.userName)
        assertEquals("+91 9876543210", verifiedSession.userPhone)
    }

    @Test
    fun testPostEntityLikeToggle() {
        val post = PostEntity(
            id = 1,
            type = "VIDEO",
            authorName = "Arvind Kumar",
            authorTitle = "Youth Reformer",
            title = "Equality Summit",
            content = "Youth speaking against caste barriers.",
            category = "Youth Reform",
            likesCount = 10,
            isLiked = false
        )

        // Like post
        val likedPost = post.copy(
            isLiked = true,
            likesCount = post.likesCount + 1
        )
        assertEquals(11, likedPost.likesCount)
        assertTrue(likedPost.isLiked)

        // Unlike post
        val unlikedPost = likedPost.copy(
            isLiked = false,
            likesCount = (likedPost.likesCount - 1).coerceAtLeast(0)
        )
        assertEquals(10, unlikedPost.likesCount)
        assertFalse(unlikedPost.isLiked)
    }

    @Test
    fun testPhoneMaskingLogic() {
        fun maskPhone(phone: String): String {
            val clean = phone.trim()
            return if (clean.length >= 8) {
                val prefix = clean.take(4)
                val suffix = clean.takeLast(3)
                "$prefix****$suffix"
            } else {
                "Verified Phone"
            }
        }

        assertEquals("+91 ****210", maskPhone("+91 9876543210"))
        assertEquals("9876****123", maskPhone("9876543123"))
        assertEquals("Verified Phone", maskPhone("123"))
    }

    @Test
    fun testCommentEntityCreation() {
        val comment = CommentEntity(
            id = 101,
            postId = 1,
            authorName = "Priya Sharma",
            authorPhone = "+91 ****321",
            commentText = "Great initiative towards equality for all!",
            timestamp = System.currentTimeMillis()
        )

        assertEquals(101L, comment.id)
        assertEquals(1L, comment.postId)
        assertEquals("Priya Sharma", comment.authorName)
        assertTrue(comment.commentText.isNotEmpty())
    }

    @Test
    fun testSearchFilteringLogic() {
        val posts = listOf(
            PostEntity(
                id = 1,
                title = "Inter-caste Marriage Empowerment",
                content = "Support couples building a casteless society.",
                authorName = "Sita Devi",
                authorTitle = "Advocate",
                category = "Legal Aid",
                type = "POST"
            ),
            PostEntity(
                id = 2,
                title = "Youth Dialogues on Social Harmony",
                content = "Students gathering across universities in New Delhi.",
                authorName = "Vikram Singh",
                authorTitle = "Student Organizer",
                category = "Education",
                type = "VIDEO"
            )
        )

        val query = "marriage"
        val filtered = posts.filter {
            it.title.contains(query, ignoreCase = true) ||
            it.content.contains(query, ignoreCase = true) ||
            it.authorName.contains(query, ignoreCase = true)
        }

        assertEquals(1, filtered.size)
        assertEquals("Inter-caste Marriage Empowerment", filtered[0].title)

        val nonMatching = posts.filter {
            it.title.contains("xyz123", ignoreCase = true)
        }
        assertTrue(nonMatching.isEmpty())
    }

    @Test
    fun testVerificationValidationRules() {
        fun validate(name: String, phone: String): Pair<String?, String?> {
            val nameError = if (name.trim().length < 2) "Name must be at least 2 characters" else null
            val digitsOnly = phone.filter { it.isDigit() }
            val phoneError = if (digitsOnly.length < 8) "Please enter a valid phone number" else null
            return Pair(nameError, phoneError)
        }

        // Invalid cases
        val (errName1, errPhone1) = validate("", "123")
        assertEquals("Name must be at least 2 characters", errName1)
        assertEquals("Please enter a valid phone number", errPhone1)

        val (errName2, errPhone2) = validate("A", "9876543210")
        assertEquals("Name must be at least 2 characters", errName2)
        assertEquals(null, errPhone2)

        // Valid case
        val (errNameValid, errPhoneValid) = validate("Ravi Kumar", "+91 98765 43210")
        assertEquals(null, errNameValid)
        assertEquals(null, errPhoneValid)
    }

    @Test
    fun testDarkModeToggleState() {
        var isDarkMode = false
        fun toggle() {
            isDarkMode = !isDarkMode
        }

        assertFalse(isDarkMode)
        toggle()
        assertTrue(isDarkMode)
        toggle()
        assertFalse(isDarkMode)
    }

    @Test
    fun testCommentReplyGroupingAndCreation() {
        val rootComment = CommentEntity(
            id = 1,
            postId = 1,
            authorName = "Kavitha Sharma",
            authorPhone = "+91 98****4421",
            commentText = "Leading by example!",
            parentCommentId = null,
            replyToAuthorName = null
        )

        val reply1 = CommentEntity(
            id = 2,
            postId = 1,
            authorName = "Arvind Kumar",
            authorPhone = "+91 91****0034",
            commentText = "Thank you Kavitha!",
            parentCommentId = 1L,
            replyToAuthorName = "Kavitha Sharma"
        )

        val reply2 = CommentEntity(
            id = 3,
            postId = 1,
            authorName = "Vikram Patil",
            authorPhone = "+91 97****8910",
            commentText = "Count me in as well!",
            parentCommentId = 1L,
            replyToAuthorName = "Arvind Kumar"
        )

        val allComments = listOf(rootComment, reply1, reply2)

        val rootList = allComments.filter { it.parentCommentId == null }
        val repliesForRoot = allComments.filter { it.parentCommentId == rootComment.id }

        assertEquals(1, rootList.size)
        assertEquals("Kavitha Sharma", rootList[0].authorName)

        assertEquals(2, repliesForRoot.size)
        assertEquals("Arvind Kumar", repliesForRoot[0].authorName)
        assertEquals("Kavitha Sharma", repliesForRoot[0].replyToAuthorName)
        assertEquals("Vikram Patil", repliesForRoot[1].authorName)
        assertEquals("Arvind Kumar", repliesForRoot[1].replyToAuthorName)
    }
}
