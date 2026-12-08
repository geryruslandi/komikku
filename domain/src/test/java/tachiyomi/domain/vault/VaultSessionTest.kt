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
    fun `short background locks the vault without closing it`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()
        VaultSession.requiresAuth.value shouldBe false

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 20_000L) shouldBe false

        VaultSession.onAppForegrounded()
        VaultSession.shouldEndSessionOnForeground(now = 40_000L) shouldBe false
        VaultSession.requiresAuth.value shouldBe true
    }

    @Test
    fun `background of 30 seconds or more closes the session`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 30_999L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe true
    }

    @Test
    fun `screen off locks and closes the session`() {
        VaultSession.init(active = true)
        VaultSession.onScreenOff()
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true

        VaultSession.onAppForegrounded()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `configured close timeout is applied`() {
        VaultSession.init(active = true, closeSettings = VaultCloseSettings(closeAfterSeconds = 60))
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 60_999L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 61_000L) shouldBe true
    }

    @Test
    fun `immediate close timeout closes the vault on any background`() {
        VaultSession.init(
            active = true,
            closeSettings = VaultCloseSettings(closeAfterSeconds = VaultCloseSettings.IMMEDIATELY),
        )
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 1_000L) shouldBe true
    }

    @Test
    fun `never close timeout keeps the session open in the background`() {
        VaultSession.init(
            active = true,
            closeSettings = VaultCloseSettings(closeAfterSeconds = VaultCloseSettings.NEVER),
        )
        VaultSession.onAuthenticated()

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 100_000_000L) shouldBe false

        // Closing on screen-off is still enabled by default.
        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true
    }

    @Test
    fun `disabling close on screen off keeps the session open`() {
        VaultSession.init(
            active = true,
            closeSettings = VaultCloseSettings(closeOnScreenOff = false),
        )
        VaultSession.onAuthenticated()

        VaultSession.onScreenOff()
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false

        // The background close timeout still applies.
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe true
    }

    @Test
    fun `updating close settings applies without restarting the session`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.updateCloseSettings(VaultCloseSettings(closeAfterSeconds = 60))
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.shouldEndSessionOnForeground(now = 31_000L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 61_000L) shouldBe true
    }

    @Test
    fun `disabling close on screen off clears a pending screen off`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true

        VaultSession.updateCloseSettings(VaultCloseSettings(closeOnScreenOff = false))
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `init resets custom close settings`() {
        VaultSession.init(
            active = true,
            closeSettings = VaultCloseSettings(
                closeAfterSeconds = VaultCloseSettings.NEVER,
                closeOnScreenOff = false,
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
    fun `pausing the close timeout keeps the session open in the background`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()

        VaultSession.toggleCloseTimeout() shouldBe true
        VaultSession.isCloseTimeoutPaused.value shouldBe true

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 100_000_000L) shouldBe false
    }

    @Test
    fun `screen off still closes a paused session`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticated()
        VaultSession.toggleCloseTimeout()

        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe true
    }

    @Test
    fun `pausing does not bypass a disabled close on screen off`() {
        VaultSession.init(
            active = true,
            closeSettings = VaultCloseSettings(closeOnScreenOff = false),
        )
        VaultSession.onAuthenticated()
        VaultSession.toggleCloseTimeout()

        VaultSession.onScreenOff()
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 0L) shouldBe false
    }

    @Test
    fun `init resets the paused close timeout`() {
        VaultSession.init(active = true)
        VaultSession.toggleCloseTimeout()
        VaultSession.isCloseTimeoutPaused.value shouldBe true

        VaultSession.init(active = true)
        VaultSession.isCloseTimeoutPaused.value shouldBe false
    }

    @Test
    fun `marking the session as ending clears the paused close timeout`() {
        VaultSession.init(active = true)
        VaultSession.toggleCloseTimeout()
        VaultSession.isCloseTimeoutPaused.value shouldBe true

        VaultSession.markSessionEnding()
        VaultSession.isCloseTimeoutPaused.value shouldBe false
    }

    @Test
    fun `setting the close timeout to never clears the pause`() {
        VaultSession.init(active = true)
        VaultSession.toggleCloseTimeout()
        VaultSession.isCloseTimeoutPaused.value shouldBe true

        VaultSession.updateCloseSettings(VaultCloseSettings(closeAfterSeconds = VaultCloseSettings.NEVER))
        VaultSession.isCloseTimeoutPaused.value shouldBe false
        VaultSession.canPauseCloseTimeout shouldBe false
    }

    @Test
    fun `paused close timeout survives a finite close timeout update`() {
        VaultSession.init(active = true)
        VaultSession.toggleCloseTimeout()

        VaultSession.updateCloseSettings(VaultCloseSettings(closeAfterSeconds = 60))
        VaultSession.isCloseTimeoutPaused.value shouldBe true
    }

    @Test
    fun `toggling the close timeout outside the vault is ignored`() {
        VaultSession.init(active = false)

        VaultSession.canPauseCloseTimeout shouldBe false
        VaultSession.toggleCloseTimeout() shouldBe false
        VaultSession.isCloseTimeoutPaused.value shouldBe false
    }

    @Test
    fun `foregrounding resets the close timer`() {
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
    fun `standard profile never closes`() {
        VaultSession.init(active = false)
        VaultSession.onAppBackgrounded(now = 0L)
        VaultSession.onScreenOff()
        VaultSession.shouldEndSessionOnForeground(now = 100_000L) shouldBe false
    }

    @Test
    fun `backgrounding while authenticating does not lock or start the timer`() {
        VaultSession.init(active = true)
        VaultSession.onAuthenticating()
        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 100_000L) shouldBe false

        VaultSession.onAuthenticated()
        VaultSession.requiresAuth.value shouldBe false
        VaultSession.onAppBackgrounded(now = 101_000L)
        VaultSession.requiresAuth.value shouldBe true
        VaultSession.shouldEndSessionOnForeground(now = 130_999L) shouldBe false
        VaultSession.shouldEndSessionOnForeground(now = 131_000L) shouldBe true
    }

    @Test
    fun `authentication is required after a short background`() {
        VaultSession.init(active = true)
        VaultSession.requiresAuth.value shouldBe true

        VaultSession.onAuthenticated()
        VaultSession.requiresAuth.value shouldBe false

        VaultSession.onAppBackgrounded(now = 1_000L)
        VaultSession.requiresAuth.value shouldBe true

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
