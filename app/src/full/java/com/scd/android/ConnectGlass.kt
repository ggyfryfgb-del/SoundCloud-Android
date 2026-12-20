package com.scd.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

private val ConnectGreen = Color(0xFF34D399)

@Composable
fun ConnectGlassModal(controller: MediaController?, onDismiss: () -> Unit) {
    val p = LocalGlass.current
    val scope = rememberCoroutineScope()
    var hostInput by remember { mutableStateOf(LanConnect.desktopHost.orEmpty()) }
    var portInput by remember { mutableStateOf(LanConnect.desktopPort.toString()) }
    var pinInput by remember { mutableStateOf("") }
    var linkInput by remember { mutableStateOf("") }
    var pairing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val errPin = stringResource(R.string.connect_err_pin)
    val errLink = stringResource(R.string.connect_err_link)

    LaunchedEffect(Unit) {
        if (!LanConnect.connected) {
            LanConnect.scanLan()
        }
    }

    GlassModal(onDismiss) {
        ModalHeader(
            icon = R.drawable.ic_speaker,
            title = stringResource(R.string.connect_title),
            onClose = onDismiss,
        )
        Spacer(Modifier.height(14.dp))

        // Active devices section
        val phoneActive = !LanConnect.isRemoteActive
        val localTrackText = if (NowPlaying.urn != null) {
            listOf(NowPlaying.artist, NowPlaying.title).filter { it.isNotBlank() }.joinToString(" — ")
        } else {
            stringResource(R.string.connect_nothing_playing)
        }

        DeviceCard(
            icon = R.drawable.ic_github_android,
            title = stringResource(R.string.connect_this_phone),
            subtitle = localTrackText,
            active = phoneActive,
            onClick = { LanConnect.remoteTarget = false },
            actions = {
                if (LanConnect.connected && !phoneActive) {
                    GlassChip(
                        stringResource(R.string.connect_transfer_to_phone),
                        active = true,
                        onClick = { LanConnect.transferToPhone(controller) },
                    )
                    GlassChip(
                        stringResource(R.string.connect_use_phone),
                        onClick = { LanConnect.remoteTarget = false },
                    )
                }
            },
        )

        Spacer(Modifier.height(10.dp))

        if (LanConnect.connected) {
            val pcName = LanConnect.desktopName ?: LanConnect.desktopHost ?: "PC"
            val pcState = LanConnect.remoteState
            val pcTrackText = pcState.track?.let { t ->
                listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" — ")
            } ?: stringResource(R.string.connect_nothing_playing)

            DeviceCard(
                icon = R.drawable.ic_github_desktop,
                title = pcName,
                subtitle = pcTrackText,
                active = LanConnect.isRemoteActive,
                onClick = { LanConnect.remoteTarget = true },
                actions = {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconOrb(R.drawable.ic_prev, stringResource(R.string.cd_prev), size = 38.dp, iconSize = 16.dp) {
                            LanConnect.sendPrev()
                        }
                        IconOrb(
                            if (pcState.playing) R.drawable.ic_pause else R.drawable.ic_play,
                            stringResource(if (pcState.playing) R.string.cd_pause else R.string.cd_play),
                            size = 42.dp,
                            iconSize = 18.dp,
                        ) {
                            LanConnect.sendToggle()
                        }
                        IconOrb(R.drawable.ic_next, stringResource(R.string.cd_next), size = 38.dp, iconSize = 16.dp) {
                            LanConnect.sendNext()
                        }
                        Spacer(Modifier.weight(1f))
                        GlassChip(
                            stringResource(R.string.connect_transfer_to_pc),
                            active = true,
                            onClick = { LanConnect.transferToDesktop(controller) },
                        )
                    }

                    Spacer(Modifier.height(6.dp))
                    var volSlider by remember(pcState.volume) { mutableFloatStateOf(pcState.volume.toFloat()) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${stringResource(R.string.connect_pc_volume)}: ${volSlider.toInt()}%",
                            style = GlassType.small,
                            color = p.text2,
                        )
                        Spacer(Modifier.width(10.dp))
                        Slider(
                            value = volSlider,
                            onValueChange = {
                                volSlider = it
                                LanConnect.sendVolume(it.toInt())
                            },
                            valueRange = 0f..100f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = ConnectGreen,
                                activeTrackColor = ConnectGreen,
                            ),
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!LanConnect.isRemoteActive) {
                            GlassChip(
                                stringResource(R.string.connect_control_pc),
                                onClick = { LanConnect.remoteTarget = true },
                            )
                        }
                        GlassChip(
                            stringResource(R.string.connect_forget),
                            onClick = { LanConnect.disconnectAndForget() },
                        )
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            if (LanConnect.isRemoteActive) {
                Text(
                    stringResource(R.string.connect_remote_hint),
                    style = GlassType.small,
                    color = ConnectGreen,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        } else {
            // Pairing / Discovery section
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Eyebrow(stringResource(R.string.connect_found_pcs))
                GlassChip(
                    text = stringResource(if (LanConnect.scanning) R.string.connect_scanning else R.string.connect_scan),
                    icon = R.drawable.ic_refresh,
                    onClick = { LanConnect.scanLan() },
                )
            }
            Spacer(Modifier.height(8.dp))

            if (LanConnect.savedPaired) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.text.copy(alpha = 0.06f))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            LanConnect.desktopName ?: LanConnect.desktopHost.orEmpty(),
                            style = GlassType.rowTitle,
                            color = p.text,
                        )
                        Text(
                            stringResource(if (LanConnect.connecting) R.string.connect_connecting else R.string.connect_disconnected),
                            style = GlassType.small,
                            color = p.text2,
                        )
                    }
                    GlassChip(stringResource(R.string.connect_pair_btn), onClick = { LanConnect.reconnectNow() })
                    Spacer(Modifier.width(6.dp))
                    GlassChip(stringResource(R.string.connect_forget), onClick = { LanConnect.disconnectAndForget() })
                }
                Spacer(Modifier.height(10.dp))
            }

            if (LanConnect.discovered.isEmpty()) {
                Text(
                    stringResource(R.string.connect_no_pcs),
                    style = GlassType.small,
                    color = p.text2,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            } else {
                LanConnect.discovered.forEach { pc ->
                    val selected = hostInput == pc.host && portInput == pc.port.toString()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (selected) ConnectGreen.copy(alpha = 0.14f) else p.text.copy(alpha = 0.06f))
                            .border(
                                1.dp,
                                if (selected) ConnectGreen.copy(alpha = 0.5f) else p.border,
                                RoundedCornerShape(16.dp),
                            )
                            .clickable {
                                hostInput = pc.host
                                portInput = pc.port.toString()
                                errorMsg = null
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(R.drawable.ic_github_desktop), null, tint = if (selected) ConnectGreen else p.text, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pc.name, style = GlassType.rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${pc.host}:${pc.port}", style = GlassType.mono.copy(fontSize = 11.sp), color = p.text2)
                        }
                        if (selected) {
                            Icon(painterResource(R.drawable.ic_check), null, tint = ConnectGreen, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Eyebrow(stringResource(R.string.connect_manual))
            Spacer(Modifier.height(8.dp))

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = p.text,
                unfocusedTextColor = p.text,
                focusedBorderColor = ConnectGreen,
                unfocusedBorderColor = p.border,
                focusedLabelColor = ConnectGreen,
                unfocusedLabelColor = p.text2,
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = hostInput,
                    onValueChange = { hostInput = it; errorMsg = null },
                    label = { Text(stringResource(R.string.connect_host_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1.7f),
                )
                OutlinedTextField(
                    value = portInput,
                    onValueChange = { portInput = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.connect_port_hint), maxLines = 1) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it.filter { ch -> ch.isDigit() }.take(6); errorMsg = null },
                    label = { Text(stringResource(R.string.connect_pin_hint), maxLines = 1) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .height(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(ConnectGreen.copy(alpha = if (pairing) 0.4f else 0.9f))
                        .clickable(enabled = !pairing) {
                            pairing = true
                            errorMsg = null
                            scope.launch {
                                val ok = LanConnect.pairWithPin(
                                    hostInput,
                                    portInput.toIntOrNull() ?: LanConnect.DEFAULT_PORT,
                                    pinInput,
                                )
                                pairing = false
                                if (!ok) errorMsg = errPin
                            }
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (pairing) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp)
                    } else {
                        Text(
                            stringResource(R.string.connect_pair_btn),
                            style = GlassType.rowTitle.copy(fontSize = 13.sp),
                            color = Color.Black,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = linkInput,
                    onValueChange = { linkInput = it; errorMsg = null },
                    label = { Text(stringResource(R.string.connect_link_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
                GlassChip(stringResource(R.string.connect_paste_btn)) {
                    if (!LanConnect.pairFromLink(linkInput)) {
                        errorMsg = errLink
                    } else {
                        linkInput = ""
                    }
                }
            }

            errorMsg?.let { msg ->
                Spacer(Modifier.height(8.dp))
                Text(msg, style = GlassType.small, color = Color(0xFFFF6B6B))
            }
        }
    }
}

@Composable
private fun DeviceCard(
    icon: Int,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
    actions: @Composable () -> Unit,
) {
    val p = LocalGlass.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(if (active) ConnectGreen.copy(alpha = 0.13f) else p.text.copy(alpha = 0.05f))
            .border(
                1.dp,
                if (active) ConnectGreen.copy(alpha = 0.55f) else p.border,
                RoundedCornerShape(20.dp),
            )
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) ConnectGreen.copy(alpha = 0.22f) else p.text.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(icon),
                    null,
                    tint = if (active) ConnectGreen else p.text,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = GlassType.rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (active) {
                        LiveDot(live = true, color = ConnectGreen, size = 7.dp)
                    }
                }
                Text(subtitle, style = GlassType.small, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(10.dp))
        actions()
    }
}

@Composable
fun RemoteConnectDockPill(
    haze: HazeState?,
    onOpenSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!LanConnect.isRemoteActive) return
    val p = LocalGlass.current
    val state = LanConnect.remoteState
    val track = state.track
    val pcName = LanConnect.desktopName ?: "PC"
    val shape = RoundedCornerShape(22.dp)

    Row(
        modifier
            .fillMaxWidth()
            .dockGlass(shape, haze)
            .border(1.dp, ConnectGreen.copy(alpha = 0.45f), shape)
            .pressable(onClick = onOpenSheet)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track?.artworkUrl, Modifier.size(40.dp), corner = 11.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                LiveDot(live = state.playing, color = ConnectGreen, size = 6.dp)
                Text(
                    stringResource(R.string.connect_playing_on_pc, pcName),
                    style = GlassType.small.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
                    color = ConnectGreen,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                track?.let { "${it.artist} — ${it.title}".trim(' ', '—') }
                    ?: stringResource(R.string.connect_nothing_playing),
                style = GlassType.rowTitle.copy(fontSize = 13.sp),
                color = p.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        IconOrb(R.drawable.ic_prev, stringResource(R.string.cd_prev), size = 34.dp, iconSize = 14.dp) {
            LanConnect.sendPrev()
        }
        Spacer(Modifier.width(4.dp))
        PlayOrb(state.playing, 38.dp) { LanConnect.sendToggle() }
        Spacer(Modifier.width(4.dp))
        IconOrb(R.drawable.ic_next, stringResource(R.string.cd_next), size = 34.dp, iconSize = 14.dp) {
            LanConnect.sendNext()
        }
    }
}
