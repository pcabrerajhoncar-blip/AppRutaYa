package com.rutaya.app.domain

import com.rutaya.app.model.CircuitRoute
import com.rutaya.app.model.CircuitStop
import com.rutaya.app.model.GeoPt
import com.rutaya.app.model.Journey
import com.rutaya.app.model.RideStop
import com.rutaya.app.model.TripPlan
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Calcula qué combi (o qué dos combis, con transbordo) tomar, dónde subir y dónde bajar.
 * Todo se hace en el teléfono con las rutas guardadas, así que funciona sin internet.
 */
object TripPlanner {

    /** Caminata máxima por defecto (m). */
    const val MAX_WALK_M = 500.0

    /** Las calles no son línea recta: la caminata real es ~30 % mayor que la distancia en línea recta. */
    const val WALK_DETOUR = 1.3

    /** Caminar cansa más que ir sentado: se pesa 1,5 veces al elegir en qué paraderos subir y bajar. */
    private const val WALK_PENALTY = 1.5
    const val WALK_M_PER_MIN = 80.0
    private const val DEFAULT_RIDE_M_PER_MIN = 250.0
    const val DEFAULT_FREQUENCY_MIN = 10

    /** Distancia máxima (en línea recta) entre el paradero donde bajas y donde tomas la segunda combi. */
    const val MAX_TRANSFER_M = 300.0

    /** Cada tramo de un transbordo debe recorrer al menos esto en combi (si no, mejor caminar). */
    private const val MIN_LEG_RIDE_M = 500.0

    /** Bajarse y subir a otra combi es una molestia: equivale a estos minutos al comparar opciones. */
    private const val TRANSFER_PENALTY_MIN = 5.0

    /** Con ruta directa, un transbordo solo se ofrece si ahorra al menos estos minutos. */
    private const val TRANSFER_MIN_SAVING = 8

    /** Un transbordo no puede dar una vuelta enorme: recorrido en combi <= 2,5 x la distancia recta + 1,5 km. */
    private const val MAX_TRANSFER_DETOUR = 2.5
    private const val TRANSFER_DETOUR_EXTRA_M = 1500.0

    private const val MAX_TRANSFER_OPTIONS = 5
    private const val MAX_RESULTS = 10

    // ------------------------------------------------------------------ preparación de cada ruta

    /** Datos de una ruta listos para calcular: paraderos en orden y su posición sobre el trazado. */
    private class Prep(
        val route: CircuitRoute,
        val stops: List<CircuitStop>,
        val path: List<GeoPt>,
        val cum: DoubleArray,
        val loopLength: Double,
        val stopVertex: IntArray
    ) {
        val n: Int get() = stops.size
        val wait: Int get() = (route.frequencyMin ?: DEFAULT_FREQUENCY_MIN) / 2
    }

    private val cache = IdentityHashMap<CircuitRoute, Prep>()

    @Synchronized
    private fun prep(route: CircuitRoute): Prep? {
        cache[route]?.let { return it }
        val stops = route.stops.sortedBy { it.order }
        val path = route.path
        if (stops.size < 2 || path.size < 2) return null
        val cum = Geo.cumulative(path)
        val loop = cum.last() + if (route.isCircular) Geo.distance(path.last(), path.first()) else 0.0
        if (loop <= 0.0) return null
        // Cada paradero se ubica en el trazado DESPUÉS del anterior. Si la ruta pasa dos veces cerca del mismo
        // punto (ida y regreso por la misma calle), se elige la primera pasada.
        val vertex = IntArray(stops.size)
        var from = 0
        for (k in stops.indices) {
            var best = Double.MAX_VALUE
            for (i in from..path.lastIndex) best = minOf(best, Geo.distance(path[i], stops[k].point))
            var chosen = from
            for (i in from..path.lastIndex) {
                if (Geo.distance(path[i], stops[k].point) <= best + 15.0) { chosen = i; break }
            }
            vertex[k] = chosen
            from = chosen
        }
        if (cache.size > 400) cache.clear()
        return Prep(route, stops, path, cum, loop, vertex).also { cache[route] = it }
    }

    // ------------------------------------------------------------------ API pública

    /** Rutas con algún paradero a menos de [radiusM] (en línea recta) del punto. */
    fun routesNear(point: GeoPt, routes: List<CircuitRoute>, radiusM: Double): List<CircuitRoute> =
        routes.filter { r -> r.stops.any { Geo.distance(point, it.point) <= radiusM } }

    /**
     * Viajes posibles de [origin] a [destination], del más rápido al más lento: directos y, cuando conviene,
     * con un transbordo. [maxWalkM] es la caminata real máxima hasta/desde cada paradero.
     */
    fun plan(
        origin: GeoPt,
        destination: GeoPt,
        routes: List<CircuitRoute>,
        maxWalkM: Double = MAX_WALK_M
    ): List<Journey> {
        val preps = LineMerge.merge(routes).mapNotNull { prep(it) }
        val radius = maxWalkM / WALK_DETOUR
        val nearOrigin = preps.filter { p -> p.stops.any { Geo.distance(origin, it.point) <= radius } }
        val nearDest = preps.filter { p -> p.stops.any { Geo.distance(destination, it.point) <= radius } }
        if (nearOrigin.isEmpty() || nearDest.isEmpty()) return emptyList()

        val destSet = nearDest.toHashSet()
        val directs = nearOrigin.filter { it in destSet }
            .mapNotNull { bestDirect(origin, destination, it, maxWalkM) }
            .map { Journey(listOf(it)) }
        val bestDirectMin = directs.minOfOrNull { it.totalMinutes }

        // ---- transbordos
        val fromOrigin = HashMap<Prep, Reach>()
        val toDest = HashMap<Prep, Reach>()
        val transfers = ArrayList<Pair<Double, Journey>>()
        for (p1 in nearOrigin) {
            val r1 = fromOrigin.getOrPut(p1) { reachFromOrigin(origin, p1, maxWalkM) }
            if (r1.cost.none { it.isFinite() }) continue
            for (p2 in nearDest) {
                if (p1 === p2 || p1.route.lineName == p2.route.lineName) continue
                val r2 = toDest.getOrPut(p2) { reachToDestination(destination, p2, maxWalkM) }
                bestTransfer(origin, destination, p1, r1, p2, r2)?.let { transfers.add(it) }
            }
        }
        val straight = Geo.distance(origin, destination)
        val keptTransfers = transfers.sortedBy { it.first }.map { it.second }
            .filter { j -> j.legs.sumOf { it.rideDistanceM } <= straight * MAX_TRANSFER_DETOUR + TRANSFER_DETOUR_EXTRA_M }
            .filter { bestDirectMin == null || it.totalMinutes <= bestDirectMin - TRANSFER_MIN_SAVING }
            .take(MAX_TRANSFER_OPTIONS)

        // si llegar caminando directo es igual de rápido (o más), no tiene sentido proponer la combi
        // (solo en trayectos cortos: de ~12 min caminando o menos)
        val directWalkMin = straight * WALK_DETOUR / WALK_M_PER_MIN
        return (directs + keptTransfers)
            .filterNot { directWalkMin <= 12.0 && it.totalMinutes >= directWalkMin }
            .sortedBy { it.totalMinutes }
            .take(MAX_RESULTS)
    }

    // ------------------------------------------------------------------ viaje directo

    private fun bestDirect(origin: GeoPt, destination: GeoPt, p: Prep, maxWalkM: Double): TripPlan? {
        val n = p.n
        val walkTo = DoubleArray(n) { Geo.distance(origin, p.stops[it].point) }
        val walkFrom = DoubleArray(n) { Geo.distance(destination, p.stops[it].point) }
        var bestB = -1
        var bestA = -1
        var bestCost = Double.MAX_VALUE
        for (b in 0 until n) {
            // la distancia a pie real (con las vueltas de las calles) no debe pasar del máximo elegido
            if (walkTo[b] * WALK_DETOUR > maxWalkM) continue
            for (a in 0 until n) {
                if (a == b || walkFrom[a] * WALK_DETOUR > maxWalkM) continue
                val rideM = rideDistance(p, b, a) ?: continue
                // no vale la pena una ruta donde caminas más de lo que viajas en la combi
                if ((walkTo[b] + walkFrom[a]) * WALK_DETOUR > rideM) continue
                val walkMin = (walkTo[b] + walkFrom[a]) * WALK_DETOUR / WALK_M_PER_MIN
                val cost = walkMin * WALK_PENALTY + rideMinutes(p, rideM, b, a)
                if (cost < bestCost) {
                    bestCost = cost
                    bestB = b
                    bestA = a
                }
            }
        }
        if (bestB < 0) return null
        return makeLeg(p, bestB, bestA, origin, destination)
    }

    // ------------------------------------------------------------------ transbordo

    /** Para cada paradero k de una ruta: costo mínimo (minutos ponderados) y desde/hasta qué paradero. */
    private class Reach(val cost: DoubleArray, val via: IntArray)

    /** Costo de llegar en esta combi hasta cada paradero, saliendo del origen (caminata + espera + viaje). */
    private fun reachFromOrigin(origin: GeoPt, p: Prep, maxWalkM: Double): Reach {
        val cost = DoubleArray(p.n) { Double.POSITIVE_INFINITY }
        val via = IntArray(p.n) { -1 }
        for (b in 0 until p.n) {
            val w = Geo.distance(origin, p.stops[b].point) * WALK_DETOUR
            if (w > maxWalkM) continue
            val base = w / WALK_M_PER_MIN * WALK_PENALTY + p.wait
            for (k in 0 until p.n) {
                if (k == b) continue
                val rideM = rideDistance(p, b, k) ?: continue
                if (rideM < MIN_LEG_RIDE_M) continue
                val c = base + rideMinutes(p, rideM, b, k)
                if (c < cost[k]) { cost[k] = c; via[k] = b }
            }
        }
        return Reach(cost, via)
    }

    /** Costo de ir desde cada paradero de esta combi hasta el destino (viaje + caminata final). */
    private fun reachToDestination(destination: GeoPt, p: Prep, maxWalkM: Double): Reach {
        val cost = DoubleArray(p.n) { Double.POSITIVE_INFINITY }
        val via = IntArray(p.n) { -1 }
        for (a in 0 until p.n) {
            val w = Geo.distance(destination, p.stops[a].point) * WALK_DETOUR
            if (w > maxWalkM) continue
            val base = w / WALK_M_PER_MIN * WALK_PENALTY
            for (k in 0 until p.n) {
                if (k == a) continue
                val rideM = rideDistance(p, k, a) ?: continue
                if (rideM < MIN_LEG_RIDE_M) continue
                val c = base + rideMinutes(p, rideM, k, a)
                if (c < cost[k]) { cost[k] = c; via[k] = a }
            }
        }
        return Reach(cost, via)
    }

    private fun bestTransfer(
        origin: GeoPt, destination: GeoPt, p1: Prep, r1: Reach, p2: Prep, r2: Reach
    ): Pair<Double, Journey>? {
        var bestI = -1
        var bestJ = -1
        var bestCost = Double.MAX_VALUE
        for (i in 0 until p1.n) {
            if (!r1.cost[i].isFinite()) continue
            val si = p1.stops[i].point
            for (j in 0 until p2.n) {
                if (!r2.cost[j].isFinite()) continue
                val d = Geo.distance(si, p2.stops[j].point)
                if (d > MAX_TRANSFER_M) continue
                val c = r1.cost[i] + d * WALK_DETOUR / WALK_M_PER_MIN * WALK_PENALTY + p2.wait + r2.cost[j] +
                    TRANSFER_PENALTY_MIN
                if (c < bestCost) { bestCost = c; bestI = i; bestJ = j }
            }
        }
        if (bestI < 0) return null
        val transferPoint = p2.stops[bestJ].point
        val leg1 = makeLeg(p1, r1.via[bestI], bestI, origin, transferPoint)
        val leg2 = makeLeg(p2, bestJ, r2.via[bestJ], transferPoint, destination)
        return bestCost to Journey(listOf(leg1, leg2))
    }

    // ------------------------------------------------------------------ armar un tramo

    private fun makeLeg(p: Prep, b: Int, a: Int, legOrigin: GeoPt, legDestination: GeoPt): TripPlan {
        val route = p.route
        val n = p.n
        val rideM = rideDistance(p, b, a) ?: 0.0
        val ridePath = buildRidePath(p, b, a)
        val rideCum = Geo.cumulative(ridePath)
        val count = if (route.isCircular) (a - b + n) % n else a - b
        val rideStops = ArrayList<RideStop>()
        for (k in 0..count) {
            val stop = p.stops[(b + k) % n]
            val along = when (k) {
                0 -> 0.0
                count -> rideCum.last()
                else -> rideCum[Geo.nearestIndex(ridePath, stop.point)]
            }
            rideStops.add(RideStop(stop, along))
        }
        val walkTo = Geo.distance(legOrigin, p.stops[b].point)
        val walkFrom = Geo.distance(p.stops[a].point, legDestination)
        return TripPlan(
            routeId = route.id,
            routeName = route.name,
            transportType = route.transportType,
            price = route.price,
            frequencyMin = route.frequencyMin,
            origin = legOrigin,
            destination = legDestination,
            boarding = p.stops[b],
            alighting = p.stops[a],
            walkToStopM = walkTo,
            walkFromStopM = walkFrom,
            ridePath = ridePath,
            rideStops = rideStops,
            rideDistanceM = rideCum.last(),
            stopsCount = count,
            walkMinutes = ceil((walkTo + walkFrom) * WALK_DETOUR / WALK_M_PER_MIN).toInt(),
            waitMinutes = p.wait,
            rideMinutes = rideMinutes(p, rideM, b, a).roundToInt().coerceAtLeast(1),
            routeColor = route.color
        )
    }

    /** Metros recorridos en la combi del paradero [b] al [a]; null si la ruta no va en ese sentido. */
    private fun rideDistance(p: Prep, b: Int, a: Int): Double? {
        val direct = p.cum[p.stopVertex[a]] - p.cum[p.stopVertex[b]]
        return when {
            a > b -> max(direct, 0.0)
            p.route.isCircular -> direct + p.loopLength
            else -> null
        }
    }

    private fun rideMinutes(p: Prep, rideM: Double, b: Int, a: Int): Double {
        val lap = p.route.lapMinutes
        if (lap != null && lap > 0) return rideM / p.loopLength * lap
        val mb = p.stops[b].minutesFromStart
        val ma = p.stops[a].minutesFromStart
        if (mb != null && ma != null && ma > mb) return (ma - mb).toDouble()
        return rideM / DEFAULT_RIDE_M_PER_MIN
    }

    private fun buildRidePath(p: Prep, b: Int, a: Int): List<GeoPt> {
        val ib = p.stopVertex[b]
        val ia = p.stopVertex[a]
        val path = p.path
        val result = ArrayList<GeoPt>()
        result.add(p.stops[b].point)
        if (a > b) {
            for (i in ib..ia) result.add(path[i])
        } else if (p.route.isCircular) {
            for (i in ib until path.size) result.add(path[i])
            for (i in 0..ia) result.add(path[i])
        }
        result.add(p.stops[a].point)
        return result
    }
}
