package com.github.kr328.clash.util

import android.os.DeadObjectException
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.service.remote.IClashManager
import com.github.kr328.clash.service.remote.IProfileManager
import com.github.kr328.clash.service.remote.IRemoteService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

private suspend fun obtainRemoteService(): IRemoteService {
    Remote.service.remote.peek()?.let { return it }
    Remote.ensureBound()
    withTimeoutOrNull(1600L) { Remote.service.remote.get() }?.let { return it }

    Log.w("RemoteService binding stalled > 1600ms, healing stalled bind")
    Remote.service.rebindIfStalled(1500L)
    return Remote.service.remote.get()
}

private fun Throwable.isDeadObject(): Boolean {
    return this is DeadObjectException || this.cause is DeadObjectException
}

suspend fun <T> withClash(
    context: CoroutineContext = Dispatchers.IO,
    block: suspend IClashManager.() -> T
): T {
    while (true) {
        val remote = obtainRemoteService()

        try {
            val client = remote.clash()
            return withContext(context) { client.block() }
        } catch (e: Exception) {
            if (e.isDeadObject()) {
                Log.w("Remote services panic (clash): ${e.message}")
                Remote.service.remote.reset(remote)
                Remote.service.forceRebind()
            } else {
                throw e
            }
        }
    }
}

suspend fun <T> withProfile(
    context: CoroutineContext = Dispatchers.IO,
    block: suspend IProfileManager.() -> T
): T {
    while (true) {
        val remote = obtainRemoteService()

        try {
            val client = remote.profile()
            return withContext(context) { client.block() }
        } catch (e: Exception) {
            if (e.isDeadObject()) {
                Log.w("Remote services panic (profile): ${e.message}")
                Remote.service.remote.reset(remote)
                Remote.service.forceRebind()
            } else {
                throw e
            }
        }
    }
}
