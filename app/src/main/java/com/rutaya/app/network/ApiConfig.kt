package com.rutaya.app.network

/**
 * Dirección del servidor RutaYa.
 * - Probando en tu red (celular y PC en el mismo Wi-Fi): la IP de tu PC con el puerto 8080.
 * - Cuando la API esté en la nube: cambia SOLO esta línea por "https://tu-servicio.onrender.com".
 */
object ApiConfig {
    const val SERVER = "https://rutayaservice.onrender.com"
    const val API = "$SERVER/api/"

    /**
     * Clave GRATUITA de CARTO para el mapa estilo Voyager (pídela en https://carto.com/basemaps/apikey,
     * llega a tu correo en un minuto). Pégala entre las comillas. Si la dejas vacía, la app usa el mapa
     * estándar de OpenStreetMap.
     */
    const val CARTO_KEY = "cb1_5jke_1_206b09d058cd05a71b002ab7"
}
