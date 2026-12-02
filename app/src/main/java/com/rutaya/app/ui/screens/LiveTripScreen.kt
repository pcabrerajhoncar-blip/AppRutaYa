package com.rutaya.app.ui.screens

import android.Manifest
import com.rutaya.app.ui.theme.NoticeText
import com.rutaya.app.ui.theme.NoticeBg
import com.rutaya.app.ui.theme.ButtonBg
import com.rutaya.app.ui.theme.AccentText
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.rutaya.app.ui.components.RouteTag
import com.rutaya.app.ui.components.WALK_LINE_COLOR
import com.rutaya.app.ui.theme.CardSurface
import com.rutaya.app.ui.theme.DividerColor
import com.rutaya.app.ui.theme.TextMuted
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.rutaya.app.R
import com.rutaya.app.domain.Geo
import com.rutaya.app.domain.PathWalker
import com.rutaya.app.location.Gps
import com.rutaya.app.model.GeoPt
import com.rutaya.app.model.Journey
import com.rutaya.app.model.RouteOption
import com.rutaya.app.model.TripRecord
import com.rutaya.app.storage.TripHistoryManager
import com.rutaya.app.ui.components.AppCard
import com.rutaya.app.ui.components.MapLine
import com.rutaya.app.ui.components.MapPin
import com.rutaya.app.ui.components.OsmMap
import com.rutaya.app.ui.components.PinKind
import com.rutaya.app.ui.components.PrimaryButton
import com.rutaya.app.ui.components.SecondaryButton
import com.rutaya.app.ui.components.toast
import com.rutaya.app.ui.theme.AccentBlue
import com.rutaya.app.ui.theme.AccentGreen
import com.rutaya.app.ui.theme.AccentOrange
import com.rutaya.app.ui.theme.BgScreen
import com.rutaya.app.ui.theme.PrimaryNavy
import com.rutaya.app.ui.theme.TextPrimary
import com.rutaya.app.ui.theme.TextSecondary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.rutaya.app.model.TrustedContact
import com.rutaya.app.network.ApiConfig
import com.rutaya.app.network.ApiResult
import com.rutaya.app.network.Backend
import com.rutaya.app.notify.Notifier
import com.rutaya.app.storage.AppSettings
import com.rutaya.app.storage.Session
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Fases del viaje, en orden. Se guardan por posición para sobrevivir a rotaciones. */
private enum class Phase { WALK_TO_STOP, WAITING, RIDING, WALK_TO_DEST, ARRIVED }


private const val BOARDING_RADIUS_M = 30.0
private const val ALIGHTING_RADIUS_M = 60.0
private const val DESTINATION_RADIUS_M = 40.0
private const val WALK_SPEED_MS = 1.3
private const val RIDE_SPEED_MS = 6.0
private const val TICK_MS = 200L

private val SPEEDS = listOf(1, 5, 10, 20)

private fun now(): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())

private fun fmtM(m: Double): String =
    if (m >= 1000) String.format(Locale.getDefault(), "%.1f km", m / 1000) else "${m.toInt()} m"

@Composable
fun LiveTripScreen(
    journey: Journey,
    sessionId: String,
    originLabel: String,
    destinationLabel: String,
    onBack: () -> Unit,
    onGoHome: () -> Unit,
    onLogin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var simulate by rememberSaveable { mutableStateOf(false) }
    var phaseIndex by rememberSaveable { mutableIntStateOf(0) }
    val phase = Phase.entries[phaseIndex]

    // Tramo actual (con transbordo hay dos: cada uno es una combi).
    var legIndex by rememberSaveable { mutableIntStateOf(0) }
    val plan = journey.legs[legIndex.coerceIn(0, journey.legs.lastIndex)]
    val nextLeg = journey.legs.getOrNull(legIndex + 1)

    // En simulación: metros recorridos dentro de la fase actual. En modo real: última posición del GPS.
    var legDistance by rememberSaveable { mutableDoubleStateOf(0.0) }
    fun goTo(p: Phase) { phaseIndex = p.ordinal; legDistance = 0.0 }

    /** Al terminar de caminar: si hay transbordo, se pasa a esperar la segunda combi; si no, se llegó. */
    fun nextLegOrArrive() {
        if (legIndex < journey.legs.lastIndex) {
            legIndex++
            goTo(Phase.WAITING)
        } else {
            goTo(Phase.ARRIVED)
        }
    }
    var realPosition by rememberSaveable { mutableStateOf<GeoPt?>(null) }
    var speedIndex by rememberSaveable { mutableIntStateOf(1) }
    var follow by rememberSaveable { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    val startTime = rememberSaveable { now() }

    // ---- Compartir viaje, favorito y aviso de bajada
    var shareToken by rememberSaveable { mutableStateOf<String?>(null) }
    var shareUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var sosSent by rememberSaveable { mutableStateOf(false) }
    var showShare by remember { mutableStateOf(false) }
    var showConsent by remember { mutableStateOf(false) }
    var contacts by remember { mutableStateOf<List<TrustedContact>>(emptyList()) }
    var shareMessage by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf(false) }
    var alertShownLeg by rememberSaveable { mutableIntStateOf(-1) }
    var favoriteSaved by rememberSaveable { mutableStateOf(false) }

    // ---- Recorridos de cada tramo
    val walkToStop = remember(plan) { PathWalker(listOf(plan.origin, plan.boarding.point)) }
    val ridePath = remember(plan) { PathWalker(plan.ridePath) }
    val walkToDest = remember(plan) { PathWalker(listOf(plan.alighting.point, plan.destination)) }
    val rideCumulative = remember(plan) { Geo.cumulative(plan.ridePath) }

    // ---- Posición actual
    val position: GeoPt = if (simulate) {
        when (phase) {
            Phase.WALK_TO_STOP -> walkToStop.pointAt(legDistance)
            Phase.WAITING -> plan.boarding.point
            Phase.RIDING -> ridePath.pointAt(legDistance)
            Phase.WALK_TO_DEST -> walkToDest.pointAt(legDistance)
            Phase.ARRIVED -> plan.destination
        }
    } else {
        realPosition ?: journey.origin
    }

    // ---- Simulación: avanza el punto
    LaunchedEffect(simulate, phase, speedIndex, legIndex) {
        if (!simulate) return@LaunchedEffect
        val factor = SPEEDS[speedIndex]
        while (true) {
            delay(TICK_MS)
            val dt = TICK_MS / 1000.0
            when (phase) {
                Phase.WALK_TO_STOP -> {
                    legDistance += WALK_SPEED_MS * factor * dt
                    if (legDistance >= walkToStop.totalM) { goTo(Phase.WAITING); return@LaunchedEffect }
                }
                Phase.RIDING -> {
                    legDistance += RIDE_SPEED_MS * factor * dt
                    if (legDistance >= ridePath.totalM) { goTo(Phase.WALK_TO_DEST); return@LaunchedEffect }
                }
                Phase.WALK_TO_DEST -> {
                    legDistance += WALK_SPEED_MS * factor * dt
                    if (legDistance >= walkToDest.totalM) { nextLegOrArrive(); return@LaunchedEffect }
                }
                else -> Unit
            }
            if (phase == Phase.WAITING || phase == Phase.ARRIVED) return@LaunchedEffect
        }
    }

    // ---- Modo real: permisos y actualizaciones del GPS
    var hasPermission by remember { mutableStateOf(Gps.hasPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { hasPermission = Gps.hasPermission(context) }

    LaunchedEffect(simulate) {
        if (!simulate && !hasPermission) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            )
        }
    }

    DisposableEffect(simulate, hasPermission) {
        if (simulate || !hasPermission) {
            onDispose { }
        } else {
            val client = LocationServices.getFusedLocationProviderClient(context)
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000L)
                .setMinUpdateDistanceMeters(2f)
                .build()
            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { realPosition = GeoPt(it.latitude, it.longitude) }
                }
            }
            try {
                client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            } catch (_: SecurityException) {
            }
            onDispose { client.removeLocationUpdates(callback) }
        }
    }

    // ---- Modo real: cambio automático de fase según la distancia
    LaunchedEffect(realPosition, phase, legIndex) {
        if (simulate) return@LaunchedEffect
        val p = realPosition ?: return@LaunchedEffect
        when (phase) {
            Phase.WALK_TO_STOP -> if (Geo.distance(p, plan.boarding.point) <= BOARDING_RADIUS_M) goTo(Phase.WAITING)
            Phase.RIDING -> if (Geo.distance(p, plan.alighting.point) <= ALIGHTING_RADIUS_M) goTo(Phase.WALK_TO_DEST)
            Phase.WALK_TO_DEST -> if (Geo.distance(p, plan.destination) <= DESTINATION_RADIUS_M) nextLegOrArrive()
            else -> Unit
        }
    }

    // ---- Avance sobre la ruta (para "próximo paradero")
    val rideProgressM: Double = when {
        phase.ordinal < Phase.RIDING.ordinal -> 0.0
        phase.ordinal > Phase.RIDING.ordinal -> ridePath.totalM
        simulate -> legDistance
        else -> rideCumulative.getOrElse(Geo.nearestIndex(plan.ridePath, position)) { 0.0 }
    }
    val nextStop = plan.rideStops.firstOrNull { it.distanceAlongM > rideProgressM + 5.0 }
    val stopsLeft = plan.rideStops.count { it.distanceAlongM > rideProgressM + 5.0 }

    // ---- Aviso "bájate ya"
    val getOffNow = phase == Phase.RIDING && AppSettings.alertEnabled &&
        stopsLeft in 1..AppSettings.alertStopsBefore
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (AppSettings.alertEnabled && !Notifier.canNotify(context)) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(getOffNow, legIndex) {
        if (getOffNow && alertShownLeg != legIndex) {
            alertShownLeg = legIndex
            if (AppSettings.vibrate) Notifier.vibrate(context)
            Notifier.notifyGetOff(
                context, "¡Prepárate para bajar!",
                "Bájate en ${plan.alighting.name}." + (nextLeg?.let { " Ahí cambias a ${it.routeName}." } ?: "")
            )
        }
    }

    // ---- Mientras se comparte, se envía la ubicación cada ~8 segundos
    val latestPosition = rememberUpdatedState(position)
    val latestSos = rememberUpdatedState(sosSent)
    LaunchedEffect(shareToken) {
        val token = shareToken ?: return@LaunchedEffect
        while (true) {
            delay(8_000L)
            Backend.sendLocation(token, latestPosition.value, latestSos.value)
        }
    }
    // Si sales de la pantalla sin finalizar, se deja de compartir (se borra la ubicación).
    val latestToken = rememberUpdatedState(shareToken)
    DisposableEffect(Unit) {
        onDispose {
            val token = latestToken.value
            if (token != null) CoroutineScope(Dispatchers.IO).launch { Backend.stopShare(token) }
            Notifier.cancel(context)
        }
    }

    val destText = destinationLabel.ifBlank { String.format(Locale.US, "Mi destino (%.5f, %.5f)", journey.destination.lat, journey.destination.lng) }

    fun startSharing() {
        if (sharing) return
        sharing = true
        shareMessage = null
        scope.launch {
            if (shareToken == null) {
                when (val r = Backend.startShare(journey.name.take(120), destText, position)) {
                    is ApiResult.Success -> { shareToken = r.value.token; shareUrl = r.value.url }
                    is ApiResult.Error -> shareMessage = r.message
                }
            }
            if (shareToken != null) {
                when (val c = Backend.contacts()) {
                    is ApiResult.Success -> contacts = c.value
                    is ApiResult.Error -> shareMessage = c.message
                }
                showShare = true
            } else {
                toast(context, shareMessage ?: "No se pudo compartir el viaje.", long = true)
            }
            sharing = false
        }
    }

    fun onShareClick() {
        when {
            !Session.isLoggedIn -> { toast(context, "Inicia sesión para compartir tu viaje con personas de confianza."); onLogin() }
            !AppSettings.shareConsent -> showConsent = true
            else -> startSharing()
        }
    }

    fun sendSos() {
        sosSent = true
        val token = shareToken
        if (token == null) { toast(context, "Primero comparte tu viaje para poder avisar a tus contactos."); return }
        scope.launch { Backend.sendLocation(token, position, true) }
        toast(context, "Aviso de ayuda enviado: tus contactos lo verán en el enlace.", long = true)
    }

    // ---- Texto de la fase
    val title: String
    val detail: String
    when (phase) {
        Phase.WALK_TO_STOP -> {
            title = "Camina hacia ${plan.boarding.name}"
            detail = "Te faltan ${fmtM(Geo.distance(position, plan.boarding.point))}."
        }
        Phase.WAITING -> {
            title = "Espera ${plan.routeName} en ${plan.boarding.name}"
            detail = "Pasa cada ~${plan.frequencyMin ?: 10} min. Cuando subas, toca «Iniciar viaje»."
        }
        Phase.RIDING -> {
            title = "Vas en la combi"
            detail = (nextStop?.let { "Próximo paradero: ${it.stop.name} (en ${fmtM(it.distanceAlongM - rideProgressM)}). " } ?: "") +
                "Bájate en ${plan.alighting.name} · faltan $stopsLeft paradas." +
                (if (nextLeg != null) " Ahí cambias de combi." else "")
        }
        Phase.WALK_TO_DEST -> if (nextLeg != null) {
            title = "Camina al paradero de transbordo"
            detail = "Ahí tomas ${nextLeg.routeName} en ${nextLeg.boarding.name}. " +
                "Te faltan ${fmtM(Geo.distance(position, plan.destination))}."
        } else {
            title = "Camina hacia tu destino"
            detail = "Te faltan ${fmtM(Geo.distance(position, plan.destination))}."
        }
        Phase.ARRIVED -> {
            title = "¡Llegaste a tu destino!"
            detail = "Toca «Finalizar viaje» para guardarlo en tu historial."
        }
    }

    fun finishTrip() {
        val first = journey.first
        val last = journey.last
        val steps = if (journey.hasTransfer) {
            "Aborda en ${first.boarding.name} → transbordo en ${first.alighting.name} a ${last.routeName} → " +
                "desciende en ${last.alighting.name}"
        } else {
            "Aborda en ${first.boarding.name} → desciende en ${first.alighting.name}"
        }
        val option = RouteOption(
            first.routeId.toString(), journey.name.take(120), first.transportType,
            journey.totalMinutes, journey.price ?: -1.0,
            journey.walkMeters.toInt(), null, steps, null,
            journey.rideMinutes, journey.totalMinutes,
            first.boarding.name, first.boarding.order, last.alighting.name, last.alighting.order
        )
        val originText = originLabel.ifBlank { String.format(Locale.US, "Mi origen (%.5f, %.5f)", journey.origin.lat, journey.origin.lng) }
        val record = TripRecord.fromRouteOption(sessionId, option, originText, destText, startTime, now(), "Finalizado")
        TripHistoryManager.saveCompletedTrip(context, record)
        Notifier.cancel(context)
        val token = shareToken
        scope.launch {
            if (token != null) { Backend.stopShare(token); shareToken = null }
            if (record != null && Session.isLoggedIn) Backend.saveTrip(record, journey.first.routeId)
            toast(context, "Viaje finalizado y guardado en tu historial.")
            onGoHome()
        }
    }

    // ---- Qué se dibuja
    val lines = ArrayList<MapLine>()
    for (leg in journey.legs) {
        lines.add(MapLine(leg.ridePath, leg.routeColor, 11f))
        if (leg.walkToStopM > 1.0) lines.add(MapLine(listOf(leg.origin, leg.boarding.point), WALK_LINE_COLOR, 7f, dashed = true))
        if (leg.walkFromStopM > 1.0) lines.add(MapLine(listOf(leg.alighting.point, leg.destination), WALK_LINE_COLOR, 7f, dashed = true))
    }
    val pins = ArrayList<MapPin>()
    for (leg in journey.legs) {
        for (rs in leg.rideStops) {
            val kind = when (rs.stop.id) {
                leg.boarding.id -> PinKind.BOARDING
                leg.alighting.id -> PinKind.ALIGHTING
                else -> PinKind.STOP
            }
            pins.add(MapPin(rs.stop.point, kind, rs.stop.name, color = leg.routeColor))
        }
    }
    pins.add(MapPin(journey.destination, PinKind.DESTINATION, "Tu destino"))
    pins.add(MapPin(position, PinKind.USER, "Tú"))

    // ---- Ícono y color de la fase actual
    val phaseIcon = when (phase) {
        Phase.WALK_TO_STOP, Phase.WALK_TO_DEST -> R.drawable.ic_walk
        Phase.WAITING -> R.drawable.ic_clock
        Phase.RIDING -> R.drawable.ic_bus
        Phase.ARRIVED -> R.drawable.ic_check_circle
    }
    val phaseColor = when (phase) {
        Phase.WAITING -> AccentOrange
        Phase.RIDING -> Color(plan.routeColor)
        Phase.ARRIVED -> AccentGreen
        else -> AccentBlue
    }

    // ---- Acción principal de la fase (un solo botón grande)
    val primaryText: String?
    val primaryAction: () -> Unit
    when (phase) {
        Phase.WALK_TO_STOP -> {
            primaryText = if (simulate) null else "Ya llegué al paradero"
            primaryAction = { goTo(Phase.WAITING) }
        }
        Phase.WAITING -> {
            primaryText = "Ya subí a la combi"
            primaryAction = { goTo(Phase.RIDING) }
        }
        Phase.RIDING -> {
            primaryText = if (simulate) null else "Ya me bajé"
            primaryAction = { goTo(Phase.WALK_TO_DEST) }
        }
        Phase.WALK_TO_DEST -> {
            primaryText = when {
                simulate -> null
                nextLeg != null -> "Llegué al paradero de transbordo"
                else -> "Ya llegué a mi destino"
            }
            primaryAction = { nextLegOrArrive() }
        }
        Phase.ARRIVED -> {
            primaryText = "Finalizar viaje"
            primaryAction = { finishTrip() }
        }
    }

    var menuOpen by remember { mutableStateOf(false) }
    var moreOptions by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(BgScreen).systemBarsPadding()) {
        // ---- Mapa (ocupa todo el espacio libre)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            OsmMap(
                modifier = Modifier.fillMaxSize(),
                lines = lines,
                pins = pins,
                fitPoints = journey.legs.flatMap { it.ridePath } + journey.origin + journey.destination,
                fitKey = "live",
                followPoint = if (follow) position else null
            )

            // Barra superior flotante: volver · ruta actual · favorito · menú
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FloatingCircle(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_arrow_back), "Volver", Modifier.size(22.dp), tint = TextPrimary)
                }
                AppCard(
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    shape = RoundedCornerShape(18.dp), elevation = 6.dp
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        RouteTag(plan.routeName, plan.routeColor, fontSize = 12)
                        Text(
                            (if (journey.hasTransfer) "Combi ${legIndex + 1} de ${journey.legs.size} · " else "") +
                                if (simulate) "Simulación" else "GPS en vivo",
                            color = if (simulate) AccentOrange else AccentGreen, fontSize = 11.sp,
                            modifier = Modifier.padding(top = 2.dp, start = 2.dp)
                        )
                    }
                }
                FloatingCircle(onClick = {
                    if (!Session.isLoggedIn) {
                        toast(context, "Inicia sesión para guardar rutas favoritas.")
                        onLogin()
                    } else if (!favoriteSaved) {
                        scope.launch {
                            when (val r = Backend.favoritePlan(journey, originLabel, destinationLabel)) {
                                is ApiResult.Success -> { favoriteSaved = true; toast(context, "Guardada en favoritos ⭐") }
                                is ApiResult.Error -> toast(context, r.message, long = true)
                            }
                        }
                    }
                }) {
                    Text(if (favoriteSaved) "⭐" else "☆", fontSize = 20.sp, color = TextPrimary)
                }
                Box(Modifier.padding(start = 8.dp)) {
                    FloatingCircle(onClick = { menuOpen = true }) {
                        Text("⋮", fontSize = 22.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text((if (simulate) "✓ " else "") + "Modo simulación") },
                            onClick = {
                                simulate = !simulate; phaseIndex = 0; legIndex = 0; legDistance = 0.0
                                menuOpen = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text((if (follow) "✓ " else "") + "Seguirme en el mapa") },
                            onClick = { follow = !follow; menuOpen = false }
                        )
                        if (simulate) {
                            DropdownMenuItem(
                                text = { Text("Velocidad de simulación: x${SPEEDS[speedIndex]}") },
                                onClick = { speedIndex = (speedIndex + 1) % SPEEDS.size }
                            )
                        }
                    }
                }
            }
        }

        // ---- Panel inferior: la instrucción actual en grande; lo demás en "Más opciones"
        AppCard(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp), elevation = 12.dp
        ) {
            Column(
                Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            ) {
                // asa: tocarla muestra u oculta las opciones
                Box(
                    Modifier.fillMaxWidth().clickable { moreOptions = !moreOptions }.padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(width = 42.dp, height = 5.dp).background(DividerColor, RoundedCornerShape(3.dp)))
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(48.dp).background(phaseColor.copy(alpha = 0.15f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(painterResource(phaseIcon), null, Modifier.size(26.dp), tint = phaseColor)
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(title, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(detail, color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }

                if (!simulate && !hasPermission) {
                    Text(
                        "Sin permiso de ubicación: usa los botones o activa el modo simulación en el menú ⋮.",
                        color = AccentOrange, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                    )
                } else if (!simulate && realPosition == null) {
                    Text("Esperando señal de GPS…", color = AccentOrange, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }

                if (getOffNow) {
                    AppCard(
                        Modifier.fillMaxWidth().padding(top = 10.dp),
                        containerColor = NoticeBg
                    ) {
                        Text(
                            "🔔 ¡Prepárate para bajar! Tu paradero es ${plan.alighting.name} " +
                                "(faltan $stopsLeft ${if (stopsLeft == 1) "parada" else "paradas"}).",
                            color = NoticeText, fontSize = 13.sp,
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                // acción principal + SOS siempre a la mano
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (primaryText != null) {
                        PrimaryButton(
                            primaryText, onClick = primaryAction, height = 52.dp,
                            containerColor = if (phase == Phase.ARRIVED) AccentGreen else null,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Text(
                            "Simulando… (velocidad x${SPEEDS[speedIndex]})", color = TextMuted, fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (phase != Phase.ARRIVED) {
                        Box(
                            Modifier.size(52.dp)
                                .background(Color(0xFFDC2626), CircleShape)
                                .clickable { sendSos() },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("SOS", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }

                TextButton(
                    onClick = { moreOptions = !moreOptions },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(if (moreOptions) "Menos opciones ▴" else "Más opciones ▾", color = AccentText, fontSize = 13.sp)
                }

                if (moreOptions) {
                    Text(
                        "${journey.name} · ~${journey.totalMinutes} min" +
                            (journey.price?.let { String.format(Locale.getDefault(), " · S/ %.2f", it) } ?: ""),
                        color = TextMuted, fontSize = 12.sp
                    )
                    if (phase != Phase.ARRIVED) {
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryButton(
                                if (sharing) "Un momento…" else if (shareToken != null) "Compartiendo ✓" else "Compartir mi viaje",
                                fontSize = 13, enabled = !sharing,
                                onClick = { if (shareToken != null) startSharing() else onShareClick() },
                                modifier = Modifier.weight(1f)
                            )
                            if (shareToken != null) {
                                SecondaryButton(
                                    "Dejar de compartir", fontSize = 13,
                                    onClick = {
                                        val token = shareToken
                                        shareToken = null
                                        if (token != null) scope.launch { Backend.stopShare(token) }
                                        toast(context, "Dejaste de compartir tu ubicación.")
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        SecondaryButton(
                            "Finalizar viaje", fontSize = 13,
                            onClick = { showConfirm = true },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                        )
                    }
                }
            }
        }
    }

    if (showConsent) {
        AlertDialog(
            onDismissRequest = { showConsent = false },
            title = { Text("Compartir tu ubicación") },
            text = {
                Text(
                    "Si continúas, tu ubicación en tiempo real podrá verse en un enlace que tú envías a quien elijas, " +
                        "solo mientras dure este viaje. Al terminar, se borra. Puedes dejar de compartir cuando quieras."
                )
            },
            confirmButton = {
                TextButton(onClick = { showConsent = false; AppSettings.acceptShareConsent(); startSharing() }) { Text("Acepto") }
            },
            dismissButton = { TextButton(onClick = { showConsent = false }) { Text("Cancelar") } }
        )
    }

    if (showShare) {
        val link = shareUrl ?: ""
        val text = "Hola, estoy viajando en ${journey.name} con RutaYa. Sigue mi viaje en tiempo real aquí: $link"
        AlertDialog(
            onDismissRequest = { showShare = false },
            title = { Text("Enviar mi viaje por WhatsApp") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (contacts.isEmpty()) {
                        Text("Aún no tienes personas de confianza. Agrégalas en la pestaña Seguridad, o envía el enlace a cualquiera:", fontSize = 13.sp)
                    }
                    for (c in contacts) {
                        TextButton(onClick = {
                            val number = if (c.phone.length == 9) "51${c.phone}" else c.phone
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$number?text=" + Uri.encode(text)))
                                )
                            } catch (e: ActivityNotFoundException) {
                                toast(context, "No se pudo abrir WhatsApp.")
                            }
                        }) { Text("📲 ${c.name}", fontSize = 15.sp) }
                    }
                    TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Compartir enlace"))
                    }) { Text("🔗 Enviar el enlace a otra persona…", fontSize = 14.sp) }
                    if (ApiConfig.SERVER.startsWith("http://192.168") || ApiConfig.SERVER.startsWith("http://10.")) {
                        Text(
                            "Nota: mientras pruebas en tu red local, el enlace solo abre dentro de tu mismo Wi‑Fi. " +
                                "Funcionará para todos cuando la API esté en la nube.",
                            fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showShare = false }) { Text("Listo") } }
        )
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("¿Finalizar el viaje?") },
            text = { Text("Aún no llegas a tu destino. Si finalizas ahora, el viaje se guardará igualmente en tu historial.") },
            confirmButton = { TextButton(onClick = { showConfirm = false; finishTrip() }) { Text("Finalizar") } },
            dismissButton = { TextButton(onClick = { showConfirm = false }) { Text("Seguir viajando") } }
        )
    }
}

/** Botón redondo flotante sobre el mapa (volver, favorito, menú). */
@Composable
private fun FloatingCircle(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(46.dp)
            .shadow(6.dp, CircleShape)
            .background(CardSurface, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { content() }
}
