package eu.kanade.tachiyomi.util.system

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationChannelGroupCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.NotificationManagerCompat.NotificationWithIdAndTag
import androidx.core.content.PermissionChecker
import androidx.core.content.getSystemService
import tachiyomi.domain.vault.VaultSession
import tachiyomi.presentation.core.R

val Context.notificationManager: NotificationManager
    get() = getSystemService()!!

// KMK -->
private const val VAULT_NOTIFICATION_TAG = "vault"

private fun vaultNotificationTag(): String? {
    return if (VaultSession.isActive) VAULT_NOTIFICATION_TAG else null
}
// KMK <--

fun Context.notify(id: Int, channelId: String, block: (NotificationCompat.Builder.() -> Unit)? = null) {
    val notification = notificationBuilder(channelId, block).build()
    this.notify(id, notification)
}

fun Context.notify(id: Int, notification: Notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        PermissionChecker.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
        PermissionChecker.PERMISSION_GRANTED
    ) {
        return
    }

    // KMK -->
    NotificationManagerCompat.from(this).notify(vaultNotificationTag(), id, notification)
    // KMK <--
}

fun Context.notify(notificationWithIdAndTags: List<NotificationWithIdAndTag>) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        PermissionChecker.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
        PermissionChecker.PERMISSION_GRANTED
    ) {
        return
    }

    NotificationManagerCompat.from(this).notify(notificationWithIdAndTags)
}

fun Context.cancelNotification(id: Int) {
    // KMK -->
    NotificationManagerCompat.from(this).cancel(vaultNotificationTag(), id)
    // KMK <--
}

// KMK -->
/**
 * Removes every notification posted while the private vault was active, so its content cannot
 * leak into the standard library.
 */
fun Context.cancelVaultNotifications() {
    val manager = NotificationManagerCompat.from(this)
    notificationManager.activeNotifications
        .filter { it.tag == VAULT_NOTIFICATION_TAG }
        .forEach { manager.cancel(it.tag, it.id) }
}
// KMK <--

/**
 * Helper method to create a notification builder.
 *
 * @param id the channel id.
 * @param block the function that will execute inside the builder.
 * @return a notification to be displayed or updated.
 */
fun Context.notificationBuilder(
    channelId: String,
    block: (NotificationCompat.Builder.() -> Unit)? = null,
): NotificationCompat.Builder {
    val builder = NotificationCompat.Builder(this, channelId)
        .setColor(getColor(R.color.accent_blue))
    if (block != null) {
        builder.block()
    }
    return builder
}

/**
 * Helper method to build a notification channel group.
 *
 * @param channelId the channel id.
 * @param block the function that will execute inside the builder.
 * @return a notification channel group to be displayed or updated.
 */
fun buildNotificationChannelGroup(
    channelId: String,
    block: (NotificationChannelGroupCompat.Builder.() -> Unit),
): NotificationChannelGroupCompat {
    val builder = NotificationChannelGroupCompat.Builder(channelId)
    builder.block()
    return builder.build()
}

/**
 * Helper method to build a notification channel.
 *
 * @param channelId the channel id.
 * @param channelImportance the channel importance.
 * @param block the function that will execute inside the builder.
 * @return a notification channel to be displayed or updated.
 */
fun buildNotificationChannel(
    channelId: String,
    channelImportance: Int,
    block: (NotificationChannelCompat.Builder.() -> Unit),
): NotificationChannelCompat {
    val builder = NotificationChannelCompat.Builder(channelId, channelImportance)
    builder.block()
    return builder.build()
}
