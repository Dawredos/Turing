package com.turing.rider.service

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Playlist(val id: String, val name: String, val tracks: List<Track>)

/**
 * Playlist per genre (bawaan: Phonk, Galau, Touring; pengguna bisa membuat sendiri). Isinya hanya referensi ke file
 * lagu di HP (URI + judul), disimpan di SharedPreferences "myturing_playlists". Tidak ada audio yang disalin.
 * Semua fungsi dipanggil dari main thread.
 */
object MusicPlaylists {
    private const val PREFS = "myturing_playlists"
    private const val KEY = "lists"
    private const val MAX_NAME = 24

    private val _lists = MutableStateFlow<List<Playlist>>(emptyList())
    val lists: StateFlow<List<Playlist>> = _lists.asStateFlow()

    private var prefs: SharedPreferences? = null

    /** Aman dipanggil berulang. */
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val loaded = parse(p.getString(KEY, null))
        _lists.value = loaded ?: defaults().also { save() }
    }

    fun get(id: String?): Playlist? = _lists.value.firstOrNull { it.id == id }

    /** @return id playlist baru, atau null jika nama kosong / sudah dipakai. */
    fun create(name: String): String? {
        val n = name.trim().take(MAX_NAME)
        if (n.isEmpty() || _lists.value.any { it.name.equals(n, ignoreCase = true) }) return null
        val p = Playlist(UUID.randomUUID().toString().take(8), n, emptyList())
        _lists.value = _lists.value + p
        save()
        return p.id
    }

    fun delete(id: String) {
        _lists.value = _lists.value.filterNot { it.id == id }
        save()
    }

    /** Tambah lagu (tanpa duplikat). @return jumlah lagu baru. */
    fun addTracks(id: String, tracks: List<Track>): Int {
        var added = 0
        _lists.value = _lists.value.map { p ->
            if (p.id != id) p else {
                val known = p.tracks.map { it.uri }.toHashSet()
                val fresh = tracks.filter { known.add(it.uri) }
                added = fresh.size
                p.copy(tracks = p.tracks + fresh)
            }
        }
        if (added > 0) save()
        return added
    }

    fun removeTrack(id: String, uri: String) {
        _lists.value = _lists.value.map { p ->
            if (p.id == id) p.copy(tracks = p.tracks.filterNot { it.uri == uri }) else p
        }
        save()
    }

    private fun defaults() = listOf(
        Playlist("phonk", "Phonk", emptyList()),
        Playlist("galau", "Galau", emptyList()),
        Playlist("touring", "Touring", emptyList())
    )

    private fun save() {
        val arr = JSONArray()
        _lists.value.forEach { p ->
            arr.put(JSONObject().put("id", p.id).put("name", p.name).put(
                "tracks", JSONArray().also { ta ->
                    p.tracks.forEach { ta.put(JSONObject().put("u", it.uri).put("t", it.title)) }
                }
            ))
        }
        prefs?.edit()?.putString(KEY, arr.toString())?.apply()
    }

    private fun parse(json: String?): List<Playlist>? {
        if (json.isNullOrBlank()) return null
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ta = o.optJSONArray("tracks") ?: JSONArray()
                Playlist(
                    o.getString("id"), o.getString("name"),
                    (0 until ta.length()).map { j ->
                        val t = ta.getJSONObject(j)
                        Track(t.getString("u"), t.optString("t", ""))
                    }
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}
