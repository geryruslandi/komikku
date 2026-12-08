package tachiyomi.domain.vault

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process state of the private vault.
 *
 * A vault session only lives inside one app process: it is started by the one-shot handoff in
 * [tachiyomi.domain.vault.service.VaultPreferences] and is never persisted. The session also
 * expires according to [VaultLockSettings]: after the configured time in the background and,
 * optionally, when the screen is turned off. The background timeout can be paused temporarily
 * from the reader for the lifetime of the session.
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
     * authentication. It is not reset when the app is backgrounded: the session instead ends
     * after the configured background timeout or, if enabled, when the screen is turned off.
     */
    val requiresAuth: StateFlow<Boolean> = _requiresAuth.asStateFlow()

    private val _isBackgroundTimeoutDisabled = MutableStateFlow(false)

    /**
     * Whether the background timeout was temporarily paused from the reader.
     *
     * Only the elapsed background time is ignored. Screen-off locking, the configured `Never`
     * timeout, manual locking and process death still end the session. The pause is never
     * persisted and is cleared when the session starts or starts ending.
     */
    val isBackgroundTimeoutDisabled: StateFlow<Boolean> = _isBackgroundTimeoutDisabled.asStateFlow()

    /**
     * Whether the configured timeout is finite, so the reader can offer the temporary pause.
     */
    val canPauseBackgroundTimeout: Boolean
        get() = isActive && settings.lockAfterSeconds >= 0

    /**
     * Set while the device credential prompt is in flight so backgrounding the app for the prompt
     * itself does not start the background timer.
     */
    @Volatile
    var isAuthenticating: Boolean = false
        private set

    @Volatile
    private var backgroundedAt: Long? = null

    @Volatile
    private var screenTurnedOff: Boolean = false

    /**
     * Lock behavior of the active vault session. Defaults reproduce the previous fixed behavior.
     */
    @Volatile
    private var settings: VaultLockSettings = VaultLockSettings()

    /**
     * Set just before the app restarts into the standard library. Prevents the credential prompt
     * from opening while the process is being torn down.
     */
    @Volatile
    var isSessionEnding: Boolean = false
        private set

    fun init(active: Boolean, settings: VaultLockSettings = VaultLockSettings()) {
        _isActive = active
        this.settings = settings
        _requiresAuth.value = true
        _isBackgroundTimeoutDisabled.value = false
        isAuthenticating = false
        backgroundedAt = null
        screenTurnedOff = false
        isSessionEnding = false
    }

    fun updateSettings(settings: VaultLockSettings) {
        this.settings = settings
        // Dropping the pending flag keeps a disabled screen-off lock from ending the session on
        // the next foreground.
        if (!settings.lockOnScreenOff) {
            screenTurnedOff = false
        }
        // With no background timeout there is nothing to pause.
        if (settings.lockAfterSeconds < 0) {
            _isBackgroundTimeoutDisabled.value = false
        }
    }

    /**
     * Toggles the temporary background timeout pause and returns the new state.
     */
    fun toggleBackgroundTimeout(): Boolean {
        if (!canPauseBackgroundTimeout) {
            _isBackgroundTimeoutDisabled.value = false
            return false
        }
        _isBackgroundTimeoutDisabled.value = !_isBackgroundTimeoutDisabled.value
        return _isBackgroundTimeoutDisabled.value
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
        // The user is still authenticating, so this must not count as idle time.
        if (isAuthenticating) return
        backgroundedAt = now
    }

    fun onScreenOff() {
        if (!isActive) return
        if (!settings.lockOnScreenOff) return
        screenTurnedOff = true
    }

    /**
     * Whether the vault must be closed when the app next comes to the foreground.
     */
    fun shouldEndSessionOnForeground(now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!isActive) return false
        if (screenTurnedOff) return true
        if (_isBackgroundTimeoutDisabled.value) return false
        val backgroundedAt = backgroundedAt ?: return false
        val lockAfterSeconds = settings.lockAfterSeconds
        if (lockAfterSeconds < 0) return false
        return now - backgroundedAt >= lockAfterSeconds * 1_000L
    }

    fun onAppForegrounded() {
        backgroundedAt = null
        screenTurnedOff = false
    }

    /**
     * Keeps the vault alive when it should end while work that must not be interrupted is
     * running. The credential is required again and the expiry timers are cleared, so the next
     * background expiry or lock action can switch profiles.
     */
    fun deferEndSession() {
        _requiresAuth.value = true
        backgroundedAt = null
        screenTurnedOff = false
    }

    fun markSessionEnding() {
        isSessionEnding = true
        // The vault is about to revert to the standard library; never carry the pause over.
        _isBackgroundTimeoutDisabled.value = false
    }

    /**
     * Keys that hold IDs belonging to the active database (categories, manga ids for cover
     * metadata, ...) must not be shared between the standard library and the vault.
     */
    fun profileKey(key: String): String = if (isActive) "$key$KEY_SUFFIX" else key

    fun isVaultKey(key: String): Boolean = key.endsWith(KEY_SUFFIX)
}
