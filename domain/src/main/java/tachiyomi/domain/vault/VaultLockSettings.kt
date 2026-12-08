package tachiyomi.domain.vault

/**
 * Lock behavior of the private vault.
 *
 * The defaults match the behavior the vault had before these settings existed: it locks after 30
 * seconds in the background and when the screen is turned off.
 */
data class VaultLockSettings(
    /**
     * Seconds the vault stays unlocked after the app leaves the foreground.
     *
     * [NEVER] disables the background timeout and [IMMEDIATELY] ends the session as soon as the
     * app comes back to the foreground.
     */
    val lockAfterSeconds: Int = DEFAULT_LOCK_AFTER_SECONDS,
    /**
     * Whether turning the screen off ends the vault session.
     */
    val lockOnScreenOff: Boolean = true,
) {
    companion object {
        const val DEFAULT_LOCK_AFTER_SECONDS = 30

        const val IMMEDIATELY = 0

        const val NEVER = -1
    }
}
