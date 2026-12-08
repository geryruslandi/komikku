package tachiyomi.domain.vault.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.vault.VaultLockSettings
import tachiyomi.domain.vault.VaultSession

/**
 * Persisted state of the private vault.
 *
 * The handoff flag is a one-shot value: it is written before the app restarts into the vault and
 * cleared as soon as the new process starts. Any other process start (killed app, crash, reboot,
 * normal relaunch) must come back to the standard library, so the vault session never survives
 * process death.
 *
 * [vaultExclusiveExtensions] and the lock settings are the exception to the per-profile split on
 * purpose: the standard profile must know which extensions to hide, and these settings describe
 * the vault itself and are read before [VaultSession.init] activates the profile.
 */
class VaultPreferences(
    private val preferenceStore: PreferenceStore,
) {

    fun pendingEnter() = preferenceStore.getBoolean(Preference.appStateKey(KEY_PENDING_ENTER), false)

    /**
     * Seconds the vault stays unlocked after the app leaves the foreground; -1 means never.
     *
     * Deliberately not wrapped in [VaultSession.profileKey]: this instance can be created before
     * [VaultSession.init] reads the one-shot handoff, so a profile-scoped key would bind to the
     * wrong profile.
     */
    val lockAfter: Preference<Int> = preferenceStore.getInt(
        KEY_LOCK_AFTER,
        VaultLockSettings.DEFAULT_LOCK_AFTER_SECONDS,
    )

    /**
     * Whether turning the screen off ends the vault session.
     *
     * Deliberately not wrapped in [VaultSession.profileKey] for the same reason as [lockAfter].
     */
    val lockOnScreenOff: Preference<Boolean> = preferenceStore.getBoolean(KEY_LOCK_ON_SCREEN_OFF, true)

    fun lockSettings(): VaultLockSettings = VaultLockSettings(
        lockAfterSeconds = lockAfter.get(),
        lockOnScreenOff = lockOnScreenOff.get(),
    )

    /**
     * Extensions (package names) that only appear while the private vault is active.
     *
     * Deliberately not wrapped in [VaultSession.profileKey]: both profiles read the same set.
     */
    val vaultExclusiveExtensions: Preference<Set<String>> =
        preferenceStore.getStringSet(KEY_VAULT_EXCLUSIVE_EXTENSIONS, emptySet())

    companion object {
        const val KEY_PENDING_ENTER = "vault_pending_enter"
        const val KEY_LOCK_AFTER = "vault_lock_after"
        const val KEY_LOCK_ON_SCREEN_OFF = "vault_lock_on_screen_off"
        const val KEY_VAULT_EXCLUSIVE_EXTENSIONS = "vault_exclusive_extensions"

        /**
         * Whether [pkgName] must be hidden from the current profile.
         */
        fun isHidden(
            pkgName: String,
            exclusive: Set<String>,
            vaultActive: Boolean = VaultSession.isActive,
        ): Boolean = !vaultActive && pkgName in exclusive
    }
}
