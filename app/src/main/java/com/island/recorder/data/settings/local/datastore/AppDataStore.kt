package com.island.recorder.data.settings.local.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class AppDataStore(
    private val dataStore: DataStore<Preferences>
) {
    val data: Flow<Preferences> = dataStore.data

    companion object {
        val VIDEO_QUALITY: Preferences.Key<String> = stringPreferencesKey("video_quality")
        val VIDEO_BITRATE: Preferences.Key<String> = stringPreferencesKey("video_bitrate")
        val SCREEN_ORIENTATION: Preferences.Key<String> = stringPreferencesKey("screen_orientation")
        val FRAME_RATE: Preferences.Key<String> = stringPreferencesKey("frame_rate")
        val AUDIO_SOURCE: Preferences.Key<String> = stringPreferencesKey("audio_source")
        val VIDEO_CODEC: Preferences.Key<String> = stringPreferencesKey("video_codec")
        val SHOW_TOUCHES: Preferences.Key<Boolean> = booleanPreferencesKey("show_touches")
        val SKIP_START_CONFIRMATION: Preferences.Key<Boolean> =
            booleanPreferencesKey("skip_start_confirmation")
        val STOP_ON_LOCK_SCREEN: Preferences.Key<Boolean> =
            booleanPreferencesKey("stop_on_lock_screen")
        val BYPASS_SCREEN_SHARE_PROTECTION: Preferences.Key<Boolean> =
            booleanPreferencesKey("bypass_screen_share_protection")
        val BYPASS_ANDROID_SCREEN_SHARE_PROTECTION: Preferences.Key<Boolean> =
            booleanPreferencesKey("bypass_android_screen_share_protection")
        val BYPASS_COLOROS_SCREEN_SHARE_PROTECTION: Preferences.Key<Boolean> =
            booleanPreferencesKey("bypass_coloros_screen_share_protection")
        val BYPASS_FOCUS_ISLAND: Preferences.Key<Boolean> = booleanPreferencesKey("bypass_focus_island")
        val TILE_STYLE: Preferences.Key<String> = stringPreferencesKey("tile_style")
        val STORAGE_TREE_URI: Preferences.Key<String> = stringPreferencesKey("storage_tree_uri")
        val AUTHORIZER: Preferences.Key<String> = stringPreferencesKey("authorizer")
        val HIDE_LAUNCHER_ICON: Preferences.Key<Boolean> =
            booleanPreferencesKey("hide_launcher_icon")
        val LIVE_UPDATE_NOTIFICATION: Preferences.Key<Boolean> =
            booleanPreferencesKey("live_update_notification")
        val MORE_GALLERY_SUPPORT: Preferences.Key<Boolean> =
            booleanPreferencesKey("more_gallery_support")
        val FIRST_LAUNCH: Preferences.Key<Boolean> = booleanPreferencesKey("first_launch")
    }

    suspend fun putString(key: Preferences.Key<String>, value: String) {
        dataStore.edit { it[key] = value }
    }

    fun getString(key: Preferences.Key<String>, default: String = ""): Flow<String> =
        dataStore.data.map { it[key] ?: default }

    suspend fun putBoolean(key: Preferences.Key<Boolean>, value: Boolean) {
        dataStore.edit { it[key] = value }
    }

    fun getBoolean(key: Preferences.Key<Boolean>, default: Boolean = false): Flow<Boolean> =
        dataStore.data.map { it[key] ?: default }
}
