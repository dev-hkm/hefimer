package com.hefimer.app.data.network

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hefimer.app.MainActivity
import com.hefimer.app.R
import com.hefimer.app.data.local.HefimerStorage
import com.hefimer.app.data.model.DeviceTransfer
import com.hefimer.app.data.model.formatBytes
import com.hefimer.app.ui.theme.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

object LinkOfferNotifier {
    const val CHANNEL_OFFERS = "hefimer_link_offers"
    const val CHANNEL_STATUS = "hefimer_link_status"
    const val ACTION_DECIDE_OFFER = "com.hefimer.app.ACTION_DECIDE_LINK_OFFER"
    const val ACTION_OPEN_LINK = "com.hefimer.app.ACTION_OPEN_LINK"
    const val EXTRA_TRANSFER_ID = "transfer_id"
    const val EXTRA_TRANSFER_NAME = "transfer_name"
    const val EXTRA_DROP_CODE = "drop_code"
    const val EXTRA_DECISION = "decision"

    private val _syncEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val syncEvents = _syncEvents.asSharedFlow()

    fun emitSyncEvent(transferId: String) {
        _syncEvents.tryEmit(transferId)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_OFFERS,
                    tr("Hefimer Link Offers", "Đề nghị nhận từ Hefimer Link"),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = tr(
                        "Incoming transfers with quick Accept / Decline buttons",
                        "Thông báo tệp đến kèm nút Nhận ngay / Từ chối nhanh",
                    )
                },
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_STATUS,
                    tr("Transfer Status", "Trạng thái tải tệp"),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    fun notificationIdFor(transferId: String): Int = 40000 + (transferId.hashCode() and 0x7FFF)

    fun cancelOfferNotification(context: Context, transferId: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.cancel(notificationIdFor(transferId))
    }

    fun showIncomingOfferNotification(context: Context, transfer: DeviceTransfer) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val sender = transfer.senderName?.ifBlank { null } ?: tr("Linked device", "Thiết bị đã liên kết")
        val sizePart = if (transfer.sizeBytes > 0L) " (${formatBytes(transfer.sizeBytes)})" else ""
        val codePart = if (transfer.dropCode.isNotBlank()) " • #${transfer.dropCode}" else ""

        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_LINK
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationIdFor(transfer.id),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun actionBroadcast(decision: String, offset: Int): PendingIntent {
            val intent = Intent(context, LinkOfferActionReceiver::class.java).apply {
                action = ACTION_DECIDE_OFFER
                putExtra(EXTRA_TRANSFER_ID, transfer.id)
                putExtra(EXTRA_TRANSFER_NAME, transfer.name)
                putExtra(EXTRA_DROP_CODE, transfer.dropCode)
                putExtra(EXTRA_DECISION, decision)
            }
            return PendingIntent.getBroadcast(
                context,
                notificationIdFor(transfer.id) + offset,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_OFFERS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(tr("Incoming from $sender", "Tệp gửi đến từ $sender"))
            .setContentText("${transfer.name}$sizePart$codePart")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(
                0,
                tr("Accept", "Nhận ngay"),
                actionBroadcast("approve", 1),
            )
            .addAction(
                0,
                tr("Decline", "Từ chối"),
                actionBroadcast("decline", 2),
            )
            .build()

        runCatching { nm.notify(notificationIdFor(transfer.id), notif) }
    }

    fun showStatusNotification(context: Context, title: String, message: String, id: Int) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(id, notif) }
    }
}

class LinkOfferActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != LinkOfferNotifier.ACTION_DECIDE_OFFER) return
        val transferId = intent.getStringExtra(LinkOfferNotifier.EXTRA_TRANSFER_ID).orEmpty()
        val decision = intent.getStringExtra(LinkOfferNotifier.EXTRA_DECISION).orEmpty()
        val transferName = intent.getStringExtra(LinkOfferNotifier.EXTRA_TRANSFER_NAME).orEmpty()
        val dropCode = intent.getStringExtra(LinkOfferNotifier.EXTRA_DROP_CODE).orEmpty()
        if (transferId.isBlank() || (decision != "approve" && decision != "decline")) return

        val appCtx = context.applicationContext
        LinkOfferNotifier.cancelOfferNotification(appCtx, transferId)
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val storage = HefimerStorage(appCtx)
                val deviceApi = DeviceApiClient(storage)
                deviceApi.decideTransfer(transferId, decision)
                LinkOfferNotifier.emitSyncEvent(transferId)

                if (decision == "approve") {
                    val sync = runCatching { deviceApi.sync() }.getOrNull()
                    val transfer = sync?.incoming?.firstOrNull { it.id == transferId }
                    val payload = transfer?.payload
                    if (transfer != null && transfer.kind == "file" && payload != null) {
                        deviceApi.updateTransferStatus(transferId, "downloading")
                        val r2 = R2Service(appCtx)
                        val rootE2eeKey = payload["e2eeKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        val filesArr = payload["files"] as? JsonArray
                        if (filesArr != null && filesArr.isNotEmpty()) {
                            for (elem in filesArr) {
                                val obj = elem as? JsonObject ?: continue
                                val name = obj["fileName"]?.jsonPrimitive?.contentOrNull ?: transfer.name
                                val key = obj["e2eeKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: rootE2eeKey
                                val objKey = obj["objectKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                                if (objKey != null) {
                                    val r2Url = r2.getDownloadUrl(objKey)
                                    DownloadHelper.streamDirectUrlToDownloads(appCtx, r2Url, name, e2eeKey = key)
                                } else {
                                    val url = listOf("fileUrl", "url", "raw_url", "downloadUrl")
                                        .firstNotNullOfOrNull { obj[it]?.jsonPrimitive?.contentOrNull?.takeIf { u -> u.startsWith("https://", true) } }
                                        ?: continue
                                    DownloadHelper.downloadFile(appCtx, url, name, e2eeKey = key)
                                }
                                delay(250L)
                            }
                        } else {
                            val name = payload["fileName"]?.jsonPrimitive?.contentOrNull ?: transfer.name
                            val objKey = payload["objectKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                            if (objKey != null) {
                                val r2Url = r2.getDownloadUrl(objKey)
                                DownloadHelper.streamDirectUrlToDownloads(appCtx, r2Url, name, e2eeKey = rootE2eeKey)
                            } else {
                                val url = listOf("fileUrl", "url", "raw_url", "downloadUrl")
                                    .firstNotNullOfOrNull { payload[it]?.jsonPrimitive?.contentOrNull?.takeIf { u -> u.startsWith("https://", true) } }
                                if (!url.isNullOrBlank()) {
                                    DownloadHelper.downloadFile(appCtx, url, name, e2eeKey = rootE2eeKey)
                                }
                            }
                        }
                        deviceApi.updateTransferStatus(transferId, "received")
                        LinkOfferNotifier.emitSyncEvent(transferId)
                        LinkOfferNotifier.showStatusNotification(
                            appCtx,
                            tr("Download Complete", "Đã tải xong tệp"),
                            tr("Saved ${transfer.name.ifBlank { transferName }} to Downloads", "Đã lưu ${transfer.name.ifBlank { transferName }} vào Downloads"),
                            LinkOfferNotifier.notificationIdFor(transferId) + 1000,
                        )
                    } else if (transfer?.kind == "text" && dropCode.isNotBlank()) {
                        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
                            action = Intent.ACTION_VIEW
                            data = android.net.Uri.parse("${HefimerApiConfig.SITE_ORIGIN}/?code=$dropCode")
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        appCtx.startActivity(openIntent)
                    }
                }
            } catch (e: Throwable) {
                if (decision == "approve") {
                    LinkOfferNotifier.showStatusNotification(
                        appCtx,
                        tr("Quick accept failed", "Nhận nhanh thất bại"),
                        e.message ?: tr("Open Hefimer to retry", "Mở Hefimer để thử lại"),
                        LinkOfferNotifier.notificationIdFor(transferId) + 1000,
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
