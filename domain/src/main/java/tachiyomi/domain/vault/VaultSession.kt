package tachiyomi.domain.vault

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process state of the private vault.
 *
 * A vault session only lives inside one app process: it is started by the one-shot handoff in
 * [tachiyomi.domain.vault.service.VaultPreferences] and is never persisted.
 *
 * The vault locks itself (asks for the device credential) whenever the app leaves the foreground
 * or the screen is turned off. [VaultCloseSettings] additionally controls when the session ends and
 * the app returns to the standard library: after the configured background time (the close
 * timeout) and, optionally, when the screen is turned off. The close timeout can be paused
 * temporarily from the reader for the lifetime of the session.
 */
object VaultSession {

    const val KEY_SUFFIX = "__vault"

    @Volatile
    private var _isActive: Boolean = false

    val isActive: Boolean
        get() = _isActive

    private val _requiresAuth = MutableStateFlow(true)

    /**
     * Whether the private vault is waiting for the device credential.
     *
     * Starts as `true` on every vault process start and becomes `false` after a successful
     * authentication. It becomes `true` again when the app leaves the foreground or the screen is
     * turned off, so returning to the app always asks for the credential before content is shown.
     */
    val requiresAuth: StateFlow<Boolean> = _requiresAuth.asStateFlow()

    private val _isCloseTimeoutPaused = MutableStateFlow(false)

    /**
     * Whether the background close timeout was temporarily paused from the reader.
     *
     * Only the elapsed background time is ignored. Leaving the app still locks the vault, and
     * screen-off closing, manual closing and process death still end the session. The pause is
     * never persisted and is cleared when the session starts or starts ending.
     */
    val isCloseTimeoutPaused: StateFlow<Boolean> = _isCloseTimeoutPaused.asStateFlow()

    /**
     * Whether the configured close timeout is finite, so the reader can offer the temporary pause.
     */
    val canPauseCloseTimeout: Boolean
        get() = isActive && closeSettings.closeAfterSeconds >= 0

    /**
     * Set while the device credential prompt is in flight so backgrounding the app for the prompt
     * itself does not lock the vault or start the close timer.
     */
    @Volatile
    var isAuthenticating: Boolean = false
        private set

    @Volatile
    private var backgroundedAt: Long? = null

    @Volatile
    private var screenTurnedOff: Boolean = false

    /**
     * Closing behavior of the active vault session.
     */
    @Volatile
    private var closeSettings: VaultCloseSettings = VaultCloseSettings()

    /**
     * Set just before the app restarts into the standard library. Prevents the credential prompt
     * from opening while the process is being torn down.
     */
    @Volatile
    var isSessionEnding: Boolean = false
        private set

    fun init(active: Boolean, closeSettings: VaultCloseSettings = VaultCloseSettings()) {
        _isActive = active
        this.closeSettings = closeSettings
        _requiresAuth.value = true
        _isCloseTimeoutPaused.value = false
        isAuthenticating = false
        backgroundedAt = null
        screenTurnedOff = false
        isSessionEnding = false
    }

    fun updateCloseSettings(closeSettings: VaultCloseSettings) {
        this.closeSettings = closeSettings
        // Dropping the pending flag keeps a disabled screen-off close from ending the session on
        // the next foreground.
        if (!closeSettings.closeOnScreenOff) {
            screenTurnedOff = false
        }
        // With no close timeout there is nothing to pause.
        if (closeSettings.closeAfterSeconds < 0) {
            _isCloseTimeoutPaused.value = false
        }
    }

    /**
     * Toggles the temporary close timeout pause and returns the new state.
     */
    fun toggleCloseTimeout(): Boolean {
        if (!canPauseCloseTimeout) {
            _isCloseTimeoutPaused.value = false
            return false
        }
        _isCloseTimeoutPaused.value = !_isCloseTimeoutPaused.value
        return _isCloseTimeoutPaused.value
    }

    fun onAuthenticating() {
        isAuthenticating = true
    }

    fun onAuthenticated() {
        isAuthenticating = false
        _requiresAuth.value = false
    }

    fun onAuthenticationDismissed() {
        isAuthenticating = false
        _requiresAuth.value = true
    }

    fun onAppBackgrounded(now: Long = SystemClock.elapsedRealtime()) {
        if (!isActive) return
        // The system credential screen can move the app to the background on older versions.
        // The user is still authenticating, so this must not lock the vault or count as idle time.
        if (isAuthenticating) return
        // Losing focus locks the vault immediately. The close timeout below only decides whether
        // returning to the app shows the unlock prompt or returns to the standard library.
        _requiresAuth.value = true
        backgroundedAt = now
    }

    fun onScreenOff() {
        if (!isActive) return
        if (isAuthenticating) return
        // A screen-off always locks the vault, even when closing on screen-off is disabled.
        _requiresAuth.value = true
        if (!closeSettings.closeOnScreenOff) return
        screenTurnedOff = true
    }

    /**
     * Whether the vault must be closed when the app next comes to the foreground.
     */
    fun shouldEndSessionOnForeground(now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!isActive) return false
        if (screenTurnedOff) return true
        if (_isCloseTimeoutPaused.value) return false
        val backgroundedAt = backgroundedAt ?: return false
        val closeAfterSeconds = closeSettings.closeAfterSeconds
        if (closeAfterSeconds < 0) return false
        return now - backgroundedAt >= closeAfterSeconds * 1_000L
    }

    fun onAppForegrounded() {
        backgroundedAt = null
        screenTurnedOff = false
    }

    /**
     * Keeps the vault alive when it should close while work that must not be interrupted is
     * running. The credential is required again and the expiry timers are cleared, so the next
     * background expiry or close action can switch profiles.
     */
    fun deferEndSession() {
        _requiresAuth.value = true
        backgroundedAt = null
        screenTurnedOff = false
    }

    fun markSessionEnding() {
        isSessionEnding = true
        // The vault is about to revert to the standard library; never carry the pause over.
        _isCloseTimeoutPaused.value = false
    }

    /**
     * Keys that hold IDs belonging to the active database (categories, manga ids for cover
     * metadata, ...) must not be shared between the standard library and the vault.
     */
    fun profileKey(key: String): String = if (isActive) "$key$KEY_SUFFIX" else key

    fun isVaultKey(key: String): Boolean = key.endsWith(KEY_SUFFIX)
}
