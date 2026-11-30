package com.github.kr328.clash.remote

import android.content.Context
import android.net.Uri
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.service.StatusProvider

class StatusClient(private val context: Context) {
    private val uri: Uri
        get() {
            return Uri.Builder()
                .scheme("content")
                .authority(Authorities.STATUS_PROVIDER)
                .build()
        }

    fun currentProfile(): String? {
        return try {
            val result = context.contentResolver.call(
                uri,
                StatusProvider.METHOD_CURRENT_PROFILE,
                null,
                null
            )

            result?.getString("name")
        } catch (e: Exception) {
            Log.w("Query current profile: $e", e)

            null
        }
    }

    /**
     * Authoritatively queries `:background` [StatusProvider] for live service state.
     * Returns `null` ONLY if the ContentProvider IPC call itself threw an exception;
     * otherwise returns `(isRunning, loadedProfileNameOrNull)`.
     */
    fun queryRunningAndProfile(): Pair<Boolean, String?>? {
        return try {
            val result = context.contentResolver.call(
                uri,
                StatusProvider.METHOD_CURRENT_PROFILE,
                null,
                null
            )
            if (result == null) {
                false to null
            } else {
                true to result.getString("name")?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.w("Query running state: $e", e)
            null
        }
    }
}