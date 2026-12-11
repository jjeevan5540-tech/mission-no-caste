package com.vervenest.mnc.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "user_session")
data class UserSessionEntity(
    @PrimaryKey
    val id: Int = 1,
    val isSessionRegistered: Boolean = false,
    val userName: String = "",
    val userPhone: String = "",
    val registeredAt: Long = 0L,
    val isAdmin: Boolean = false
)
