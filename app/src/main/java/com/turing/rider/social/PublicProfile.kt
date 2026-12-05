package com.turing.rider.social

/** Profil publik yang terlihat oleh rider lain (`profiles/<riderId>` di Firebase). */
data class PublicProfile(
    val riderId: String,
    val handle: String,
    val name: String,
    val color: Int,
    val bio: String,
    /** JPEG kecil (~96 px) dalam Base64, kosong = tanpa foto. */
    val avatar: String
)

/** Undangan masuk ke interkom (atau pemberitahuan "ditambahkan sebagai teman"). */
data class Invite(
    val key: String,
    val fromId: String,
    val fromName: String,
    val room: String,
    val at: Long
)

enum class HandleResult { OK, INVALID, TAKEN, OFFLINE, AUTH_FAILED }

enum class InviteResult { SENT, FAILED, NEED_INTERNET_MODE }
