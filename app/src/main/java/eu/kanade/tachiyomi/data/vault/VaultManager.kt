package eu.kanade.tachiyomi.data.vault

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.preference.PreferenceManager
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.util.system.cancelVaultNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.Constants
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.vault.VaultSession
import tachiyomi.domain.vault.service.VaultPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.system.exitProcess

/**
 * Switches between the standard library and the private vault.
 *
 * The switch itself is always done through an app restart: the database driver, cover cache and
 * download directory are selected once at startup from the one-shot handoff, so no query or
 * transaction can ever run against the wrong database.
 *
 * The vault is a process-scoped session. The persisted flag only covers the restart that enters
 * the vault; any other process start (killed app, crash, reboot) returns to the standard library.
 */
object VaultManager {

    private data class PendingSwitch(
        val enter: Boolean,
        val cancelOnUnlock: Boolean,
    )

    /**
     * Watches a switch that has to wait for downloads, updates or backups without keeping an
     * activity alive. The process is restarted as soon as the work finishes.
     */
    private val switchScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var pendingSwitch: PendingSwitch? = null
    private var pendingSwitchJob: Job? = null

    fun isDeviceSecure(context: Context): Boolean {
        if (context.getSystemService<KeyguardManager>()?.isDeviceSecure != true) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true

        return BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Critical writes and downloads must never be interrupted by the process exit that follows a
     * profile switch.
     */
    fun canSwitch(context: Context): Boolean {
        // Resolving the manager restores the active profile's download queue, so a download that
        // is still running or waiting for network also blocks the switch.
        val downloadManager = Injekt.get<DownloadManager>()
        return !downloadManager.isRunning &&
            !DownloadJob.isRunning(context) &&
            !BackupRestoreJob.isRunning(context) &&
            !BackupCreateJob.isAutoJobRunning(context) &&
            !BackupCreateJob.isManualJobRunning(context) &&
            !SyncDataJob.isRunning(context) &&
            !LibraryUpdateJob.isRunning(context)
    }

    /**
     * Switches profiles now, or as soon as the running downloads, updates and backups finish.
     *
     * @return true when the switch started immediately (or the target profile is already active).
     */
    fun requestSwitch(context: Context, enter: Boolean, cancelOnUnlock: Boolean = false): Boolean {
        val appContext = context.applicationContext
        if (enter == VaultSession.isActive) return true

        if (canSwitch(appContext)) {
            pendingSwitch = null
            pendingSwitchJob?.cancel()
            pendingSwitchJob = null
            if (enter) enter(appContext) else close(appContext)
            return true
        }

        pendingSwitch = PendingSwitch(enter, cancelOnUnlock)
        if (pendingSwitchJob?.isActive != true) {
            pendingSwitchJob = switchScope.launch {
                while (true) {
                    delay(1_000)
                    val pending = pendingSwitch ?: break
                    if (pending.enter == VaultSession.isActive) {
                        pendingSwitch = null
                        break
                    }
                    if (canSwitch(appContext)) {
                        pendingSwitch = null
                        if (pending.enter) enter(appContext) else close(appContext)
                        break
                    }
                }
            }
        }
        return false
    }

    /**
     * Cancels the pending return to the standard library that was queued by the session expiry.
     * A switch requested by the user is kept.
     */
    fun onVaultUnlocked() {
        if (pendingSwitch?.cancelOnUnlock == true) {
            pendingSwitch = null
            pendingSwitchJob?.cancel()
            pendingSwitchJob = null
        }
    }

    /**
     * Reads and clears the one-shot handoff written by [enter].
     *
     * Must only be called in the main app process, before the database driver is created.
     */
    fun consumePendingEnter(context: Context): Boolean {
        val pending = Injekt.get<VaultPreferences>().pendingEnter().get()

        // commit() instead of apply(): the handoff must not survive a process restart.
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit(commit = true) {
                putBoolean(Preference.appStateKey(VaultPreferences.KEY_PENDING_ENTER), false)
                // Remove the persisted active flag used by builds before the one-shot handoff.
                remove(Preference.appStateKey(LEGACY_ACTIVE_KEY))
            }

        return pending
    }

    fun enter(context: Context) {
        pendingSwitch = null
        setPendingEnter(context, pending = true)
    }

    fun close(context: Context) {
        pendingSwitch = null
        // Vault notifications carry library content and must not survive in the standard library.
        context.cancelVaultNotifications()
        VaultSession.markSessionEnding()
        logcat(LogPriority.INFO, tag = "VaultManager") { "Switching to the standard library" }
        setPendingEnter(context, pending = false)
    }

    private fun setPendingEnter(context: Context, pending: Boolean) {
        // commit() instead of apply(): the process is killed right after this call.
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit(commit = true) {
                putBoolean(Preference.appStateKey(VaultPreferences.KEY_PENDING_ENTER), pending)
            }

        restart(context)
    }

    private fun restart(context: Context) {
        val intent = Intent()
            .setClassName(context, Constants.MAIN_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        exitProcess(0)
    }
}

private const val LEGACY_ACTIVE_KEY = "vault_active"
