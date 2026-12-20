package tachiyomi.domain.vault

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.vault.service.VaultPreferences

@Execution(ExecutionMode.SAME_THREAD)
class VaultPreferencesTest {

    @AfterEach
    fun tearDown() {
        VaultSession.init(active = false)
    }

    @Test
    fun `exclusive extensions are hidden only in the standard profile`() {
        val exclusive = setOf("pkg.app")

        VaultSession.init(active = false)
        VaultPreferences.isHidden("pkg.app", exclusive) shouldBe true
        VaultPreferences.isHidden("other.app", exclusive) shouldBe false

        VaultSession.init(active = true)
        VaultPreferences.isHidden("pkg.app", exclusive) shouldBe false
    }

    @Test
    fun `extensions from vault-exclusive stores are always vault-only only in the vault profile`() {
        VaultSession.init(active = false)
        VaultPreferences.isFromVaultStore(isVaultExclusive = true) shouldBe false
        VaultPreferences.isFromVaultStore(isVaultExclusive = false) shouldBe false

        VaultSession.init(active = true)
        VaultPreferences.isFromVaultStore(isVaultExclusive = true) shouldBe true
        VaultPreferences.isFromVaultStore(isVaultExclusive = false) shouldBe false
    }
}
