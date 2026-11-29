package com.hefimer.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.HowToVote
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hefimer.app.data.model.HistoryItem
import com.hefimer.app.data.model.ToastType
import com.hefimer.app.data.model.formatBytes
import com.hefimer.app.data.model.formatRemainingCompact
import com.hefimer.app.ui.HefimerViewModel
import com.hefimer.app.ui.HistoryDropStatus
import com.hefimer.app.ui.components.HefimerCollapsibleScaffold
import com.hefimer.app.ui.components.HefimerHeaderIconButton
import com.hefimer.app.ui.components.MainTab
import com.hefimer.app.ui.components.copyToClipboard
import com.hefimer.app.ui.theme.AppMotion
import com.hefimer.app.ui.theme.AppleGlassVariant
import com.hefimer.app.ui.theme.HefimerColors
import com.hefimer.app.ui.theme.HefimerHaptics
import com.hefimer.app.ui.theme.JetBrainsMonoFamily
import com.hefimer.app.ui.theme.appleEntrance
import com.hefimer.app.ui.theme.appleGlassSurface
import com.hefimer.app.ui.theme.applePressable
import com.hefimer.app.ui.theme.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class HistoryFilter(val labelEn: String, val labelVi: String) {
    ALL("All", "Tất cả"),
    PINNED("Pinned", "Đã ghim"),
    DROP("Drop", "Drop"),
    POLL("Poll", "Poll"),
    SPACE("Space", "Space"),
    ROOM("Rooms", "Phòng"),
}

@Composable
fun HistoryOverlayScreen(
    vm: HefimerViewModel,
    onClose: () -> Unit,
) {
    val history by vm.history.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copiedCode by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(HistoryFilter.ALL) }
    var dropStatuses by remember { mutableStateOf<Map<String, HistoryDropStatus>>(emptyMap()) }
    var checkingCode by remember { mutableStateOf<String?>(null) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val now = System.currentTimeMillis()

    val hasExpired = remember(history, now) {
        history.any { !it.pinned && (it.isRevoked || (it.expiresAt in 1 until now)) }
    }

    val filtered = remember(history, filter) {
        when (filter) {
            HistoryFilter.ALL -> history
            HistoryFilter.PINNED -> history.filter { it.pinned }
            HistoryFilter.DROP -> history.filter { it.type in setOf("file", "r2_file", "text") }
            HistoryFilter.POLL -> history.filter { it.type == "poll" }
            HistoryFilter.SPACE -> history.filter { it.type == "space" }
            HistoryFilter.ROOM -> history.filter { it.type in setOf("room", "board") }
        }
    }

    HefimerCollapsibleScaffold(
        kicker = tr("Recent activity", "Hoạt động gần đây"),
        title = tr("History", "Lịch sử"),
        subtitle = tr(
            "Pin important codes, check view counts, or revoke active Drops anytime.",
            "Ghim mã quan trọng, xem lượt tải hoặc thu hồi mã Drop đang hoạt động.",
        ),
        bottomDockClearance = 36.dp,
        headerActions = {
            if (hasExpired) {
                HefimerHeaderIconButton(
                    icon = Icons.Rounded.CleaningServices,
                    contentDescription = tr("Clean expired", "Dọn mục hết hạn"),
                    onClick = { vm.pruneExpiredHistory() },
                )
            }
            if (history.isNotEmpty()) {
                HefimerHeaderIconButton(
                    icon = Icons.Rounded.DeleteOutline,
                    contentDescription = tr("Clear history", "Xóa lịch sử"),
                    onClick = {
                        vm.requestConfirm(
                            title = tr("Clear Recent History?", "Xóa lịch sử gần đây?"),
                            message = tr(
                                "This removes all ${history.size} saved items from local history.",
                                "Thao tác này sẽ xóa toàn bộ ${history.size} mục khỏi lịch sử trên thiết bị.",
                            ),
                            confirmLabel = tr("Clear History", "Xóa lịch sử"),
                            onConfirm = { vm.clearHistory() },
                        )
                    },
                )
            }
            HefimerHeaderIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = tr("Close", "Đóng"),
                onClick = onClose,
            )
        },
    ) {
        // Smart Filter Chips
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            HistoryFilter.entries.forEach { f ->
                val active = filter == f
                val chipBg by animateColorAsState(
                    targetValue = if (active) HefimerColors.White else HefimerColors.White06,
                    animationSpec = tween(AppMotion.Fast, easing = AppMotion.AppleSilk),
                    label = "hist_filter_bg",
                )
                Text(
                    text = tr(f.labelEn, f.labelVi),
                    color = if (active) HefimerColors.Black else HefimerColors.White70,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(chipBg)
                        .border(1.dp, if (active) HefimerColors.White else HefimerColors.White12, CircleShape)
                        .applePressable(pressedScale = 0.94f) {
                            HefimerHaptics.tick(context)
                            filter = f
                        }
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.History, null, tint = HefimerColors.White20, modifier = Modifier.size(48.dp))
                Text(
                    text = if (history.isEmpty()) {
                        tr("No recent history", "Chưa có lịch sử gần đây")
                    } else {
                        tr("No items in this filter", "Không có mục nào trong bộ lọc này")
                    },
                    color = HefimerColors.White40,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 560.dp),
            ) {
                itemsIndexed(
                    items = filtered,
                    key = { _, it -> "${it.code}_${it.action}_${it.createdAt}" },
                ) { idx, item ->
                    val liveStatus = dropStatuses[item.code]
                    val isExpired = item.isRevoked ||
                        (liveStatus != null && !liveStatus.active) ||
                        (item.expiresAt in 1 until now)
                    val isSentDrop = item.action == "sent" && item.type in setOf("file", "r2_file", "text")

                    HistoryItemCard(
                        item = item,
                        timeLabel = timeFmt.format(Date(item.createdAt)),
                        isExpired = isExpired,
                        liveStatus = liveStatus,
                        checkingStatus = checkingCode == item.code,
                        copied = copiedCode == item.code,
                        isSentDrop = isSentDrop,
                        modifier = Modifier.appleEntrance(idx.coerceAtMost(8)),
                        onOpen = {
                            onClose()
                            when (item.type) {
                                "space" -> {
                                    vm.setSpaceJoinCode(item.code)
                                    vm.setSpaceLobbyMode("join")
                                    vm.selectTab(MainTab.EXPLORE)
                                    vm.openOverlay(com.hefimer.app.ui.AppOverlay.SpaceHub)
                                }
                                "room" -> {
                                    vm.setRoomsSection("chat")
                                    vm.setChatLobbyMode("join")
                                    vm.setChatJoinCode(item.code)
                                    vm.selectTab(MainTab.EXPLORE)
                                    vm.openOverlay(com.hefimer.app.ui.AppOverlay.RoomsHub)
                                }
                                "board" -> {
                                    vm.setRoomsSection("board")
                                    vm.setBoardLobbyMode("join")
                                    vm.setBoardJoinCode(item.code)
                                    vm.selectTab(MainTab.EXPLORE)
                                    vm.openOverlay(com.hefimer.app.ui.AppOverlay.RoomsHub)
                                }
                                "poll" -> {
                                    vm.selectTab(MainTab.EXPLORE)
                                    vm.setPollJoinCode(item.code)
                                    vm.joinPoll(codeOverride = item.code)
                                }
                                else -> {
                                    vm.selectTab(MainTab.RECEIVE)
                                    vm.setReceiveCode(item.code)
                                    vm.retrieveDrop(item.code)
                                }
                            }
                        },
                        onCopy = {
                            copyToClipboard(context, "Hefimer Code", item.code)
                            copiedCode = item.code
                            HefimerHaptics.success(context)
                            vm.showToast(tr("Code ${item.code} copied", "Đã sao chép mã ${item.code}"), ToastType.SUCCESS)
                            scope.launch {
                                delay(1800L)
                                if (copiedCode == item.code) copiedCode = null
                            }
                        },
                        onTogglePin = {
                            HefimerHaptics.tick(context)
                            vm.togglePinHistory(item.code, item.action)
                        },
                        onCheckStats = {
                            if (checkingCode != null) return@HistoryItemCard
                            checkingCode = item.code
                            scope.launch {
                                val status = vm.fetchSentDropStatus(item.code)
                                if (status != null) {
                                    dropStatuses = dropStatuses + (item.code to status)
                                }
                                checkingCode = null
                            }
                        },
                        onRevoke = {
                            vm.requestConfirm(
                                title = tr("Revoke Code #${item.code}?", "Thu hồi mã #${item.code}?"),
                                message = tr(
                                    "Immediately delete this Drop and block any new downloads.",
                                    "Xóa ngay mã này khỏi máy chủ và chặn mọi lượt tải mới.",
                                ),
                                confirmLabel = tr("Revoke Now", "Thu hồi ngay"),
                                isDestructive = true,
                                onConfirm = { vm.revokeSentDrop(item.code) },
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryItemCard(
    item: HistoryItem,
    timeLabel: String,
    isExpired: Boolean,
    liveStatus: HistoryDropStatus?,
    checkingStatus: Boolean,
    copied: Boolean,
    isSentDrop: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    onTogglePin: () -> Unit,
    onCheckStats: () -> Unit,
    onRevoke: () -> Unit,
) {
    val badgeBg = if (item.isRevoked || isExpired) HefimerColors.RedBg else HefimerColors.White10
    val badgeFg = if (item.isRevoked || isExpired) HefimerColors.Red400 else HefimerColors.White75
    val badgeLabel = when {
        item.isRevoked -> tr("REVOKED", "ĐÃ THU HỒI")
        isExpired -> tr("EXPIRED", "HẾT HẠN")
        item.action == "sent" || item.action == "created" -> tr("CREATED", "ĐÃ TẠO")
        item.action == "joined" -> tr("JOINED", "ĐÃ THAM GIA")
        else -> tr("RECEIVED", "ĐÃ NHẬN")
    }
    val typeIcon = when (item.type) {
        "r2_file" -> Icons.Rounded.Shield
        "file" -> Icons.Rounded.UploadFile
        "text" -> Icons.Rounded.Code
        "room" -> Icons.Rounded.Forum
        "board" -> Icons.Rounded.Brush
        "space" -> Icons.Rounded.GridView
        "poll" -> Icons.Rounded.HowToVote
        else -> Icons.Rounded.History
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(AppMotion.layoutSpring())
            .appleGlassSurface(
                shape = RoundedCornerShape(28.dp),
                variant = AppleGlassVariant.Regular,
                accentBorderTint = if (item.pinned) HefimerColors.White30 else null,
                elevation = 8.dp,
            )
            .applePressable(pressedScale = 0.985f, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = item.code,
                        color = if (isExpired) HefimerColors.White45 else HefimerColors.White,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 21.sp,
                        letterSpacing = 2.sp,
                    )
                    Text(
                        text = badgeLabel,
                        color = badgeFg,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(badgeBg)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                ) {
                    Icon(typeIcon, null, tint = HefimerColors.White50, modifier = Modifier.size(13.dp))
                    Text(
                        text = item.fileName ?: item.roomName ?: item.boardName ?: item.type.uppercase(),
                        color = HefimerColors.White55,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.fileSize != null && item.fileSize > 0L) {
                        Text("•", color = HefimerColors.White20, fontSize = 10.sp)
                        Text(formatBytes(item.fileSize), color = HefimerColors.White30, fontSize = 10.sp, softWrap = false)
                    }
                    Text("•", color = HefimerColors.White20, fontSize = 10.sp)
                    Text(
                        text = if (item.expiresAt > System.currentTimeMillis() && !isExpired) {
                            formatRemainingCompact(item.expiresAt)
                        } else timeLabel,
                        color = HefimerColors.White30,
                        fontSize = 10.sp,
                        softWrap = false,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (item.pinned) HefimerColors.White else HefimerColors.White08)
                        .applePressable(pressedScale = 0.9f, onClick = onTogglePin),
                ) {
                    Icon(
                        imageVector = if (item.pinned) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        contentDescription = tr("Pin", "Ghim"),
                        tint = if (item.pinned) HefimerColors.Black else HefimerColors.White70,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (copied) HefimerColors.White else HefimerColors.White08)
                        .applePressable(pressedScale = 0.9f, onClick = onCopy),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = tr("Copy", "Sao chép"),
                        tint = if (copied) HefimerColors.Black else HefimerColors.White70,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }

        // Class / Lab Broadcast controls for active sent Drops: live view counter + 1-tap revoke
        if (isSentDrop && !item.isRevoked) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(HefimerColors.White06)
                        .applePressable(pressedScale = 0.94f, onClick = onCheckStats)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    if (checkingStatus) {
                        CircularProgressIndicator(color = HefimerColors.White, strokeWidth = 1.5.dp, modifier = Modifier.size(11.dp))
                    } else {
                        Icon(Icons.Rounded.Visibility, null, tint = HefimerColors.White70, modifier = Modifier.size(12.dp))
                    }
                    Text(
                        text = when {
                            liveStatus == null -> tr("Views", "Lượt mở")
                            !liveStatus.active -> tr("Expired / Burned", "Đã hủy / hết hạn")
                            liveStatus.maxDownloads > 0 -> tr("${liveStatus.views}/${liveStatus.maxDownloads} opens", "${liveStatus.views}/${liveStatus.maxDownloads} lượt")
                            else -> tr("${liveStatus.views} opens", "${liveStatus.views} lượt mở")
                        },
                        color = HefimerColors.White75,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                AnimatedVisibility(visible = !isExpired) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(HefimerColors.RedBg)
                            .applePressable(pressedScale = 0.94f, onClick = onRevoke)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, null, tint = HefimerColors.Red400, modifier = Modifier.size(12.dp))
                        Text(
                            text = tr("Revoke", "Thu hồi mã"),
                            color = HefimerColors.Red400,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
