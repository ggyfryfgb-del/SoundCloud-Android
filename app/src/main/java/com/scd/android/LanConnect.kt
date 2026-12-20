package com.scd.android

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@Serializable
data class ConnectTrack(
    val urn: String = "",
    val id: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val artistUrn: String? = null,
    val artworkUrl: String? = null,
    val permalinkUrl: String? = null,
    val waveformUrl: String? = null,
    val genre: String? = null,
    val durationMs: Long = 0L,
)

@Serializable
data class ConnectPlaybackState(
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 100,
    val shuffle: Boolean = false,
    val repeat: String = "off",
    val track: ConnectTrack? = null,
    val queueLength: Int = 0,
    val queueIndex: Int = 0,
) {
    fun estimatedPositionMs(nowMs: Long = System.currentTimeMillis()): Long {
        val raw = if (playing && updatedAtMs > 0L) {
            positionMs + (nowMs - updatedAtMs).coerceAtLeast(0L)
        } else {
            positionMs
        }
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }
}

data class DiscoveredDesktop(
    val id: String,
    val name: String,
    val platform: String,
    val host: String,
    val port: Int,
)

object LanConnect {
    const val DEFAULT_PORT = 19847
    private const val DISCOVERY_PORT = 19848
    private const val DISCOVERY_MAGIC = "SCD_CONNECT_DISCOVER_V1"
    private const val PREFS_NAME = "lan_connect"
    private const val MAX_TRANSFER_TRACKS = 50

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lanHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
    private val pairHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private var appContext: Context? = null
    private var boundPlayer: Player? = null
    private var playerListener: Player.Listener? = null
    private var stateTickerJob: Job? = null
    private var reconnectJob: Job? = null

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var deviceId: String = ""

    @Volatile
    private var savedHost: String? = null

    @Volatile
    private var savedPort: Int = DEFAULT_PORT

    @Volatile
    private var savedToken: String? = null

    var connected by mutableStateOf(false)
        private set
    var connecting by mutableStateOf(false)
        private set
    var savedPaired by mutableStateOf(false)
        private set
    var desktopName by mutableStateOf<String?>(null)
        private set
    var desktopHost by mutableStateOf<String?>(null)
        private set
    var desktopPort by mutableIntStateOf(DEFAULT_PORT)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set
    var remoteTarget by mutableStateOf(false)
    var remoteState by mutableStateOf(ConnectPlaybackState())
        private set
    var discovered by mutableStateOf<List<DiscoveredDesktop>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set
    var sheetOpen by mutableStateOf(false)

    val isRemoteActive: Boolean
        get() = connected && remoteTarget

    private fun localDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        if (model.isEmpty()) return "Android"
        return if (manufacturer.isNotEmpty() && !model.startsWith(manufacturer, ignoreCase = true)) {
            "$manufacturer $model"
        } else {
            model
        }.take(48)
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        deviceId = sp.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString("device_id", it).apply()
        }
        savedHost = sp.getString("host", null)?.takeIf { it.isNotBlank() }
        savedPort = sp.getInt("port", DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT
        savedToken = sp.getString("token", null)?.takeIf { it.isNotBlank() }
        desktopName = sp.getString("desktop_name", null)
        desktopHost = savedHost
        desktopPort = savedPort
        savedPaired = savedHost != null && savedToken != null
        if (savedPaired) {
            scheduleConnect(0L)
        }
    }

    fun attachPlayer(context: Context, player: Player) {
        appContext = context.applicationContext
        detachPlayer()
        boundPlayer = player
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_METADATA_CHANGED,
                    )
                ) {
                    pushLocalState()
                }
            }
        }
        playerListener = listener
        player.addListener(listener)
        stateTickerJob = scope.launch(Dispatchers.Main) {
            while (true) {
                delay(1_200L)
                if (connected && boundPlayer?.isPlaying == true) {
                    pushLocalState()
                }
            }
        }
        pushLocalState()
    }

    fun detachPlayer() {
        stateTickerJob?.cancel()
        stateTickerJob = null
        val p = boundPlayer
        val l = playerListener
        if (p != null && l != null) {
            runCatching { p.removeListener(l) }
        }
        boundPlayer = null
        playerListener = null
    }

    fun scanLan() {
        if (scanning) return
        scanning = true
        scope.launch {
            val found = linkedMapOf<String, DiscoveredDesktop>()
            runCatching {
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    sock.soTimeout = 350
                    val payload = DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
                    val targets = linkedSetOf<InetAddress>()
                    runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
                    runCatching {
                        val ifaces = NetworkInterface.getNetworkInterfaces()
                        while (ifaces.hasMoreElements()) {
                            val iface = ifaces.nextElement()
                            if (!iface.isUp || iface.isLoopback) continue
                            for (addr in iface.interfaceAddresses) {
                                val bcast = addr.broadcast
                                if (bcast is Inet4Address) targets.add(bcast)
                            }
                        }
                    }
                    for (target in targets) {
                        runCatching {
                            sock.send(DatagramPacket(payload, payload.size, target, DISCOVERY_PORT))
                        }
                    }
                    val deadline = System.currentTimeMillis() + 1_600L
                    val buf = ByteArray(1024)
                    while (System.currentTimeMillis() < deadline) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(packet)
                            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val obj = json.parseToJsonElement(text) as? JsonObject ?: continue
                            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: "SoundCloud Desktop"
                            val platform = (obj["platform"] as? JsonPrimitive)?.contentOrNull ?: "desktop"
                            val port = (obj["port"] as? JsonPrimitive)?.intOrNull ?: DEFAULT_PORT
                            val host = packet.address?.hostAddress ?: continue
                            found[id] = DiscoveredDesktop(id, name, platform, host, port)
                        } catch (_: SocketTimeoutException) {
                            // keep waiting until deadline
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) {
                discovered = found.values.toList()
                scanning = false
            }
        }
    }

    suspend fun pairWithPin(host: String, port: Int, pin: String): Boolean = withContext(Dispatchers.IO) {
        val cleanHost = host.trim()
        val cleanPin = pin.filter { it.isDigit() }
        if (cleanHost.isEmpty() || cleanPin.length != 6) {
            withContext(Dispatchers.Main) { lastError = "pin" }
            return@withContext false
        }
        val safePort = port.takeIf { it in 1..65535 } ?: DEFAULT_PORT
        val bodyJson = buildJsonObject { put("pin", cleanPin) }.toString()
        val req = Request.Builder()
            .url("http://$cleanHost:$safePort/connect/pair")
            .post(bodyJson.toRequestBody("application/json".toMediaType()))
            .build()
        val parsed = runCatching {
            pairHttp.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val text = res.body?.string().orEmpty()
                json.parseToJsonElement(text) as? JsonObject
            }
        }.getOrNull()
        val token = (parsed?.get("token") as? JsonPrimitive)?.contentOrNull
        val name = (parsed?.get("name") as? JsonPrimitive)?.contentOrNull ?: cleanHost
        if (token.isNullOrBlank()) {
            withContext(Dispatchers.Main) { lastError = "pin" }
            return@withContext false
        }
        savePairing(cleanHost, safePort, token, name)
        withContext(Dispatchers.Main) { lastError = null }
        scheduleConnect(0L)
        true
    }

    fun pairFromLink(raw: String): Boolean {
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return false
        if (!uri.isHierarchical || uri.scheme?.lowercase() != "scd-connect") return false
        val host = uri.getQueryParameter("host")?.trim().orEmpty()
        val token = uri.getQueryParameter("token")?.trim().orEmpty()
        val port = uri.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
        val name = uri.getQueryParameter("name")?.trim()?.takeIf { it.isNotEmpty() } ?: host
        if (host.isEmpty() || token.isEmpty()) return false
        savePairing(host, port, token, name)
        lastError = null
        scheduleConnect(0L)
        return true
    }

    private fun savePairing(host: String, port: Int, token: String, name: String) {
        savedHost = host
        savedPort = port
        savedToken = token
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString("host", host)
            ?.putInt("port", port)
            ?.putString("token", token)
            ?.putString("desktop_name", name)
            ?.apply()
        scope.launch(Dispatchers.Main) {
            desktopHost = host
            desktopPort = port
            desktopName = name
            savedPaired = true
        }
    }

    fun disconnectAndForget() {
        reconnectJob?.cancel()
        reconnectJob = null
        socket?.close(1000, "forget")
        socket = null
        savedHost = null
        savedToken = null
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()
            ?.remove("host")
            ?.remove("port")
            ?.remove("token")
            ?.remove("desktop_name")
            ?.apply()
        scope.launch(Dispatchers.Main) {
            connected = false
            connecting = false
            savedPaired = false
            remoteTarget = false
            desktopName = null
            desktopHost = null
            remoteState = ConnectPlaybackState()
            lastError = null
        }
    }

    fun reconnectNow() {
        if (savedPaired) scheduleConnect(0L)
    }

    private fun scheduleConnect(delayMs: Long) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            openSocket()
        }
    }

    private fun openSocket() {
        val host = savedHost ?: return
        val token = savedToken ?: return
        val port = savedPort
        socket?.close(1000, "reconnect")
        socket = null
        scope.launch(Dispatchers.Main) { connecting = true }

        val encodedName = URLEncoder.encode(localDeviceName(), "UTF-8")
        val encodedId = URLEncoder.encode(deviceId, "UTF-8")
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        val url = "ws://$host:$port/connect/ws?token=$encodedToken&id=$encodedId&name=$encodedName&platform=android"
        val req = Request.Builder().url(url).build()

        socket = lanHttp.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (socket !== webSocket) return
                    scope.launch(Dispatchers.Main) {
                        connected = true
                        connecting = false
                        lastError = null
                    }
                    sendHello(webSocket)
                    pushLocalState()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (socket !== webSocket) return
                    handleWireMessage(text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (socket !== webSocket) return
                    onDisconnected(retry = savedPaired)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (socket !== webSocket) return
                    val authFailed = response?.code == 401
                    onDisconnected(retry = savedPaired && !authFailed)
                    if (authFailed) {
                        scope.launch(Dispatchers.Main) { lastError = "pin" }
                    }
                }
            },
        )
    }

    private fun onDisconnected(retry: Boolean) {
        socket = null
        scope.launch(Dispatchers.Main) {
            connected = false
            connecting = false
            remoteTarget = false
        }
        if (retry) {
            scheduleConnect(4_000L)
        }
    }

    private fun sendHello(ws: WebSocket) {
        val msg = buildJsonObject {
            put("type", "hello")
            put("deviceId", deviceId)
            put("name", localDeviceName())
            put("platform", "android")
        }
        ws.send(msg.toString())
    }

    fun pushLocalState() {
        val ws = socket ?: return
        scope.launch(Dispatchers.Main) {
            val state = captureLocalState()
            val msg = buildJsonObject {
                put("type", "state")
                put("deviceId", deviceId)
                put("name", localDeviceName())
                put("platform", "android")
                put("state", json.encodeToJsonElement(ConnectPlaybackState.serializer(), state))
            }
            ws.send(msg.toString())
        }
    }

    private fun captureLocalState(): ConnectPlaybackState {
        val p = boundPlayer
        val curItem = p?.currentMediaItem
        val curTrack = curItem?.toTrackOrNull() ?: curItem?.mediaId?.let { QueuedTracks.get(it) }
        val track = curTrack?.let { toConnectTrack(it) }
        val dur = maxOf(
            p?.duration?.takeIf { it > 0L } ?: 0L,
            track?.durationMs ?: 0L,
            NowPlaying.duration,
        )
        val pos = (p?.currentPosition ?: NowPlaying.position).coerceAtLeast(0L)
        val repeat = when (p?.repeatMode ?: NowPlaying.repeatMode) {
            Player.REPEAT_MODE_ONE -> "one"
            Player.REPEAT_MODE_ALL -> "all"
            else -> "off"
        }
        return ConnectPlaybackState(
            playing = p?.isPlaying ?: NowPlaying.isPlaying,
            positionMs = pos,
            updatedAtMs = System.currentTimeMillis(),
            durationMs = dur,
            volume = readDeviceVolumePercent(),
            shuffle = ShuffleQueue.on,
            repeat = repeat,
            track = track,
            queueLength = p?.mediaItemCount ?: 0,
            queueIndex = (p?.currentMediaItemIndex ?: 0).coerceAtLeast(0),
        )
    }

    private fun readDeviceVolumePercent(): Int {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 100
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        return ((cur * 100f) / max).roundToInt().coerceIn(0, 100)
    }

    private fun setDeviceVolumePercent(percent: Int) {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = ((percent.coerceIn(0, 100) / 100f) * max).roundToInt().coerceIn(0, max)
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
    }

    private fun handleWireMessage(text: String) {
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
            "hello" -> {
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull
                if (!name.isNullOrBlank()) {
                    scope.launch(Dispatchers.Main) { desktopName = name }
                }
            }
            "state" -> {
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull
                val stateEl = obj["state"] ?: return
                val parsed = runCatching {
                    json.decodeFromJsonElement(ConnectPlaybackState.serializer(), stateEl)
                }.getOrNull() ?: return
                scope.launch(Dispatchers.Main) {
                    if (!name.isNullOrBlank()) desktopName = name
                    remoteState = parsed
                }
            }
            "cmd" -> {
                handleIncomingCommand(obj)
            }
            "ping" -> {
                val ts = (obj["ts"] as? JsonPrimitive)?.longOrNull ?: 0L
                val pong = buildJsonObject {
                    put("type", "pong")
                    put("ts", ts)
                }
                socket?.send(pong.toString())
            }
        }
    }

    private fun handleIncomingCommand(obj: JsonObject) {
        val action = (obj["action"] as? JsonPrimitive)?.contentOrNull ?: return
        scope.launch(Dispatchers.Main) {
            val p = boundPlayer ?: return@launch
            when (action) {
                "toggle" -> if (p.isPlaying) p.pause() else p.play()
                "play" -> p.play()
                "pause" -> p.pause()
                "next" -> p.seekToNextMediaItem()
                "prev" -> p.seekToPrevious()
                "seek" -> {
                    val ms = (obj["positionMs"] as? JsonPrimitive)?.longOrNull ?: 0L
                    p.seekTo(ms.coerceAtLeast(0L))
                }
                "volume" -> {
                    val vol = (obj["volume"] as? JsonPrimitive)?.intOrNull ?: 100
                    setDeviceVolumePercent(vol)
                }
                "shuffle" -> {
                    val on = (obj["on"] as? JsonPrimitive)?.booleanOrNull ?: false
                    ShuffleQueue.set(p, on)
                }
                "toggle_shuffle" -> ShuffleQueue.toggle(p)
                "repeat" -> {
                    val mode = (obj["mode"] as? JsonPrimitive)?.contentOrNull ?: "off"
                    p.repeatMode = when (mode) {
                        "one" -> Player.REPEAT_MODE_ONE
                        "all" -> Player.REPEAT_MODE_ALL
                        else -> Player.REPEAT_MODE_OFF
                    }
                }
                "toggle_repeat" -> {
                    p.repeatMode = when (p.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                }
                "play_tracks" -> {
                    val arr = obj["tracks"] as? JsonArray ?: return@launch
                    val tracks = arr.mapNotNull { el ->
                        runCatching { json.decodeFromJsonElement(ConnectTrack.serializer(), el) }
                            .getOrNull()
                            ?.takeIf { it.urn.isNotBlank() }
                            ?.let { fromConnectTrack(it) }
                    }
                    if (tracks.isEmpty()) return@launch
                    val startIndex = ((obj["startIndex"] as? JsonPrimitive)?.intOrNull ?: 0)
                        .coerceIn(0, tracks.lastIndex)
                    val posMs = ((obj["positionMs"] as? JsonPrimitive)?.longOrNull ?: 0L).coerceAtLeast(0L)
                    val shouldPlay = (obj["play"] as? JsonPrimitive)?.booleanOrNull ?: true
                    val shouldShuffle = (obj["shuffle"] as? JsonPrimitive)?.booleanOrNull ?: false
                    remoteTarget = false
                    Playback.playLocalFromConnect(
                        player = p,
                        list = tracks,
                        track = tracks[startIndex],
                        startMs = posMs,
                        play = shouldPlay,
                        shuffle = shouldShuffle,
                    )
                }
            }
            pushLocalState()
        }
    }

    private fun sendCmd(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): Boolean {
        val ws = socket ?: return false
        val msg = buildJsonObject {
            put("type", "cmd")
            block()
        }
        return ws.send(msg.toString())
    }

    fun sendToggle() = sendCmd { put("action", "toggle") }
    fun sendPlay() = sendCmd { put("action", "play") }
    fun sendPause() = sendCmd { put("action", "pause") }
    fun sendNext() = sendCmd { put("action", "next") }
    fun sendPrev() = sendCmd { put("action", "prev") }
    fun sendSeek(positionMs: Long) = sendCmd {
        put("action", "seek")
        put("positionMs", positionMs.coerceAtLeast(0L))
    }

    fun sendVolume(volume: Int) = sendCmd {
        put("action", "volume")
        put("volume", volume.coerceIn(0, 100))
    }

    fun sendToggleShuffle() = sendCmd { put("action", "toggle_shuffle") }
    fun sendToggleRepeat() = sendCmd { put("action", "toggle_repeat") }

    fun sendPlayTracks(
        list: List<Track>,
        track: Track,
        startMs: Long = 0L,
        play: Boolean = true,
        shuffle: Boolean = false,
    ): Boolean {
        val effectiveList = if (list.isEmpty()) listOf(track) else list
        val rawIndex = effectiveList.indexOfFirst { it.urn == track.urn }.coerceAtLeast(0)
        val half = MAX_TRANSFER_TRACKS / 2
        val from = (rawIndex - half).coerceAtLeast(0)
        val to = (from + MAX_TRANSFER_TRACKS).coerceAtMost(effectiveList.size)
        val window = effectiveList.subList(from, to)
        val startIndex = (rawIndex - from).coerceIn(0, window.lastIndex)
        return sendCmd {
            put("action", "play_tracks")
            put(
                "tracks",
                buildJsonArray {
                    window.forEach { t ->
                        add(json.encodeToJsonElement(ConnectTrack.serializer(), toConnectTrack(t)))
                    }
                },
            )
            put("startIndex", startIndex)
            put("positionMs", startMs.coerceAtLeast(0L))
            put("play", play)
            put("shuffle", shuffle)
        }
    }

    fun transferToDesktop(controller: Player?) {
        if (!connected) return
        val p = controller ?: boundPlayer
        val tracks = mutableListOf<Track>()
        var currentTrack: Track? = null
        var posMs = 0L
        if (p != null) {
            val count = p.mediaItemCount
            val curIdx = p.currentMediaItemIndex
            posMs = p.currentPosition.coerceAtLeast(0L)
            for (i in 0 until count) {
                val item = p.getMediaItemAt(i)
                val t = QueuedTracks.get(item.mediaId) ?: item.toTrackOrNull()
                if (t != null) {
                    tracks.add(t)
                    if (i == curIdx) currentTrack = t
                }
            }
            p.pause()
        }
        val target = currentTrack ?: tracks.firstOrNull()
        if (target != null) {
            sendPlayTracks(
                list = tracks,
                track = target,
                startMs = posMs,
                play = true,
                shuffle = ShuffleQueue.on,
            )
        }
        remoteTarget = true
    }

    fun transferToPhone(controller: Player?) {
        val p = controller ?: boundPlayer
        val desktopTrack = remoteState.track
        val posMs = remoteState.estimatedPositionMs()
        if (connected) {
            sendPause()
        }
        remoteTarget = false
        if (p != null && desktopTrack != null && desktopTrack.urn.isNotBlank()) {
            val track = fromConnectTrack(desktopTrack)
            Playback.playLocalFromConnect(
                player = p,
                list = listOf(track),
                track = track,
                startMs = posMs,
                play = true,
                shuffle = false,
            )
        }
    }

    private fun toConnectTrack(t: Track): ConnectTrack {
        val numericId = t.id.takeIf { it != 0L }
            ?: t.urn.substringAfterLast(':').toLongOrNull()
            ?: 0L
        return ConnectTrack(
            urn = t.urn,
            id = numericId,
            title = t.title,
            artist = t.user?.username.orEmpty(),
            artistUrn = t.user?.urn,
            artworkUrl = t.artwork_url ?: t.user?.avatar_url,
            permalinkUrl = t.permalink_url,
            waveformUrl = t.waveform_url,
            genre = t.genre,
            durationMs = t.displayDuration,
        )
    }

    private fun fromConnectTrack(ct: ConnectTrack): Track {
        val cached = QueuedTracks.get(ct.urn) ?: Downloads.savedTrack(ct.urn)
        if (cached != null) return cached
        return Track(
            id = ct.id,
            urn = ct.urn,
            title = ct.title,
            duration = ct.durationMs,
            full_duration = ct.durationMs.takeIf { it > 0L },
            artwork_url = ct.artworkUrl,
            waveform_url = ct.waveformUrl,
            genre = ct.genre,
            permalink_url = ct.permalinkUrl,
            user = TrackUser(
                urn = ct.artistUrn,
                username = ct.artist,
            ),
        )
    }
}
