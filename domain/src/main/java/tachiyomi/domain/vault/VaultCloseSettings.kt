package tachiyomi.domain.vault

/**
 * Closing behavior of the private vault.
 *
 * The vault locks itself whenever the app leaves the foreground. These settings control when it
 * closes and returns to the standard library instead.
 *
 * The defaults match the behavior the vault had before these settings existed: it closes after 30
 * seconds in the background and when the screen is turned off.
 */
data class VaultCloseSettings(
    /**
     * Seconds the vault stays open after the app leaves the foreground before it is closed.
     *
     * [NEVER] disables the background close timeout and [IMMEDIATELY] closes the vault as soon as
     * the app comes back to the foreground.
     */
    val closeAfterSeconds: Int = DEFAULT_CLOSE_AFTER_SECONDS,
    /**
     * Whether turning the screen off closes the vault and returns to the standard library.
     *
     * The vault is still locked when the screen is turned off even when this is disabled.
     */
    val closeOnScreenOff: Boolean = true,
) {
    companion object {
        const val DEFAULT_CLOSE_AFTER_SECONDS = 30

        const val IMMEDIATELY = 0

        const val NEVER = -1
    }
}
