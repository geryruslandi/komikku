package eu.kanade.presentation.more.settings.screen

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.data.CreateBackupScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.more.settings.widget.BasePreferenceWidget
import eu.kanade.presentation.more.settings.widget.PrefsHorizontalPadding
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.vault.VaultManager
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.vault.VaultCloseSettings
import tachiyomi.domain.vault.VaultSession
import tachiyomi.domain.vault.service.VaultPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * All private vault configuration: lock behavior and vault-only backup/restore actions.
 *
 * Only available while the vault is active so the standard library does not reveal it.
 */
object SettingsVaultScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsVaultScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = KMR.strings.private_vault

    override fun isEnabled(): Boolean = VaultSession.isActive

    @Composable
    override fun getPreferences(): List<Preference> {
        val vaultPreferences = remember { Injekt.get<VaultPreferences>() }
        return buildList(2) {
            add(getCloseBehaviorGroup(vaultPreferences))
            add(getBackupAndRestoreGroup())
        }
    }

    @Composable
    private fun getCloseBehaviorGroup(
        vaultPreferences: VaultPreferences,
    ): Preference.PreferenceGroup {
        val closeAfterEntries = persistentMapOf(
            VaultCloseSettings.IMMEDIATELY to stringResource(
                KMR.strings.private_vault_close_after_immediately,
            ),
            15 to stringResource(KMR.strings.private_vault_close_after_seconds, 15),
            VaultCloseSettings.DEFAULT_CLOSE_AFTER_SECONDS to stringResource(
                KMR.strings.private_vault_close_after_seconds,
                VaultCloseSettings.DEFAULT_CLOSE_AFTER_SECONDS,
            ),
            60 to pluralStringResource(MR.plurals.lock_after_mins, count = 1, 1),
            120 to pluralStringResource(MR.plurals.lock_after_mins, count = 2, 2),
            300 to pluralStringResource(MR.plurals.lock_after_mins, count = 5, 5),
            600 to pluralStringResource(MR.plurals.lock_after_mins, count = 10, 10),
            1800 to pluralStringResource(MR.plurals.lock_after_mins, count = 30, 30),
            VaultCloseSettings.NEVER to stringResource(MR.strings.lock_never),
        )

        return Preference.PreferenceGroup(
            title = stringResource(KMR.strings.private_vault_close_behavior),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.InfoPreference(
                    stringResource(KMR.strings.private_vault_close_info),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = vaultPreferences.closeAfter,
                    entries = closeAfterEntries,
                    title = stringResource(KMR.strings.private_vault_close_after),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = vaultPreferences.closeOnScreenOff,
                    title = stringResource(KMR.strings.private_vault_close_on_screen_off),
                    subtitle = stringResource(KMR.strings.private_vault_close_on_screen_off_summary),
                ),
            ),
        )
    }

    @Composable
    private fun getBackupAndRestoreGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        var showLockDialog by remember { mutableStateOf(false) }

        val chooseRestoreBackup = rememberLauncherForActivityResult(
            object : ActivityResultContracts.GetContent() {
                override fun createIntent(context: Context, input: String): Intent {
                    val intent = super.createIntent(context, input)
                    return Intent.createChooser(intent, context.stringResource(KMR.strings.private_vault_restore))
                }
            },
        ) {
            if (it == null) {
                context.toast(MR.strings.file_null_uri_error)
                return@rememberLauncherForActivityResult
            }
            navigator.push(RestoreBackupScreen(it.toString(), isVault = true))
        }

        val chooseImportBackup = rememberLauncherForActivityResult(
            object : ActivityResultContracts.GetContent() {
                override fun createIntent(context: Context, input: String): Intent {
                    val intent = super.createIntent(context, input)
                    return Intent.createChooser(intent, context.stringResource(KMR.strings.private_vault_import))
                }
            },
        ) {
            if (it == null) {
                context.toast(MR.strings.file_null_uri_error)
                return@rememberLauncherForActivityResult
            }
            navigator.push(
                RestoreBackupScreen(
                    uri = it.toString(),
                    isVault = true,
                    titleRes = KMR.strings.private_vault_import,
                ),
            )
        }

        if (showLockDialog) {
            AlertDialog(
                onDismissRequest = { showLockDialog = false },
                title = { Text(text = stringResource(KMR.strings.private_vault_close)) },
                text = { Text(text = stringResource(KMR.strings.private_vault_close_confirm)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showLockDialog = false
                            if (!VaultManager.requestSwitch(context, enter = false)) {
                                context.toast(KMR.strings.private_vault_job_running)
                            }
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showLockDialog = false }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(KMR.strings.private_vault_backup_restore),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.InfoPreference(
                    stringResource(KMR.strings.private_vault_active_info),
                ),
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(KMR.strings.private_vault_backup_restore),
                ) {
                    BasePreferenceWidget(
                        subcomponent = {
                            MultiChoiceSegmentedButtonRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(intrinsicSize = IntrinsicSize.Min)
                                    .padding(horizontal = PrefsHorizontalPadding),
                            ) {
                                SegmentedButton(
                                    modifier = Modifier.fillMaxHeight(),
                                    checked = false,
                                    onCheckedChange = {
                                        navigator.push(CreateBackupScreen(isVault = true))
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                                ) {
                                    Text(stringResource(KMR.strings.private_vault_backup))
                                }
                                SegmentedButton(
                                    modifier = Modifier.fillMaxHeight(),
                                    checked = false,
                                    onCheckedChange = {
                                        if (BackupRestoreJob.isRunning(context)) {
                                            context.toast(MR.strings.restore_in_progress)
                                        } else {
                                            chooseRestoreBackup.launch("*/*")
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                                ) {
                                    Text(stringResource(KMR.strings.private_vault_restore))
                                }
                            }
                        },
                    )
                },
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.private_vault_import),
                    subtitle = stringResource(KMR.strings.private_vault_import_summary),
                    onClick = {
                        if (BackupRestoreJob.isRunning(context)) {
                            context.toast(MR.strings.restore_in_progress)
                        } else {
                            chooseImportBackup.launch("*/*")
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.private_vault_close),
                    subtitle = stringResource(KMR.strings.private_vault_close_summary),
                    onClick = { showLockDialog = true },
                ),
                Preference.PreferenceItem.InfoPreference(
                    stringResource(KMR.strings.private_vault_security_note),
                ),
            ),
        )
    }
}
