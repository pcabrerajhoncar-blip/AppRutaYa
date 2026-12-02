package com.rutaya.app.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rutaya.app.R
import com.rutaya.app.domain.Geo
import com.rutaya.app.location.Gps
import com.rutaya.app.model.GeoPt
import com.rutaya.app.ui.theme.AccentBlue
import com.rutaya.app.ui.theme.CardSurface
import com.rutaya.app.ui.theme.DividerColor
import com.rutaya.app.ui.theme.TextMuted
import com.rutaya.app.ui.theme.TextPrimary
import com.rutaya.app.ui.theme.isDark
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.views.overlay.TilesOverlay
import com.rutaya.app.network.ApiConfig
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

enum class PinKind { STOP, BOARDING, ALIGHTING, USER, ORIGIN, DESTINATION }

/** Línea del mapa. [dashed] = tramo a pie (se dibuja con puntitos). */
data class MapLine(
    val points: List<GeoPt>,
    val color: Int,
    val width: Float = 8f,
    val dashed: Boolean = false,
    /** true = se dibujan flechitas que indican hacia dónde avanza la combi y el trazo se anima al abrir el mapa. */
    val arrows: Boolean = false
)

/** Marcador del mapa. [id] sirve para saber cuál se tocó; [color] cambia el color de un paradero (STOP). */
data class MapPin(
    val point: GeoPt,
    val kind: PinKind,
    val title: String? = null,
    val id: Int? = null,
    val color: Int? = null
)

/** Color de los tramos a pie. */
const val WALK_LINE_COLOR: Int = 0xFF5B7083.toInt()

private val CHICLAYO = GeoPoint(-6.7714, -79.8409)

/** Zona en la que se puede mover el mapa: Chiclayo, Lambayeque, Pimentel, Monsefú y alrededores. */
private val AREA = BoundingBox(-6.55, -79.62, -6.98, -80.02)

/** Desde este zoom se dibujan los paraderos intermedios (de lejos solo se ve la línea). */
private const val STOP_MIN_ZOOM = 14.5
private const val STOP_TAG = "paradero"

/** Las flechas de dirección se ven desde este zoom. */
private const val ARROW_MIN_ZOOM = 13.5
private const val ARROW_TAG = "flecha"
private const val ARROW_SPACING_M = 320.0
private const val MAX_ARROWS_PER_LINE = 140

/** CARTO exige una clave (gratis para uso no comercial); se agrega al final de cada dirección de mosaico. */
private val CARTO_ENDING = "@2x.png?key=" + ApiConfig.CARTO_KEY
private val HAS_CARTO = ApiConfig.CARTO_KEY.isNotBlank()

/** Mapa claro estilo "Voyager" de CARTO (calles blancas, colores suaves), en alta resolución. */
private val VOYAGER = XYTileSource(
    "CartoVoyagerK", 0, 20, 256, CARTO_ENDING,
    arrayOf(
        "https://a.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://c.basemaps.cartocdn.com/rastertiles/voyager/",
        "https://d.basemaps.cartocdn.com/rastertiles/voyager/"
    ),
    "© OpenStreetMap © CARTO"
)

/** Versión oscura ("Dark Matter") para el modo oscuro. */
private val DARK = XYTileSource(
    "CartoDarkMatterK", 0, 20, 256, CARTO_ENDING,
    arrayOf(
        "https://a.basemaps.cartocdn.com/dark_all/",
        "https://b.basemaps.cartocdn.com/dark_all/",
        "https://c.basemaps.cartocdn.com/dark_all/",
        "https://d.basemaps.cartocdn.com/dark_all/"
    ),
    "© OpenStreetMap © CARTO"
)

/** Mapa a usar: CARTO si hay clave; si no, el estándar de OpenStreetMap. */
private fun baseMap(): ITileSource = when {
    !HAS_CARTO -> TileSourceFactory.MAPNIK
    isDark -> DARK
    else -> VOYAGER
}

/**
 * Mapa que se redibuja a partir de listas de líneas y marcadores.
 * [fitKey] cambia cuando se quiere reencuadrar el mapa sobre [fitPoints].
 * Si [followPoint] no es null, el mapa se centra en ese punto.
 * [showControls] muestra los botones flotantes "ver todo" y "mi ubicación".
 */
@Composable
fun OsmMap(
    modifier: Modifier = Modifier,
    lines: List<MapLine>,
    pins: List<MapPin>,
    fitPoints: List<GeoPt>? = null,
    fitKey: Any? = null,
    followPoint: GeoPt? = null,
    onTap: ((GeoPt) -> Unit)? = null,
    /** Se llama cada vez que el centro del mapa cambia (al arrastrar o hacer zoom). */
    onCenterChanged: ((GeoPt) -> Unit)? = null,
    /** Si no es null, tocar un marcador llama a esta función; si es null, se muestra su nombre en una tarjeta. */
    onPinClick: ((MapPin) -> Unit)? = null,
    showControls: Boolean = true,
    /** Espacio extra (dp) debajo de los botones, por si un panel tapa la parte de abajo del mapa. */
    controlsBottomPadding: Int = 0,
    /** true mientras el mapa se está moviendo (para animar el pin central al elegir un punto). */
    onMovingChanged: ((Boolean) -> Unit)? = null,
    /** Anima el dibujo de las líneas con [MapLine.arrows] cada vez que cambia [fitKey]. */
    animateLines: Boolean = true
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val centerCallback by rememberUpdatedState(onCenterChanged)
    val movingCallback by rememberUpdatedState(onMovingChanged)
    val holder = remember { arrayOfNulls<MapView>(1) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var selected by remember { mutableStateOf<MapPin?>(null) }
    var myLocation by remember { mutableStateOf<GeoPt?>(null) }

    // Punto azul de "mi ubicación": aparece solo si ya hay permiso de ubicación
    LaunchedEffect(Unit) {
        if (Gps.hasPermission(context)) {
            val loc = Gps.currentLocation(context)
            if (loc != null) myLocation = GeoPt(loc.latitude, loc.longitude)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> holder[0]?.onResume()
                Lifecycle.Event.ON_PAUSE -> holder[0]?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            holder[0]?.onDetach()
            holder[0] = null
        }
    }

    // Si la pantalla no dibuja tu posición, se agrega el punto azul de "mi ubicación".
    val here = myLocation
    val allPins = if (here != null && pins.none { it.kind == PinKind.USER }) {
        pins + MapPin(here, PinKind.USER, "Tú")
    } else {
        pins
    }
    val tapPin: (MapPin) -> Unit = { pin -> if (onPinClick != null) onPinClick(pin) else selected = pin }

    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                Configuration.getInstance().load(
                    ctx.applicationContext,
                    ctx.applicationContext.getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
                )
                Configuration.getInstance().userAgentValue = "RutaYa/1.0 (com.rutaya.app)"
                MapView(ctx).apply {
                    setTileSource(baseMap())
                    isTilesScaledToDpi = true
                    setMultiTouchControls(true)
                    zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                    isHorizontalMapRepetitionEnabled = false
                    isVerticalMapRepetitionEnabled = false
                    minZoomLevel = 11.0
                    maxZoomLevel = 19.0
                    setScrollableAreaLimitDouble(AREA)
                    controller.setZoom(14.0)
                    controller.setCenter(CHICLAYO)
                    val view = this
                    var moving = false
                    val stopped = Runnable { moving = false; movingCallback?.invoke(false) }
                    val markMoving = {
                        if (!moving) { moving = true; movingCallback?.invoke(true) }
                        view.removeCallbacks(stopped)
                        view.postDelayed(stopped, 220L)
                    }
                    addMapListener(object : MapListener {
                        override fun onScroll(event: ScrollEvent?): Boolean {
                            markMoving()
                            centerCallback?.let { cb ->
                                val c = view.mapCenter
                                cb(GeoPt(c.latitude, c.longitude))
                            }
                            return false
                        }

                        override fun onZoom(event: ZoomEvent?): Boolean {
                            updateStopVisibility(view)
                            markMoving()
                            centerCallback?.let { cb ->
                                val c = view.mapCenter
                                cb(GeoPt(c.latitude, c.longitude))
                            }
                            return false
                        }
                    })
                    holder[0] = this
                }
            },
            update = { map ->
                val source = baseMap()
                if (map.tileProvider.tileSource.name() != source.name()) map.setTileSource(source)
                // sin clave de CARTO el mapa de OSM no tiene versión oscura: se invierten sus colores
                map.overlayManager.tilesOverlay.setColorFilter(if (!HAS_CARTO && isDark) TilesOverlay.INVERT_COLORS else null)
                val newFit = fitKey != null && map.tag != fitKey
                val animate = animateLines && newFit && lines.any { it.arrows && !it.dashed }
                render(map, lines, allPins, onTap, tapPin, animate) { selected = null }
                if (followPoint != null) {
                    map.controller.animateTo(GeoPoint(followPoint.lat, followPoint.lng))
                } else if (fitKey != null && map.tag != fitKey) {
                    map.tag = fitKey
                    if (!fitPoints.isNullOrEmpty()) fit(map, fitPoints)
                }
            }
        )

        // Créditos del mapa (obligatorios), pequeños y discretos.
        Text(
            if (HAS_CARTO) "© OpenStreetMap © CARTO" else "© OpenStreetMap",
            color = TextMuted, fontSize = 9.sp,
            modifier = Modifier.align(Alignment.BottomStart)
                .padding(4.dp)
                .background(CardSurface.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp)
        )

        // Botones flotantes redondos
        if (showControls) {
            Column(
                Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = (18 + controlsBottomPadding).dp)
            ) {
                if (!fitPoints.isNullOrEmpty()) {
                    MapRoundButton(R.drawable.ic_bus, "Ver todo el recorrido") {
                        holder[0]?.let { fit(it, fitPoints) }
                    }
                }
                MapRoundButton(R.drawable.ic_my_location, "Mi ubicación", Modifier.padding(top = 10.dp)) {
                    scope.launch {
                        val loc = if (Gps.hasPermission(context)) Gps.currentLocation(context) else null
                        if (loc == null) {
                            toast(context, "No pude obtener tu ubicación. Revisa el permiso y el GPS.")
                        } else {
                            val p = GeoPt(loc.latitude, loc.longitude)
                            myLocation = p
                            holder[0]?.controller?.animateTo(GeoPoint(p.lat, p.lng), 16.5, 600L)
                        }
                    }
                }
            }
        }

        // Tarjeta con el nombre del marcador tocado (en lugar del globo gris de osmdroid)
        val pinShown = selected
        if (pinShown != null) {
            Row(
                Modifier.align(Alignment.TopCenter).padding(10.dp).fillMaxWidth()
                    .shadow(6.dp, RoundedCornerShape(14.dp))
                    .background(CardSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, DividerColor, RoundedCornerShape(14.dp))
                    .clickable { selected = null }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    pinShown.title ?: "Punto del mapa", color = TextPrimary, fontSize = 14.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2
                )
                Text("✕", color = TextMuted, fontSize = 16.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun MapRoundButton(
    @DrawableRes icon: Int,
    description: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier.size(46.dp)
            .shadow(6.dp, CircleShape)
            .background(CardSurface, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(painterResource(icon), description, Modifier.size(22.dp), tint = AccentBlue)
    }
}

private fun fit(map: MapView, points: List<GeoPt>) {
    val geo = points.map { GeoPoint(it.lat, it.lng) }
    if (geo.size == 1) {
        map.controller.setZoom(17.0)
        map.controller.setCenter(geo[0])
        return
    }
    val box = BoundingBox.fromGeoPoints(geo)
    if (map.width > 0 && map.height > 0) {
        map.zoomToBoundingBox(box, true, 140)
    } else {
        map.addOnFirstLayoutListener { _, _, _, _, _ -> map.zoomToBoundingBox(box, false, 140) }
    }
}

/** Los paraderos intermedios solo se ven de cerca. */
private fun updateStopVisibility(map: MapView) {
    val visible = map.zoomLevelDouble >= STOP_MIN_ZOOM
    val arrowsVisible = map.zoomLevelDouble >= ARROW_MIN_ZOOM
    var changed = false
    for (o in map.overlays) {
        if (o is Marker && o.relatedObject == STOP_TAG && o.isEnabled != visible) {
            o.isEnabled = visible
            changed = true
        }
        if (o is Marker && o.relatedObject == ARROW_TAG && o.isEnabled != arrowsVisible) {
            o.isEnabled = arrowsVisible
            changed = true
        }
    }
    if (changed) map.invalidate()
}

/** Estado de la animación de dibujo de un mapa (el trazo "crece" de inicio a fin). */
private class DrawAnim {
    var progress = 1f
    var animator: ValueAnimator? = null
    var polys = ArrayList<Pair<Polyline, List<GeoPoint>>>()
    var rerender: (() -> Unit)? = null
}

private val animations = java.util.WeakHashMap<MapView, DrawAnim>()

private fun bearingOf(a: GeoPt, b: GeoPt): Double {
    val dLat = b.lat - a.lat
    val dLng = (b.lng - a.lng) * Math.cos(Math.toRadians((a.lat + b.lat) / 2))
    var deg = Math.toDegrees(Math.atan2(dLng, dLat)) // 0 = norte, en sentido horario
    if (deg < 0) deg += 360.0
    return deg
}

/** Puntos del trazo (cada [spacingM] m) con la dirección en que avanza la combi ahí. */
private fun arrowSpots(points: List<GeoPt>, spacingM: Double): List<Pair<GeoPt, Double>> {
    val out = ArrayList<Pair<GeoPt, Double>>()
    var next = spacingM / 2
    var acc = 0.0
    for (i in 0 until points.size - 1) {
        val a = points[i]
        val b = points[i + 1]
        val seg = Geo.distance(a, b)
        if (seg <= 0.0) continue
        while (acc + seg >= next && out.size < MAX_ARROWS_PER_LINE) {
            val t = (next - acc) / seg
            out.add(GeoPt(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t) to bearingOf(a, b))
            next += spacingM
        }
        acc += seg
    }
    return out
}

/** Flecha blanca con borde del color de la línea, girada hacia [bearing] grados (0 = norte). */
private fun arrowIcon(ctx: Context, color: Int, bearing: Int): Drawable {
    val d = ctx.resources.displayMetrics.density
    val px = (18 * d).toInt()
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.rotate(bearing.toFloat(), px / 2f, px / 2f)
    val path = android.graphics.Path()
    path.moveTo(px / 2f, 2.5f * d)
    path.lineTo(px - 4f * d, px - 3.5f * d)
    path.lineTo(px / 2f, px - 6.5f * d)
    path.lineTo(4f * d, px - 3.5f * d)
    path.close()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.style = Paint.Style.FILL
    paint.color = android.graphics.Color.WHITE
    canvas.drawPath(path, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.6f * d
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = color
    canvas.drawPath(path, paint)
    return BitmapDrawable(ctx.resources, bmp)
}

private fun render(
    map: MapView,
    lines: List<MapLine>,
    pins: List<MapPin>,
    onTap: ((GeoPt) -> Unit)?,
    onPinClick: (MapPin) -> Unit,
    animate: Boolean,
    onEmptyTap: () -> Unit
) {
    val anim = animations.getOrPut(map) { DrawAnim() }
    if (animate) {
        val old = anim.animator
        anim.animator = null
        old?.cancel()
        anim.progress = 0f
    }
    anim.polys = ArrayList()
    anim.rerender = { render(map, lines, pins, onTap, onPinClick, false, onEmptyTap) }
    val animating = anim.progress < 1f

    map.overlays.clear()
    val d = map.context.resources.displayMetrics.density

    /** Puntos que se dibujan ahora (todos, o solo los primeros mientras dura la animación). */
    fun shown(all: List<GeoPoint>, animated: Boolean): List<GeoPoint> =
        if (animating && animated) all.subList(0, maxOf(2, (all.size * anim.progress).toInt()).coerceAtMost(all.size)) else all

    map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
        override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
            onEmptyTap()
            onTap?.invoke(GeoPt(p.latitude, p.longitude))
            return onTap != null
        }

        override fun longPressHelper(p: GeoPoint): Boolean = false
    }))

    // Primero el borde de todas las rutas y luego las rutas encima (como en Google Maps).
    for (line in lines) {
        if (line.points.size < 2 || line.dashed) continue
        val casing = Polyline()
        val casingPts = line.points.map { GeoPoint(it.lat, it.lng) }
        casing.setPoints(shown(casingPts, line.arrows))
        if (line.arrows) anim.polys.add(casing to casingPts)
        casing.outlinePaint.color = if (isDark) 0xFF0B1220.toInt() else android.graphics.Color.WHITE
        casing.outlinePaint.strokeWidth = line.width * 0.55f * d + 4 * d
        casing.outlinePaint.strokeCap = Paint.Cap.ROUND
        casing.outlinePaint.strokeJoin = Paint.Join.ROUND
        casing.infoWindow = null
        map.overlays.add(casing)
    }
    for (line in lines) {
        if (line.points.size < 2) continue
        val polyline = Polyline()
        val linePts = line.points.map { GeoPoint(it.lat, it.lng) }
        polyline.setPoints(shown(linePts, line.arrows && !line.dashed))
        if (line.arrows && !line.dashed) anim.polys.add(polyline to linePts)
        polyline.outlinePaint.color = line.color
        polyline.outlinePaint.strokeCap = Paint.Cap.ROUND
        polyline.outlinePaint.strokeJoin = Paint.Join.ROUND
        if (line.dashed) {
            // tramo a pie: puntitos redondos
            polyline.outlinePaint.strokeWidth = 5 * d
            polyline.outlinePaint.pathEffect = DashPathEffect(floatArrayOf(0.1f, 9 * d), 0f)
        } else {
            polyline.outlinePaint.strokeWidth = line.width * 0.55f * d
        }
        polyline.infoWindow = null
        map.overlays.add(polyline)
    }

    val ctx = map.context
    if (!animating) {
        val arrowsVisible = map.zoomLevelDouble >= ARROW_MIN_ZOOM
        for (line in lines) {
            if (!line.arrows || line.dashed || line.points.size < 2) continue
            val cache = HashMap<Int, Drawable>()
            for ((point, bearing) in arrowSpots(line.points, ARROW_SPACING_M)) {
                val step = ((Math.round(bearing / 15.0) * 15).toInt()) % 360
                val marker = Marker(map)
                marker.position = GeoPoint(point.lat, point.lng)
                marker.icon = cache.getOrPut(step) { arrowIcon(ctx, line.color, step) }
                marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                marker.infoWindow = null
                marker.relatedObject = ARROW_TAG
                marker.isEnabled = arrowsVisible
                marker.setOnMarkerClickListener { _, _ -> false }
                map.overlays.add(marker)
            }
        }
    }

    val showStops = map.zoomLevelDouble >= STOP_MIN_ZOOM
    // los paraderos van debajo de los pines importantes
    val ordered = pins.sortedBy { if (it.kind == PinKind.STOP) 0 else 1 }
    for (pin in ordered) {
        val marker = Marker(map)
        marker.position = GeoPoint(pin.point.lat, pin.point.lng)
        marker.icon = pinIcon(ctx, pin)
        val centered = pin.kind != PinKind.DESTINATION
        marker.setAnchor(Marker.ANCHOR_CENTER, if (centered) Marker.ANCHOR_CENTER else Marker.ANCHOR_BOTTOM)
        if (pin.title != null) marker.title = pin.title
        marker.infoWindow = null
        if (pin.kind == PinKind.STOP) {
            marker.relatedObject = STOP_TAG
            marker.isEnabled = showStops
        }
        if (pin.kind != PinKind.USER) {
            marker.setOnMarkerClickListener { _, _ -> onPinClick(pin); true }
        }
        map.overlays.add(marker)
    }
    map.invalidate()

    if (animate && animating) {
        val va = ValueAnimator.ofFloat(0f, 1f)
        va.duration = 1500L
        va.startDelay = 250L
        va.interpolator = AccelerateDecelerateInterpolator()
        va.addUpdateListener { a ->
            anim.progress = a.animatedValue as Float
            for ((poly, pts) in anim.polys) {
                poly.setPoints(pts.subList(0, maxOf(2, (pts.size * anim.progress).toInt()).coerceAtMost(pts.size)))
            }
            map.invalidate()
        }
        va.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (anim.animator === va) {
                    anim.animator = null
                    anim.progress = 1f
                    anim.rerender?.invoke()
                }
            }
        })
        anim.animator = va
        va.start()
    }
}

private fun pinIcon(ctx: Context, pin: MapPin): Drawable = when (pin.kind) {
    PinKind.STOP -> stopDot(ctx, pin.color ?: 0xFFF59E0B.toInt())
    PinKind.BOARDING -> iconCircle(ctx, 0xFF16A34A.toInt(), R.drawable.ic_bus)
    PinKind.ALIGHTING -> iconCircle(ctx, 0xFFDC2626.toInt(), R.drawable.ic_flag)
    PinKind.USER -> userIcon(ctx)
    PinKind.ORIGIN -> originIcon(ctx)
    PinKind.DESTINATION -> tintedPin(ctx, 0xFFEA4335.toInt(), 44f)
}

/** Paradero: punto blanco pequeño con borde del color de la ruta. */
private fun stopDot(ctx: Context, color: Int): Drawable {
    val d = ctx.resources.displayMetrics.density
    val px = (16 * d).toInt()
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = color
    canvas.drawCircle(px / 2f, px / 2f, px / 2f - 0.5f * d, paint)
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(px / 2f, px / 2f, px / 2f - 3.5f * d, paint)
    return BitmapDrawable(ctx.resources, bmp)
}

/** Círculo de color con borde blanco y un ícono blanco al centro (subida / bajada). */
private fun iconCircle(ctx: Context, color: Int, @DrawableRes icon: Int): Drawable {
    val d = ctx.resources.displayMetrics.density
    val px = (34 * d).toInt()
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = 0x33000000
    canvas.drawCircle(px / 2f, px / 2f + 1 * d, px / 2f - 1 * d, paint)
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(px / 2f, px / 2f, px / 2f - 1.5f * d, paint)
    paint.color = color
    canvas.drawCircle(px / 2f, px / 2f, px / 2f - 4 * d, paint)
    val drawable = ContextCompat.getDrawable(ctx, icon)?.mutate()
    if (drawable != null) {
        val wrapped = DrawableCompat.wrap(drawable)
        DrawableCompat.setTint(wrapped, android.graphics.Color.WHITE)
        val size = (16 * d).toInt()
        val left = (px - size) / 2
        wrapped.setBounds(left, left, left + size, left + size)
        wrapped.draw(canvas)
    }
    return BitmapDrawable(ctx.resources, bmp)
}

/** Tu ubicación: punto azul con halo (como en Maps). */
private fun userIcon(ctx: Context): Drawable {
    val d = ctx.resources.displayMetrics.density
    val px = (36 * d).toInt()
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = 0x332563EB
    canvas.drawCircle(px / 2f, px / 2f, px / 2f, paint)
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(px / 2f, px / 2f, 9 * d, paint)
    paint.color = 0xFF1A73E8.toInt()
    canvas.drawCircle(px / 2f, px / 2f, 6.5f * d, paint)
    return BitmapDrawable(ctx.resources, bmp)
}

/** Origen elegido: círculo oscuro con centro blanco. */
private fun originIcon(ctx: Context): Drawable {
    val d = ctx.resources.displayMetrics.density
    val px = (22 * d).toInt()
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(px / 2f, px / 2f, px / 2f, paint)
    paint.color = 0xFF1F2937.toInt()
    canvas.drawCircle(px / 2f, px / 2f, px / 2f - 2 * d, paint)
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(px / 2f, px / 2f, 3.5f * d, paint)
    return BitmapDrawable(ctx.resources, bmp)
}

private fun tintedPin(ctx: Context, color: Int, sizeDp: Float): Drawable {
    val px = (sizeDp * ctx.resources.displayMetrics.density).toInt()
    val base = ContextCompat.getDrawable(ctx, R.drawable.ic_location_pin)!!.mutate()
    val wrapped = DrawableCompat.wrap(base)
    DrawableCompat.setTint(wrapped, color)
    return BitmapDrawable(ctx.resources, wrapped.toBitmap(px, px))
}
