package eu.kanade.tachiyomi.source

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DelegatedSourceContractTest {

    @Test
    fun `delegated source entry points are unique`() {
        val qualifiedNames = AndroidSourceManager.DELEGATED_SOURCES.map { it.newSourceClass.qualifiedName }

        qualifiedNames.toSet().size shouldBe qualifiedNames.size
    }
}
