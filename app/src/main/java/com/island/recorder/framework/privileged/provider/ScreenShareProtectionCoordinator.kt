package com.island.recorder.framework.privileged.provider

import android.content.Context
import android.util.AtomicFile
import com.island.recorder.framework.privileged.core.execution.runtime.ScreenShareProtectionSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Owns the original platform values from before the projection consent request. */
class ScreenShareProtectionCoordinator(
    context: Context,
    private val privilegedOperations: PrivilegedOperationProvider
) {
    private val pendingFile = AtomicFile(File(context.noBackupFilesDir, "screen_share_restore.json"))
    private val mutex = Mutex()
    private val processId = UUID.randomUUID().toString()

    data class Preparation(
        val token: String?,
        val success: Boolean,
        val restored: Boolean = true,
        val inUse: Boolean = false,
        val failedAndroid: Boolean = false,
        val failedColorOs: Boolean = false
    )

    suspend fun prepare(android: Boolean, colorOs: Boolean): Preparation =
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                if (!android && !colorOs) return@withLock Preparation(null, true)
                // Never restore an active request in this process. A prior process cannot own
                // a live recording, so retry its pending restoration before a new request.
                val existing = readPending()
                if (existing?.processId == processId && existing.owner != Owner.RECOVERY) {
                    return@withLock Preparation(null, false, inUse = true)
                }
                if (existing != null || hasPendingFile()) {
                    if (!recoverPendingLocked()) {
                        return@withLock Preparation(null, false, false)
                    }
                }
                if (!runCatching { privilegedOperations.refreshSelectedAuthorizerStatus() }
                        .getOrDefault(false)) {
                    return@withLock Preparation(null, false, failedAndroid = android,
                        failedColorOs = colorOs)
                }

                val androidOriginal = if (android) readWithRetries(true, false) else null
                if (android && androidOriginal == null) {
                    return@withLock Preparation(null, false, failedAndroid = true)
                }
                val colorOsOriginal = if (colorOs) readWithRetries(false, true) else null
                if (colorOs && colorOsOriginal == null) {
                    return@withLock Preparation(null, false, failedColorOs = true)
                }
                val original = ScreenShareProtectionSettings(
                    androidDisabled = androidOriginal?.androidDisabled,
                    colorOsEnabled = colorOsOriginal?.colorOsEnabled
                )
                val token = UUID.randomUUID().toString()
                val pending = Pending(
                    token = token,
                    processId = processId,
                    owner = Owner.ACTIVITY,
                    settings = original.copy(restoreAndroid = android, restoreColorOs = colorOs)
                )
                // Persist the original values and all possibly modified keys before the first write.
                if (!writePending(pending)) {
                    return@withLock Preparation(null, false, failedAndroid = android,
                        failedColorOs = colorOs)
                }

                val androidApplied = !android || disableWithRetries(android = true)
                val colorOsApplied = !colorOs || disableWithRetries(android = false)
                if (!androidApplied || !colorOsApplied) {
                    val restored = restorePendingLocked(token)
                    return@withLock Preparation(null, false, restored,
                        failedAndroid = !androidApplied,
                        failedColorOs = !colorOsApplied)
                }
                Preparation(token, true)
            }
        }

    suspend fun handOff(token: String): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            val pending = readPending() ?: return@withLock false
            if (pending.token != token || pending.processId != processId ||
                pending.owner != Owner.ACTIVITY
            ) return@withLock false
            writePending(pending.copy(owner = Owner.SERVICE))
        }
    }

    suspend fun isHandedOff(token: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val pending = readPending()
            pending?.token == token && pending.processId == processId &&
                pending.owner == Owner.SERVICE
        }
    }

    suspend fun restore(token: String): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock { restorePendingLocked(token) }
    }

    suspend fun restoreIfActivityOwned(token: String): Boolean =
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                val pending = readPending() ?: return@withLock true
                if (pending.token != token || pending.owner != Owner.ACTIVITY) {
                    return@withLock true
                }
                restorePendingLocked(token)
            }
        }

    suspend fun recoverPending(): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock { recoverPendingLocked() }
    }

    suspend fun pendingPlatforms(): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val settings = readPending()?.settings
            Pair(settings?.restoreAndroid == true, settings?.restoreColorOs == true)
        }
    }

    private suspend fun recoverPendingLocked(): Boolean {
        val pending = readPending() ?: return !hasPendingFile()
        if (pending.processId == processId && pending.owner != Owner.RECOVERY) return true
        Timber.w("Recovering pending screen share protection for owner=${pending.owner}")
        return restorePendingLocked(pending.token)
    }

    private suspend fun readWithRetries(android: Boolean, colorOs: Boolean): ScreenShareProtectionSettings? {
        repeat(RETRIES) { attempt ->
            runCatching {
                privilegedOperations.readPlatformScreenShareProtection(android, colorOs)
            }.getOrNull()?.let { return it }
            if (attempt < RETRIES - 1) delay(RETRY_DELAY_MS)
        }
        return null
    }

    private suspend fun disableWithRetries(android: Boolean): Boolean {
        repeat(RETRIES) { attempt ->
            if (runCatching {
                    privilegedOperations.disablePlatformScreenShareProtection(android, !android)
                }.getOrDefault(false)) {
                return true
            }
            if (attempt < RETRIES - 1) delay(RETRY_DELAY_MS)
        }
        return false
    }

    private suspend fun restorePendingLocked(token: String): Boolean {
        var pending = readPending() ?: return !hasPendingFile()
        if (pending.token != token) return false
        if (!pending.settings.restoreAndroid && !pending.settings.restoreColorOs) {
            return deletePending()
        }
        if (!runCatching { privilegedOperations.refreshSelectedAuthorizerStatus() }
                .getOrDefault(false)) {
            writePending(pending.copy(owner = Owner.RECOVERY))
            return false
        }

        if (pending.settings.restoreAndroid) {
            if (restoreWithRetries(pending.settings, android = true)) {
                pending = pending.copy(settings = pending.settings.copy(restoreAndroid = false))
                if (!writePending(pending)) return false
            }
        }
        if (pending.settings.restoreColorOs) {
            if (restoreWithRetries(pending.settings, android = false)) {
                pending = pending.copy(settings = pending.settings.copy(restoreColorOs = false))
                if (!writePending(pending)) return false
            }
        }
        if (pending.settings.restoreAndroid || pending.settings.restoreColorOs) {
            writePending(pending.copy(owner = Owner.RECOVERY))
            return false
        }
        return deletePending()
    }

    private suspend fun restoreWithRetries(settings: ScreenShareProtectionSettings, android: Boolean): Boolean {
        repeat(RETRIES) { attempt ->
            if (runCatching {
                    privilegedOperations.restorePlatformScreenShareProtection(settings, android, !android)
                }.getOrDefault(false)) {
                return true
            }
            if (attempt < RETRIES - 1) delay(RETRY_DELAY_MS)
        }
        return false
    }

    private fun readPending(): Pending? = try {
        val json = JSONObject(String(pendingFile.readFully(), Charsets.UTF_8))
        Pending(
            token = json.getString("token"),
            processId = json.getString("processId"),
            owner = Owner.valueOf(json.getString("owner")),
            settings = ScreenShareProtectionSettings(
                androidDisabled = json.getStringOrNull("androidOriginal"),
                colorOsEnabled = json.getStringOrNull("colorOsOriginal"),
                restoreAndroid = json.getBoolean("restoreAndroid"),
                restoreColorOs = json.getBoolean("restoreColorOs")
            )
        )
    } catch (_: FileNotFoundException) {
        null
    } catch (e: Exception) {
        Timber.e(e, "Cannot read pending screen share protection; retaining record")
        null
    }

    private fun writePending(pending: Pending): Boolean = try {
        val json = JSONObject().apply {
            put("token", pending.token)
            put("processId", pending.processId)
            put("owner", pending.owner.name)
            put("androidOriginal", pending.settings.androidDisabled ?: JSONObject.NULL)
            put("colorOsOriginal", pending.settings.colorOsEnabled ?: JSONObject.NULL)
            put("restoreAndroid", pending.settings.restoreAndroid)
            put("restoreColorOs", pending.settings.restoreColorOs)
        }
        val stream = pendingFile.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            pendingFile.finishWrite(stream)
            true
        } catch (e: Exception) {
            pendingFile.failWrite(stream)
            throw e
        }
    } catch (e: Exception) {
        Timber.e(e, "Cannot persist pending screen share protection")
        false
    }

    private fun deletePending(): Boolean = try {
        pendingFile.delete()
        !hasPendingFile()
    } catch (e: Exception) {
        Timber.e(e, "Cannot clear restored screen share protection record")
        false
    }

    private fun JSONObject.getStringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)

    private fun hasPendingFile(): Boolean {
        val base = pendingFile.baseFile
        // An unfinished .new file cannot precede a settings write: prepare waits for finishWrite.
        return base.exists() || File("${base.path}.bak").exists()
    }

    private data class Pending(
        val token: String,
        val processId: String,
        val owner: Owner,
        val settings: ScreenShareProtectionSettings
    )

    private enum class Owner { ACTIVITY, SERVICE, RECOVERY }

    private companion object {
        const val RETRIES = 3
        const val RETRY_DELAY_MS = 200L
    }
}
