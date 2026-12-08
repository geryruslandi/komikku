package tachiyomi.domain.vault

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.SAME_THREAD)
class VaultSessionTest {

    @AfterEach
    fun reset() {
        VaultSession.init(active = false)
    }

    @Test
    fun `id based preference keys are isolated per profile`() {
        VaultSession.init(active = false)
        VaultSession.profileKey("default_category") shouldBe "default_category"
        VaultSession.isVaultKey("default_category") shouldBe false

        VaultSession.init(active = true)
        VaultSession.profileKey("default_category") shouldBe "default_category__vault"
        VaultSession.isVaultKey("default_category__vault") shouldBe true
    }

    @Test
    fun `short background keeps the vault unlocked`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 20_000L) shouldBe false

        VaultSession.onAppForegrounded()
        VaultSession.shouldEndSessionOnForeground(now = 40_000L) shouldBe false
        VaultSession.requiresAuth.value shouldBe false
    }

    @Test
    fun `background of 30 seconds or more ends the session`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 30_999L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe true
    }

    @Test
    fun `screen off ends the session`() {
        VaultSession.init(active = true)
        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true

        VaultSession.onAppForegrounded()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `configured background timeout is applied`() {
        VaultSession.init(active = true, settings = VaultLockSettings(lockAfterSeconds = 60))
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 60_999L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 61_000L) shouldBe true
    }

    @Test
    fun `immediate timeout ends the session on any background`() {
        VaultSession.init(active = true, settings = VaultLockSettings(lockAfterSeconds = VaultLockSettings.IMMEDIATELY))
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 1_000L) shouldBe true
    }

    @Test
    fun `never timeout keeps the session in the background`() {
        VaultSession.init(active = true, settings = VaultLockSettings(lockAfterSeconds = VaultLockSettings.NEVER))
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 100_000_000L) shouldBe false

        // Screen-off locking is still enabled by default.
        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true
    }

    @Test
    fun `disabling screen off lock keeps the session`() {
        VaultSession.init(active = true, settings = VaultLockSettings(lockOnScreenOff = false))
        VaultSession.onAuthenticated()

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false

        // The background timeout still applies.
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe true
    }

    @Test
    fun `updating settings applies without restarting the session`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.updateSettings(VaultLockSettings(lockAfterSeconds = 60))
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 61_000L) shouldBe true
    }

    @Test
    fun `disabling screen off lock clears a pending screen off`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true

        VaultSession.updateSettings(VaultLockSettings(lockOnScreenOff = false))
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `init resets custom lock settings`() {
        VaultSession.init(
            active = true,
            settings = VaultLockSettings(
                lockAfterSeconds = VaultLockSettings.NEVER,
                lockOnScreenOff = false,
            ),
        )
        VaultSession.init(active = true)

        VaultSession.onAuthenticated()
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe true

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true
    }

    @Test
    fun `pausing the background timeout keeps the session in the background`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.toggleBackgroundTimeout() shouldBe true
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe true

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 100_000_000L) shouldBe false
    }

    @Test
    fun `screen off still ends a paused session`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()
        VaultSession.toggleBackgroundTimeout()

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true
    }

    @Test
    fun `pausing does not bypass a disabled screen off lock`() {
        VaultSession.init(active = true, settings = VaultLockSettings(lockOnScreenOff = false))
        VaultSession.onAuthenticated()
        VaultSession.toggleBackgroundTimeout()

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `init resets the paused background timeout`() {
        VaultSession.init(active = true)
        VaultSession.toggleBackgroundTimeout()
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe true

        VaultSession.init(active = true)
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe false
    }

    @Test
    fun `marking the session as ending clears the paused background timeout`() {
        VaultSession.init(active = true)
        VaultSession.toggleBackgroundTimeout()
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe true

        VaultSession.markSessionEnding()
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe false
    }

    @Test
    fun `setting the timeout to never clears the paused background timeout`() {
        VaultSession.init(active = true)
        VaultSession.toggleBackgroundTimeout()
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe true

        VaultSession.updateSettings(VaultLockSettings(lockAfterSeconds = VaultLockSettings.NEVER))
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe false
        VaultSession.canPauseBackgroundTimeout shouldBe false
    }

    @Test
    fun `paused background timeout survives a finite timeout update`() {
        VaultSession.init(active = true)
        VaultSession.toggleBackgroundTimeout()

        VaultSession.updateSettings(VaultLockSettings(lockAfterSeconds = 60))
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe true
    }

    @Test
    fun `toggling the background timeout outside the vault is ignored`() {
        VaultSession.init(active = false)

        VaultSession.canPauseBackgroundTimeout shouldBe false
        VaultSession.toggleBackgroundTimeout() shouldBe false
        VaultSession.isBackgroundTimeoutDisabled.value shouldBe false
    }

    @Test
    fun `foregrounding resets the background timer`() {
        VaultSession.init(active = true)
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.onAppForegrounded()
        VaultSession.shouldEndSessionOnForeground(now = 100_000L) shouldBe false
    }

    @Test
    fun `deferring the end requires the credential again and resets the timers`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe true

        VaultSession.deferEndSession()

        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 61_000L) shouldBe false
    }

    @Test
    fun `deferring the end clears a pending screen off`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()
        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true

        VaultSession.deferEndSession()

        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `standard profile never expires`() {
        VaultSession.init(active = false)
        VaultSession.onAppBackgrounded(now = 0L)
        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 100_000L) shouldBe false
    }

    @Test
    fun `backgrounding while authenticating does not start the timer`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticating()
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 100_000L) shouldBe false

        VaultSession.onAuthenticated()
        VaultSession.onAppBackgrounded(now = 101_000L)
        VaultSession.shouldEndSessionOnForeground(now = 130_999L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 131_000L) shouldBe true
    }

    @Test
    fun `authentication state survives a short background`() {
        VaultSession.init(active = true)
        VaultSession.requiresAuth.value shouldBe true

        VaultSession.onAuthenticated()
        VaultSession.requiresAuth.value shouldBe false

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe false

        VaultSession.onAuthenticationDismissed()
        VaultSession.requiresAuth.value shouldBe true
    }

    @Test
    fun `session ending flag is reset on init`() {
        VaultSession.init(active = true)
        VaultSession.isSessionEnding shouldBe false

        VaultSession.markSessionEnding()
        VaultSession.isSessionEnding shouldBe true

        VaultSession.init(active = true)
        VaultSession.isSessionEnding shouldBe false
    }
}
