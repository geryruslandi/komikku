package mihon.data.extension.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ChangedExtensionStore
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.ExtensionStoreChangedException
import mihon.domain.extension.model.ExtensionStoresRefresh
import mihon.domain.extension.model.FetchedExtensions
import mihon.domain.extension.model.NO_SIGNING_KEY
import mihon.domain.extension.model.canBeRefreshedTo
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.vault.VaultSession

class ExtensionStoreRepositoryImpl(
    private val service: ExtensionStoreService,
    // KMK -->
    private val handler: DatabaseHandler,
    private val preferenceStore: PreferenceStore,
    private val json: Json,
    // KMK <--
) : ExtensionStoreRepository {
    // KMK -->
    private val mutex = Mutex()

    private val storesPreference: Preference<List<ExtensionStore>> = preferenceStore.getObjectFromString(
        key = Preference.appStateKey(EXTENSION_STORES_KEY),
        defaultValue = emptyList(),
        serializer = { stores -> json.encodeToString(stores.map(StoredExtensionStore::from)) },
        deserializer = { raw -> json.decodeFromString<List<StoredExtensionStore>>(raw).map(StoredExtensionStore::toDomain) },
    )

    private val legacyStoresMigrated = preferenceStore.getBoolean(
        VaultSession.profileKey(Preference.appStateKey(LEGACY_STORES_MIGRATED_KEY)),
        false,
    )
    // KMK <--

    override suspend fun insert(indexUrl: String): Result<Unit> {
        // KMK -->
        ensureMigrated()
        val isVaultExclusive = VaultSession.isActive
        // KMK <--
        return service.fetch(indexUrl).mapCatching {
            // KMK -->
            upsert(it, isVaultExclusive)
            // KMK <--
        }
    }

    override suspend fun insertFromPreference(indexUrl: String, name: String) {
        // KMK -->
        upsert(
            ExtensionStore(
                indexUrl = indexUrl,
                name = name,
                badgeLabel = name,
                signingKey = NO_SIGNING_KEY,
                contact = ExtensionStore.Contact(website = indexUrl, discord = null),
                isLegacy = false,
                extensionListUrl = null,
            ),
            isVaultExclusive = false,
        )
        // KMK <--
    }

    // KMK -->
    override suspend fun insertFromBackup(store: ExtensionStore) {
        upsert(store, isVaultExclusive = false)
    }

    override suspend fun refreshAll(): ExtensionStoresRefresh {
        ensureMigrated()
        val renamed = mutableMapOf<String, String>()
        val changed = mutableListOf<ChangedExtensionStore>()
        try {
            val savedStores = getAll().associateBy { it.indexUrl }.toMutableMap()
            savedStores.values.toList().forEach { store ->
                service.fetch(store.indexUrl)
                    .mapCatching { fetched ->
                        // A refresh must not turn a saved store into another store (e.g. a repo that now
                        // points to another store's index), or that store's extensions would be listed
                        // under this store's signing key and name.
                        val allStores = mutex.withLock { storesPreference.get() }
                        if (!store.canBeRefreshedTo(fetched, allStores)) {
                            logcat(LogPriority.WARN) {
                                "Not refreshing extension store '${store.name} (${store.indexUrl})': it now serves " +
                                    "'${fetched.name} (${fetched.indexUrl})' signed by ${fetched.signingKey} " +
                                    "instead of ${store.signingKey}"
                            }
                            changed += ChangedExtensionStore(store, servedName = fetched.name)
                            return@mapCatching
                        }
                        val applied = mutex.withLock {
                            val current = storesPreference.get()
                            // The user may have removed the store while it was being fetched:
                            // don't bring it back
                            val saved = current.firstOrNull { it.indexUrl == store.indexUrl }
                                ?: return@withLock false
                            if (!saved.canBeRefreshedTo(fetched, current)) {
                                changed += ChangedExtensionStore(saved, servedName = fetched.name)
                                return@withLock false
                            }
                            val newStore = fetched.copy(isVaultExclusive = saved.isVaultExclusive)
                            val updated = current.filterNot {
                                it.indexUrl == saved.indexUrl || it.indexUrl == newStore.indexUrl
                            } + newStore
                            storesPreference.set(updated)
                            if (saved.indexUrl != newStore.indexUrl) {
                                renamed[saved.indexUrl] = newStore.indexUrl
                            }
                            true
                        }
                        savedStores.remove(store.indexUrl)
                        if (applied) {
                            savedStores[fetched.indexUrl] = fetched.copy(isVaultExclusive = store.isVaultExclusive)
                        }
                    }
                    .onFailure {
                        logcat(LogPriority.ERROR, it) {
                            "Failed to refresh extension store '${store.name} (${store.indexUrl})'"
                        }
                    }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
        return ExtensionStoresRefresh(renamed = renamed, changed = changed)
    }

    private suspend fun upsert(store: ExtensionStore, isVaultExclusive: Boolean) {
        ensureMigrated()
        mutex.withLock {
            val current = storesPreference.get()
            val existing = current.firstOrNull { it.indexUrl == store.indexUrl }
            val stored = store.copy(
                isVaultExclusive = when {
                    existing == null -> isVaultExclusive
                    // Adding or restoring a store from the standard library makes it a normal
                    // store, usable from both profiles.
                    !VaultSession.isActive -> false
                    else -> existing.isVaultExclusive
                },
            )
            storesPreference.set(current.filterNot { it.indexUrl == store.indexUrl } + stored)
        }
    }

    private suspend fun ensureMigrated() {
        if (legacyStoresMigrated.get()) return
        mutex.withLock {
            if (legacyStoresMigrated.get()) return
            migrateLegacyStoresLocked()
        }
    }

    private suspend fun migrateLegacyStoresLocked() {
        val legacyStores = try {
            handler.awaitList { extension_storeQueries.getAll(::extensionStoreMapper) }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
        val current = storesPreference.get()
        if (legacyStores.isNotEmpty()) {
            val merged = current.associateBy { it.indexUrl }.toMutableMap()
            val vaultActive = VaultSession.isActive
            legacyStores.forEach { store ->
                val existing = merged[store.indexUrl]
                if (!vaultActive) {
                    // Stores from the standard profile are normal stores. If the same URL also exists
                    // as a vault-only store, the normal store wins so both profiles can use it.
                    if (existing == null || existing.isVaultExclusive) {
                        merged[store.indexUrl] = store.copy(isVaultExclusive = false)
                    }
                } else if (existing == null) {
                    // Stores in the vault database were added while the vault was active.
                    merged[store.indexUrl] = store.copy(isVaultExclusive = true)
                }
            }
            val updated = merged.values.toList()
            if (updated != current) storesPreference.set(updated)
        }
        legacyStoresMigrated.set(true)
    }

    private fun visibleStores(stores: List<ExtensionStore>): List<ExtensionStore> {
        return if (VaultSession.isActive) stores else stores.filterNot { it.isVaultExclusive }
    }
    // KMK <--

    override suspend fun fetchExtensions(
        // KMK -->
        disabledRepos: Set<String>,
    ): FetchedExtensions {
        // KMK <--
        // KMK -->
        ensureMigrated()
        // KMK <--
        return try {
            supervisorScope {
                // KMK -->
                val results = visibleStores(storesPreference.get())
                    // KMK <--
                    .filterNot { it.indexUrl in disabledRepos }
                    .map { store ->
                        async {
                            service.getExtensions(store).onFailure {
                                this@ExtensionStoreRepositoryImpl.logcat(LogPriority.ERROR, it) {
                                    "Failed to fetch extensions for store '${store.name} (${store.indexUrl})'"
                                }
                            }
                        }
                    }
                    .awaitAll()
                // KMK -->
                FetchedExtensions(
                    extensions = results.flatMap { it.getOrDefault(emptyList()) },
                    changedStores = results.mapNotNull {
                        (it.exceptionOrNull() as? ExtensionStoreChangedException)?.changed
                    },
                )
                // KMK <--
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            // KMK -->
            FetchedExtensions()
            // KMK <--
        }
    }

    override suspend fun getAll(): List<ExtensionStore> {
        // KMK -->
        ensureMigrated()
        return visibleStores(storesPreference.get())
        // KMK <--
    }

    override fun getAllAsFlow(): Flow<List<ExtensionStore>> {
        // KMK -->
        return flow {
            ensureMigrated()
            emitAll(
                storesPreference.changes()
                    .map(::visibleStores)
                    .distinctUntilChanged(),
            )
        }
        // KMK <--
    }

    override fun getCountAsFlow(): Flow<Long> {
        // KMK -->
        return getAllAsFlow()
            .map { it.size.toLong() }
            .distinctUntilChanged()
        // KMK <--
    }

    override suspend fun remove(indexUrl: String) {
        // KMK -->
        ensureMigrated()
        mutex.withLock {
            val current = storesPreference.get()
            val store = current.firstOrNull { it.indexUrl == indexUrl } ?: return
            if (!VaultSession.isActive && store.isVaultExclusive) return
            storesPreference.set(current.filterNot { it.indexUrl == indexUrl })
        }
        // KMK <--
    }

    private fun extensionStoreMapper(
        indexUrl: String,
        name: String,
        badgeLabel: String,
        signingKey: String,
        contactWebsite: String,
        contactDiscord: String?,
        isLegacy: Boolean,
        extensionListUrl: String?,
    ): ExtensionStore = ExtensionStore(
        indexUrl = indexUrl,
        name = name,
        badgeLabel = badgeLabel,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(
            website = contactWebsite,
            discord = contactDiscord,
        ),
        isLegacy = isLegacy,
        extensionListUrl = extensionListUrl,
    )

    // KMK -->
    @Serializable
    private data class StoredExtensionStore(
        val indexUrl: String,
        val name: String,
        val badgeLabel: String,
        val signingKey: String,
        val contactWebsite: String,
        val contactDiscord: String? = null,
        val isLegacy: Boolean,
        val extensionListUrl: String? = null,
        val isVaultExclusive: Boolean = false,
    ) {
        fun toDomain(): ExtensionStore = ExtensionStore(
            indexUrl = indexUrl,
            name = name,
            badgeLabel = badgeLabel,
            signingKey = signingKey,
            contact = ExtensionStore.Contact(
                website = contactWebsite,
                discord = contactDiscord,
            ),
            isLegacy = isLegacy,
            extensionListUrl = extensionListUrl,
            isVaultExclusive = isVaultExclusive,
        )

        companion object {
            fun from(store: ExtensionStore) = StoredExtensionStore(
                indexUrl = store.indexUrl,
                name = store.name,
                badgeLabel = store.badgeLabel,
                signingKey = store.signingKey,
                contactWebsite = store.contact.website,
                contactDiscord = store.contact.discord,
                isLegacy = store.isLegacy,
                extensionListUrl = store.extensionListUrl,
                isVaultExclusive = store.isVaultExclusive,
            )
        }
    }

    private companion object {
        const val EXTENSION_STORES_KEY = "extension_stores"
        const val LEGACY_STORES_MIGRATED_KEY = "extension_stores_migrated"
    }
    // KMK <--
}
