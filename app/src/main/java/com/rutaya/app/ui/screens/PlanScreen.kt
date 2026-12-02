package com.rutaya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rutaya.app.domain.TripPlanner
import com.rutaya.app.model.GeoPt
import com.rutaya.app.model.Journey
import com.rutaya.app.network.ApiResult
import com.rutaya.app.network.Place
import com.rutaya.app.network.Backend
import com.rutaya.app.storage.AppSettings
import com.rutaya.app.storage.Session
import com.rutaya.app.ui.components.toast
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.rutaya.app.data.TransitRepository
import com.rutaya.app.domain.ServiceHours
import com.rutaya.app.ui.components.ChoiceChip
import com.rutaya.app.ui.components.RouteTag
import com.rutaya.app.ui.components.SmallBadge
import com.rutaya.app.ui.components.formatMeters
import com.rutaya.app.ui.components.AppCard
import com.rutaya.app.ui.components.MapLine
import com.rutaya.app.ui.components.MapPin
import com.rutaya.app.ui.components.OsmMap
import com.rutaya.app.ui.components.PinKind
import com.rutaya.app.ui.components.PrimaryButton
import com.rutaya.app.ui.components.ScreenHeader
import com.rutaya.app.ui.theme.AccentBlue
import com.rutaya.app.ui.theme.AccentOrange
import com.rutaya.app.ui.theme.BgScreen
import com.rutaya.app.ui.theme.PrimaryNavy
import com.rutaya.app.ui.theme.TextPrimary
import com.rutaya.app.ui.theme.TextSecondary
import java.util.Locale

private const val RED = 0xFFB91C1C.toInt()

/** Estado compartido del planificador (origen, destino y resultados). Vive en el ViewModel. */
@Stable
class PlanState {
    var error by mutableStateOf<String?>(null)

    var origin by mutableStateOf<GeoPt?>(null)
    var originLabel by mutableStateOf("")
    var destination by mutableStateOf<GeoPt?>(null)
    var destinationLabel by mutableStateOf("")

    var query by mutableStateOf("")
    var places by mutableStateOf<List<Place>>(emptyList())
    var searchingPlaces by mutableStateOf(false)
    var placesMessage by mutableStateOf<String?>(null)

    var plans by mutableStateOf<List<Journey>>(emptyList())
    var message by mutableStateOf<String?>(null)

    /** Orden de los resultados: 0 = más rápida, 1 = menos caminata, 2 = más barata. */
    var sortMode by mutableStateOf(0)

    /** true mientras se calculan los viajes. */
    var searching by mutableStateOf(false)

    fun chooseOrigin(point: GeoPt, label: String) {
        origin = point
        originLabel = label
        plans = emptyList()
        message = null
    }

    fun chooseDestination(point: GeoPt, label: String) {
        destination = point
        destinationLabel = label
        places = emptyList()
        placesMessage = null
        plans = emptyList()
        message = null
    }

    /**
     * Calcula los viajes posibles (directos o con un transbordo) con las rutas guardadas en el teléfono.
     * Si aún no hay rutas guardadas, las descarga primero. Devuelve true si hay al menos un viaje.
     */
    suspend fun searchPlans(): Boolean {
        message = null
        val o = origin
        val d = destination
        if (o == null) { message = "Primero indica tu ubicación de origen."; return false }
        if (d == null) { message = "Indica tu destino: búscalo por nombre o elígelo en el mapa."; return false }
        val maxWalk = AppSettings.maxWalkM
        searching = true
        plans = emptyList()
        try {
            val data = TransitRepository.ensure()
            if (data == null) {
                message = "Aún no tengo las rutas descargadas. " +
                    (TransitRepository.lastError ?: "Conéctate a internet e inténtalo de nuevo.")
                return false
            }
            if (data.routes.isEmpty()) {
                message = "Todavía no hay rutas cargadas en el sistema."
                return false
            }
            val found = withContext(Dispatchers.Default) {
                TripPlanner.plan(o, d, data.routes, maxWalk.toDouble())
            }
            plans = found
            sortMode = 0
            if (found.isEmpty()) {
                val radius = maxWalk / TripPlanner.WALK_DETOUR
                val nearO = TripPlanner.routesNear(o, data.routes, radius).isNotEmpty()
                val nearD = TripPlanner.routesNear(d, data.routes, radius).isNotEmpty()
                message = when {
                    !nearO && !nearD -> "Ninguna ruta tiene paraderos a menos de $maxWalk m de tu origen ni de tu destino."
                    !nearO -> "Ninguna ruta tiene paraderos a menos de $maxWalk m de tu origen."
                    !nearD -> "Ninguna ruta tiene paraderos a menos de $maxWalk m de tu destino."
                    else -> "Hay rutas cerca, pero ninguna (ni combinando dos) te lleva en ese sentido, o es mejor ir " +
                        "caminando. Prueba otro punto o aumenta la caminata en Configuración."
                }
            }
            return found.isNotEmpty()
        } finally {
            searching = false
        }
    }
}

/**
 * Elegir origen o destino moviendo el mapa: el marcador queda fijo en el centro de la pantalla y el punto
 * elegido es el que queda bajo su base. Arriba del marcador se muestra la dirección de ese punto.
 */
@Composable
fun PickPointScreen(state: PlanState, forOrigin: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val start = remember {
        (if (forOrigin) state.origin else state.destination) ?: state.origin ?: GeoPt(-6.7714, -79.8409)
    }
    var center by remember { mutableStateOf(start) }
    var address by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf(start) }
    var targetKey by remember { mutableStateOf(0) }
    // true mientras arrastras el mapa: el pin "se levanta" (como en inDrive) y baja al soltar
    var moving by remember { mutableStateOf(false) }
    val lift by androidx.compose.animation.core.animateDpAsState(
        if (moving) 18.dp else 0.dp,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 500f),
        label = "pinLift"
    )

    // Cuando el mapa deja de moverse (0,6 s), se busca la dirección del punto central.
    LaunchedEffect(center) {
        address = null
        kotlinx.coroutines.delay(600)
        address = com.rutaya.app.network.PlaceSearch.reverse(center)
    }

    val pins = ArrayList<MapPin>()
    if (!forOrigin) state.origin?.let { pins.add(MapPin(it, PinKind.ORIGIN, "Tu ubicación")) }
    val pinColor = if (forOrigin) com.rutaya.app.ui.theme.AccentGreen else androidx.compose.ui.graphics.Color(0xFFDC2626)

    Column(Modifier.fillMaxSize().background(BgScreen).systemBarsPadding()) {
        ScreenHeader(
            if (forOrigin) "Elegir origen" else "Elegir destino",
            "Mueve el mapa para ubicar el punto",
            onBack = onBack
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            OsmMap(
                modifier = Modifier.fillMaxSize(),
                lines = emptyList(), pins = pins,
                fitPoints = listOf(target), fitKey = targetKey,
                onCenterChanged = { center = it },
                showControls = false,
                onMovingChanged = { moving = it }
            )

            // Sombra del pin en el suelo: se achica cuando el pin se levanta.
            Box(Modifier.align(Alignment.Center).size(0.dp)) {
                Box(
                    Modifier.wrapContentSize(unbounded = true)
                        .size(width = (16 - lift.value / 3).dp, height = 6.dp)
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.25f), RoundedCornerShape(50))
                )
            }
            // Marcador fijo: su base queda exactamente en el centro del mapa (sube y baja con animación).
            Box(Modifier.align(Alignment.Center).size(0.dp)) {
                Column(
                    Modifier.wrapContentSize(align = Alignment.BottomCenter, unbounded = true)
                        .offset(y = -lift),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        Modifier
                            .widthIn(max = 260.dp)
                            .background(PrimaryNavy, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            if (forOrigin) "Punto de origen" else "Punto de destino",
                            color = androidx.compose.ui.graphics.Color(0xFFCBD5E1), fontSize = 11.sp
                        )
                        Text(
                            if (moving) "Suelta para elegir este punto" else address ?: "Buscando dirección…",
                            color = androidx.compose.ui.graphics.Color.White, fontSize = 14.sp,
                            fontWeight = FontWeight.Bold, maxLines = 2
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.size(44.dp)
                            .background(com.rutaya.app.ui.theme.CardSurface, RoundedCornerShape(10.dp))
                            .border(2.dp, pinColor, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.material3.Icon(
                            androidx.compose.ui.res.painterResource(com.rutaya.app.R.drawable.ic_location_pin),
                            null, Modifier.size(26.dp), tint = pinColor
                        )
                    }
                    Box(Modifier.width(3.dp).height(18.dp).background(pinColor))
                }
            }

            // Botón "mi ubicación": centra el mapa donde estás.
            androidx.compose.material3.FloatingActionButton(
                onClick = {
                    scope.launch {
                        val loc = com.rutaya.app.location.Gps.currentLocation(context)
                        if (loc == null) {
                            toast(context, "No pude obtener tu ubicación. Revisa el permiso y el GPS.")
                        } else {
                            target = GeoPt(loc.latitude, loc.longitude)
                            targetKey++
                        }
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                containerColor = com.rutaya.app.ui.theme.CardSurface
            ) {
                androidx.compose.material3.Icon(
                    androidx.compose.ui.res.painterResource(com.rutaya.app.R.drawable.ic_my_location),
                    "Mi ubicación", Modifier.size(24.dp), tint = AccentBlue
                )
            }
        }
        Column(Modifier.fillMaxWidth().background(com.rutaya.app.ui.theme.CardSurface).padding(12.dp)) {
            Text(
                address ?: "Buscando dirección…",
                color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2
            )
            PrimaryButton(
                if (forOrigin) "Confirmar origen" else "Confirmar destino",
                enabled = address != null, height = 48.dp,
                modifier = Modifier.padding(top = 8.dp),
                onClick = {
                    val label = address ?: return@PrimaryButton
                    if (forOrigin) {
                        state.chooseOrigin(center, label)
                    } else {
                        state.chooseDestination(center, label)
                        state.query = label
                    }
                    onDone()
                }
            )
        }
    }
}

/** Lista de viajes posibles para ir del origen al destino, con opciones para ordenarlos. */
@Composable
fun PlanResultsScreen(
    state: PlanState,
    onBack: () -> Unit,
    onSelect: (Journey) -> Unit,
    onLogin: () -> Unit,
    onOpenRoute: (Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all = state.plans
    val fastest = all.minByOrNull { it.totalMinutes }
    val leastWalk = all.minByOrNull { it.walkMeters }
    val cheapest = all.filter { it.price != null }.minByOrNull { it.price ?: 0.0 }
    val sorted = when (state.sortMode) {
        1 -> all.sortedWith(compareBy<Journey>({ it.walkMeters }, { it.totalMinutes }))
        2 -> all.sortedWith(compareBy<Journey>({ it.price ?: Double.MAX_VALUE }, { it.totalMinutes }))
        else -> all.sortedBy { it.totalMinutes }
    }
    Column(Modifier.fillMaxSize().background(BgScreen).systemBarsPadding()) {
        ScreenHeader(
            "Rutas disponibles",
            if (all.isEmpty()) "Sin resultados" else "${all.size} ${if (all.size == 1) "opción" else "opciones"} · elige la que prefieras",
            onBack = onBack
        )
        if (all.size > 1) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
            ) {
                ChoiceChip("⚡ Rápida", state.sortMode == 0, { state.sortMode = 0 })
                ChoiceChip("🚶 Menos caminata", state.sortMode == 1, { state.sortMode = 1 })
                ChoiceChip("💰 Barata", state.sortMode == 2, { state.sortMode = 2 })
            }
        }
        if (all.isEmpty()) {
            Text(
                state.message ?: "No hay rutas para mostrar.", color = AccentOrange, fontSize = 14.sp,
                modifier = Modifier.padding(16.dp)
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)
        ) {
            items(sorted) { journey ->
                val badges = ArrayList<String>()
                if (all.size > 1) {
                    if (journey === fastest) badges.add("⚡ Más rápida")
                    if (journey === leastWalk) badges.add("🚶 Menos caminata")
                    if (journey === cheapest) badges.add("💰 Más barata")
                }
                JourneyCard(
                    journey, badges,
                    onClick = { onSelect(journey) },
                    onOpenRoute = onOpenRoute,
                    onFavorite = {
                        if (!Session.isLoggedIn) {
                            toast(context, "Inicia sesión para guardar rutas favoritas.")
                            onLogin()
                        } else {
                            scope.launch {
                                when (val r = Backend.favoritePlan(journey, state.originLabel, state.destinationLabel)) {
                                    is ApiResult.Success -> toast(context, "Guardada en favoritos ⭐")
                                    is ApiResult.Error -> toast(context, r.message, long = true)
                                }
                            }
                        }
                    }
                )
            }
        }
    }
}

/** Metros a pie "reales" (con las vueltas de las calles), redondeados a 10 m. */
private fun realWalk(straightM: Double): String = formatMeters(straightM * TripPlanner.WALK_DETOUR)

@Composable
private fun JourneyCard(
    journey: Journey,
    badges: List<String>,
    onClick: () -> Unit,
    onFavorite: () -> Unit,
    onOpenRoute: (Int) -> Unit
) {
    val data = TransitRepository.data
    AppCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), onClick = onClick) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                    for (leg in journey.legs) RouteTag(leg.routeName, leg.routeColor)
                }
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
                    Text("${journey.totalMinutes} min", color = com.rutaya.app.ui.theme.AccentText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        journey.price?.let { String.format(Locale.getDefault(), "S/ %.2f", it) } ?: "Precio sin dato",
                        color = TextSecondary, fontSize = 12.sp
                    )
                }
                TextButton(onClick = onFavorite) { Text("☆", fontSize = 20.sp) }
            }
            if (badges.isNotEmpty()) {
                Row(
                    Modifier.padding(top = 6.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
                ) { for (b in badges) SmallBadge(b) }
            }
            Text(
                "🚶 ${realWalk(journey.walkMeters)} a pie · 🕒 espera ~${journey.waitMinutes} min" +
                    if (journey.hasTransfer) " · 🔁 1 transbordo" else " · directo",
                color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
            )

            val first = journey.first
            Text(
                "1. Camina ${realWalk(first.walkToStopM)} hasta ${first.boarding.name}.",
                color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)
            )
            var step = 2
            journey.legs.forEachIndexed { i, leg ->
                Text(
                    "${step++}. Toma ${leg.routeName} y baja en ${leg.alighting.name} " +
                        "(${leg.stopsCount} ${if (leg.stopsCount == 1) "parada" else "paradas"}, ~${leg.rideMinutes} min).",
                    color = TextSecondary, fontSize = 13.sp
                )
                val next = journey.legs.getOrNull(i + 1)
                if (next != null) {
                    Text(
                        "${step++}. Transbordo: camina ${realWalk(leg.walkFromStopM)} hasta ${next.boarding.name}.",
                        color = TextSecondary, fontSize = 13.sp
                    )
                }
            }
            Text(
                "$step. Camina ${realWalk(journey.last.walkFromStopM)} hasta tu destino.",
                color = TextSecondary, fontSize = 13.sp
            )

            for (leg in journey.legs) {
                val route = data?.routeById?.get(leg.routeId) ?: continue
                if (ServiceHours.isOperating(route) == false) {
                    Text(
                        "⚠ ${leg.routeName} no está en servicio a esta hora (${ServiceHours.label(route)}).",
                        color = AccentOrange, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }

            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                journey.legs.forEachIndexed { i, leg ->
                    TextButton(onClick = { onOpenRoute(leg.routeId) }) {
                        Text(
                            if (journey.hasTransfer) "Ver ruta ${i + 1}" else "Ver recorrido",
                            color = TextSecondary, fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClick) {
                    Text("Elegir →", color = AccentBlue, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
