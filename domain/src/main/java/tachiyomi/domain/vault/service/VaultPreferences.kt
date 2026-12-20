package tachiyomi.domain.vault.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.vault.VaultCloseSettings
import tachiyomi.domain.vault.VaultSession

/**
 * Persisted state of the private vault.
 *
 * The handoff flag is a one-shot value: it is written before the app restarts into the vault and
 * cleared as soon as the new process starts. Any other process start (killed app, crash, reboot,
 * normal relaunch) must come back to the standard library, so the vault session never survives
 * process death.
 *
 * [vaultExclusiveExtensions] and the closing settings are the exception to the per-profile split
 * on purpose: the standard profile must know which extensions to hide, and these settings describe
 * the vault itself and are read before [VaultSession.init] activates the profile.
 */
class VaultPreferences(
    private val preferenceStore: PreferenceStore,
) {

    fun pendingEnter() = preferenceStore.getBoolean(Preference.appStateKey(KEY_PENDING_ENTER), false)

    /**
     * Seconds the vault stays open after the app leaves the foreground; -1 means never close.
     *
     * Deliberately not wrapped in [VaultSession.profileKey]: this instance can be created before
     * [VaultSession.init] reads the one-shot handoff, so a profile-scoped key would bind to the
     * wrong profile.
     */
    val closeAfter: Preference<Int> = preferenceStore.getInt(
        KEY_CLOSE_AFTER,
        VaultCloseSettings.DEFAULT_CLOSE_AFTER_SECONDS,
    )

    /**
     * Whether turning the screen off closes the vault and returns to the standard library.
     *
     * Deliberately not wrapped in [VaultSession.profileKey] for the same reason as [closeAfter].
     */
    val closeOnScreenOff: Preference<Boolean> = preferenceStore.getBoolean(KEY_CLOSE_ON_SCREEN_OFF, true)

    fun closeSettings(): VaultCloseSettings = VaultCloseSettings(
        closeAfterSeconds = closeAfter.get(),
        closeOnScreenOff = closeOnScreenOff.get(),
    )

    /**
     * Extensions (package names) that only appear while the private vault is active.
     *
     * Extensions installed from a store in the vault are added automatically.
     *
     * Deliberately not wrapped in [VaultSession.profileKey]: both profiles read the same set.
     */
    val vaultExclusiveExtensions: Preference<Set<String>> =
        preferenceStore.getStringSet(KEY_VAULT_EXCLUSIVE_EXTENSIONS, emptySet())

    companion object {
        const val KEY_PENDING_ENTER = "vault_pending_enter"

        // The strings keep their original "lock" wording so values set before the lock/close
        // terminology was corrected are not lost. They are not user-visible.
        const val KEY_CLOSE_AFTER = "vault_lock_after"
        const val KEY_CLOSE_ON_SCREEN_OFF = "vault_lock_on_screen_off"
        const val KEY_VAULT_EXCLUSIVE_EXTENSIONS = "vault_exclusive_extensions"

        /**
         * Whether [pkgName] must be hidden from the current profile.
         */
        fun isHidden(
            pkgName: String,
            exclusive: Set<String>,
            vaultActive: Boolean = VaultSession.isActive,
        ): Boolean = !vaultActive && pkgName in exclusive

        /**
         * Whether an extension associated with a saved store (when [hasStore] is true) is
         * vault-exclusive. Every store saved while the vault is active belongs to the vault-only
         * database, so its extensions are always vault-exclusive; standard stores never are.
         */
        fun isFromVaultStore(
            hasStore: Boolean,
            vaultActive: Boolean = VaultSession.isActive,
        ): Boolean = vaultActive && hasStore
    }
}
