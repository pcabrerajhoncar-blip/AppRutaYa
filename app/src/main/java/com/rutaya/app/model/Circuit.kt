package com.rutaya.app.model

import java.io.Serializable

/** Coordenada geográfica simple (sin depender de osmdroid). */
data class GeoPt(val lat: Double, val lng: Double) : Serializable

/** Color por defecto de una ruta sin color asignado (rojo). */
const val DEFAULT_ROUTE_COLOR: Int = 0xFFB91C1C.toInt()

/** Un paradero dentro de una ruta: [order] es su posición en el recorrido. */
data class CircuitStop(
    val id: Int,
    val name: String,
    val address: String,
    val point: GeoPt,
    val order: Int,
    val minutesFromStart: Int?
) : Serializable

/** Ruta (en un sentido) con su trazado y sus paraderos en orden. */
data class CircuitRoute(
    val id: Int,
    val name: String,
    val transportType: String,
    val isCircular: Boolean,
    val lapMinutes: Int?,
    val frequencyMin: Int?,
    val price: Double?,
    val stops: List<CircuitStop>,
    val path: List<GeoPt>,
    /** Color de la línea en el mapa (ARGB). */
    val color: Int = DEFAULT_ROUTE_COLOR,
    /** Medio pasaje (universitario / escolar). */
    val halfPrice: Double? = null,
    /** Primera y última salida del día, "HH:mm". */
    val startTime: String? = null,
    val endTime: String? = null,
    val companyId: Int? = null,
    val description: String? = null,
    /** En una línea circular unida (Ida + Vuelta): posición del paradero donde está el punto de retorno. */
    val turnIndex: Int? = null
) : Serializable {
    /** "Línea 5 – Ida" -> "Línea 5" (la ida y la vuelta son la misma línea). */
    val lineName: String get() = name.substringBefore(" – ").trim()

    /** "Ida" / "Vuelta" / null. */
    val direction: String? get() = name.substringAfter(" – ", "").trim().ifEmpty { null }
}

/** Paraderos que se recorren durante el viaje, con la distancia acumulada sobre [TripPlan.ridePath]. */
data class RideStop(val stop: CircuitStop, val distanceAlongM: Double) : Serializable

/**
 * Un tramo de viaje en UNA combi: caminar al paradero, subir, bajar y caminar hasta [destination].
 * En un viaje con transbordo, el destino del primer tramo es el paradero donde se toma la segunda combi.
 */
data class TripPlan(
    val routeId: Int,
    val routeName: String,
    val transportType: String,
    val price: Double?,
    val frequencyMin: Int?,
    val origin: GeoPt,
    val destination: GeoPt,
    val boarding: CircuitStop,
    val alighting: CircuitStop,
    val walkToStopM: Double,
    val walkFromStopM: Double,
    val ridePath: List<GeoPt>,
    val rideStops: List<RideStop>,
    val rideDistanceM: Double,
    val stopsCount: Int,
    val walkMinutes: Int,
    val waitMinutes: Int,
    val rideMinutes: Int,
    val routeColor: Int = DEFAULT_ROUTE_COLOR
) : Serializable {
    val totalMinutes: Int get() = walkMinutes + waitMinutes + rideMinutes
}

/** Un viaje completo: una combi (directo) o dos combis (con transbordo). */
data class Journey(val legs: List<TripPlan>) : Serializable {
    init {
        require(legs.isNotEmpty())
    }

    val first: TripPlan get() = legs.first()
    val last: TripPlan get() = legs.last()
    val origin: GeoPt get() = first.origin
    val destination: GeoPt get() = last.destination
    val hasTransfer: Boolean get() = legs.size > 1

    /** "Línea Morada B – Ida + Línea 3 – Vuelta". */
    val name: String get() = legs.joinToString(" + ") { it.routeName }

    val totalMinutes: Int get() = legs.sumOf { it.totalMinutes }
    val walkMinutes: Int get() = legs.sumOf { it.walkMinutes }
    val rideMinutes: Int get() = legs.sumOf { it.rideMinutes }
    val waitMinutes: Int get() = legs.sumOf { it.waitMinutes }

    /** Metros a pie en total (incluye la caminata del transbordo). */
    val walkMeters: Double get() = first.walkToStopM + legs.sumOf { it.walkFromStopM }

    /** Pasaje total (null si alguna ruta no tiene precio). */
    val price: Double? get() = if (legs.any { it.price == null }) null else legs.sumOf { it.price ?: 0.0 }

    /** Metros que se camina en el transbordo (0 si es directo). */
    val transferWalkM: Double get() = if (hasTransfer) first.walkFromStopM else 0.0
}
