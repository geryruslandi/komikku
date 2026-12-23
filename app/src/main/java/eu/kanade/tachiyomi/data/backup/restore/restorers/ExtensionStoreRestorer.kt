package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ExtensionStoreRestorer(
    // KMK -->
    private val repository: ExtensionStoreRepository = Injekt.get(),
    // KMK <--
) {

    suspend operator fun invoke(
        backupStore: BackupExtensionStore,
    ) {
        // KMK -->
        val indexUrl = if (backupStore.isLegacy == null) {
            backupStore.indexUrl.removeSuffix("/index.min.json").removeSuffix("/index.json")
                .removeSuffix("/repo.json") + "/repo.json"
        } else {
            backupStore.indexUrl
        }
        repository.insertFromBackup(
            ExtensionStore(
                indexUrl = indexUrl,
                name = backupStore.name,
                badgeLabel = backupStore.badgeLabel ?: backupStore.name,
                signingKey = backupStore.signingKey,
                contact = ExtensionStore.Contact(
                    website = backupStore.contactWebsite,
                    discord = backupStore.contactDiscord,
                ),
                isLegacy = backupStore.isLegacy ?: true,
                extensionListUrl = backupStore.extensionListUrl,
            ),
        )
        // KMK <--
    }
}
