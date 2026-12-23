package com.motorota.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import com.motorota.data.Corridor
import com.motorota.data.Hazard
import com.motorota.data.HazardType
import com.motorota.data.KnownRisk
import com.motorota.data.Radar
import com.motorota.routing.GeoPoint
import com.motorota.routing.Mode
import com.motorota.routing.RiskArea
import com.motorota.routing.RouteResult
import com.motorota.routing.Waypoint
import com.motorota.routing.between
import com.motorota.routing.smoothForDrawing
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.cos
import kotlin.math.sin

/** Camadas desenhadas sobre o mapa: rotas, áreas de risco, radares e paradas. */
object MapLayers {
    const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

    private const val SRC_ROUTES = "mr-routes"
    private const val SRC_RISKS = "mr-risks"
    private const val SRC_KNOWN = "mr-known"
    private const val SRC_CORRIDORS = "mr-corridors"
    private const val SRC_WPS = "mr-wps"
    private const val SRC_RADARS = "mr-radars"
    private const val SRC_HAZARDS = "mr-hazards"
    private const val SRC_POIS = "mr-pois"
    private const val SRC_TURN = "mr-turn"
    private const val SRC_SAT = "mr-sat"
    private const val SRC_AREAS = "mr-areas"
    private const val SRC_FLOW = "mr-flow"
    private val BUILDING_UFS = listOf(33, 35, 31, 41)
    private const val BUILDINGS_URL = "https://github.com/invictusbr1/MotoRota/releases/download/mapa"
    private const val SRC_JAMS = "mr-jams"

    /**
     * Uma cor para cada assunto, sem repetir: ROXO = risco de assalto; amarelo/laranja/vermelho = trânsito;
     * AZUL = rota. Antes a rodovia perigosa era pintada de vermelho e parecia engarrafamento.
     */
    const val RISK_DAY = "#A21CAF"
    const val RISK_NIGHT = "#E05CF0"
    private const val LAYER_SAT = "mr-sat-layer"
    // Esri World Imagery: foto aérea de alta resolução (dá para ver rua, carro e telhado nas cidades)
    private const val SAT_URL = "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"

    /** Liga/desliga a imagem de satélite mantendo as vias legíveis por cima. */
    fun setSatellite(style: Style, on: Boolean) {
        if (on) {
            poiText(style, "#FFFFFF", "#1B1B1B")
            (BUILDING_UFS.map { "mr-predios-$it" } + "building").forEach { style.getLayer(it)?.setProperties(PropertyFactory.visibility(Property.NONE)) } // a foto já mostra
        }
        else for (uf in BUILDING_UFS) style.getLayer("mr-predios-$uf")?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
        style.getLayer(LAYER_SAT)?.setProperties(
            PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE)
        )
        for (layer in style.layers) {
            val id = layer.id
            if (id.startsWith("mr-") && id != LAYER_ROAD_LABEL) continue
            if (layer is LineLayer && (id.startsWith("road_") || id.startsWith("bridge_") || id.startsWith("tunnel_"))) {
                if (!on) {
                    layer.setProperties(PropertyFactory.lineOpacity(1f))
                    continue
                }
                // no satélite: ruas em amarelo-claro (rodovia mais forte), com contorno escuro para destacar da foto
                val casing = id.endsWith("_casing")
                val (color, alpha) = when {
                    casing -> "#3A2E05" to 0.55f
                    id.contains("motorway") || id.contains("trunk_primary") -> "#FFC93C" to 0.92f
                    id.contains("secondary_tertiary") -> "#FFDD7A" to 0.85f
                    else -> "#FFF0B8" to 0.72f
                }
                layer.setProperties(PropertyFactory.lineColor(color), PropertyFactory.lineOpacity(alpha))
                // na foto a linha é só um guia no meio da rua: larga, taparia o asfalto
                roadWidth(id, casing, near = 0.4f)?.let { layer.setProperties(PropertyFactory.lineWidth(it)) }
            } else if (layer is SymbolLayer && !id.startsWith("poi") && !id.contains("shield")) {
                if (on) layer.setProperties(
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textHaloColor("#1B1B1B"),
                    PropertyFactory.textHaloWidth(1.8f),
                )
            }
        }
    }

    private const val LAYER_ROAD_LABEL = "mr-road-label"

    /**
     * Rodovias e avenidas principais sempre com o código e o nome juntos: "BR-040 · Rodovia Washington Luiz".
     * Substitui a plaquinha e o nome separados do estilo original.
     */
    private fun addRoadLabels(style: Style) {
        if (style.getLayer(LAYER_ROAD_LABEL) != null) return
        val src = style.sources.firstOrNull { it.id == "openmaptiles" }?.id ?: return
        style.layers.filter { it.id.startsWith("highway-shield") || it.id == "highway-name-major" }
            .forEach { it.setProperties(PropertyFactory.visibility(Property.NONE)) }
        val ref = Expression.get("ref")
        val name = Expression.get("name")
        val hasRef = Expression.all(Expression.has("ref"), Expression.neq(ref, Expression.literal("")))
        val hasName = Expression.all(Expression.has("name"), Expression.neq(name, Expression.literal("")))
        val text = Expression.switchCase(
            Expression.all(hasRef, hasName, Expression.neq(ref, name)), Expression.concat(ref, Expression.literal(" · "), name),
            hasRef, ref,
            name,
        )
        val layer = SymbolLayer(LAYER_ROAD_LABEL, src).withProperties(
            PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            PropertyFactory.textField(text),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(Expression.interpolate(Expression.linear(), Expression.zoom(),
                Expression.stop(8, 10f), Expression.stop(14, 13f), Expression.stop(17, 14.5f))),
            PropertyFactory.textColor("#3A2A00"),
            PropertyFactory.textHaloColor("#FFFFFF"),
            PropertyFactory.textHaloWidth(1.8f),
            PropertyFactory.textMaxAngle(35f),
            PropertyFactory.symbolSpacing(320f),
            PropertyFactory.textLetterSpacing(0.02f),
        )
        layer.sourceLayer = "transportation_name"
        layer.setFilter(Expression.match(Expression.get("class"), Expression.literal(false),
            Expression.stop("motorway", true), Expression.stop("trunk", true), Expression.stop("primary", true),
            Expression.stop("secondary", true), Expression.stop("tertiary", true)))
        layer.minZoom = 7f
        // por CIMA da linha azul da rota (antes o nome da rodovia ficava escondido embaixo dela),
        // mas abaixo de radares, alertas e pontos da rota
        when {
            style.getLayer("mr-route-arrows") != null -> style.addLayerAbove(layer, "mr-route-arrows")
            else -> {
                val firstOurs = style.layers.firstOrNull { it.id.startsWith("mr-") && it.id != LAYER_SAT }?.id
                if (firstOurs != null) style.addLayerBelow(layer, firstOurs) else style.addLayer(layer)
            }
        }
    }

    private val HIDE = listOf(
        "natural_earth", "landuse_", "landcover_", "park_outline", "aeroway", "rail", "hatching",
        "road_area_pattern", "path_pedestrian", "one_way_arrow", "building", "poi", "airport",
        "label_other", "highway-name-path", "waterway_tunnel", "waterway_other", "boundary_disputed",
        "road_shield_us", "highway-shield-us",
    )

    private class MapPalette(
        val bg: String, val water: String, val park: String,
        val minor: String, val minorCase: String,
        val secondary: String, val secondaryCase: String,
        val primary: String, val primaryCase: String,
        val motorway: String, val motorwayCase: String,
        val text: String, val halo: String, val building: String, val buildingLine: String,
    )

    private val DAY = MapPalette(
        // ruas azuladas sobre fundo quase branco (como nos mapas que todo mundo conhece): quanto mais importante, mais escura
        bg = "#F6F7F9", water = "#90CCF0", park = "#D3EBD3",
        minor = "#C0CCDA", minorCase = "#A9B7C8",
        secondary = "#AFBFD2", secondaryCase = "#95A8BF",
        primary = "#A3B6CD", primaryCase = "#869CB8",
        motorway = "#8BA3C1", motorwayCase = "#6C88AB",
        text = "#4A5056", halo = "#FFFFFF", building = "#E1E5EC", buildingLine = "#C6CDD9",
    )
    private val NIGHT = MapPalette(
        bg = "#171C23", water = "#17466B", park = "#1D3328",
        minor = "#4A5768", minorCase = "#0E1217",
        secondary = "#566578", secondaryCase = "#0E1217",
        primary = "#7A6A45", primaryCase = "#0E1217",
        motorway = "#9A7F43", motorwayCase = "#0E1217",
        text = "#C4CDD9", halo = "#12161C", building = "#1D242D", buildingLine = "#28313C",
    )

    /**
     * Largura de VERDADE: de perto a rua ocupa os metros que tem na vida real (dobra a cada nível de zoom), então a avenida
     * se destaca da travessa. No estilo original a largura quase não crescia e tudo virava risco fino.
     */
    private fun roadWidth(id: String, casing: Boolean, near: Float = 1f): Expression? {
        val (m, z8, z14) = when {
            id.contains("motorway_link") || id.contains("_link") -> Triple(6.5f, 0f, 2f)
            id.contains("motorway") -> Triple(14f, 1.6f, 4.4f)
            id.contains("trunk_primary") -> Triple(14f, 1.1f, 4f)
            id.contains("secondary_tertiary") -> Triple(12.5f, 0.6f, 3.3f)
            id.contains("minor") || id.contains("street") -> Triple(8f, 0f, 1.9f)
            id.contains("service_track") -> Triple(4.5f, 0f, 0.7f)
            else -> return null
        }
        val edge = if (casing) 1f else 0f
        // 72160 = metros por dp no zoom 0, na latitude do Sudeste
        return Expression.interpolate(Expression.exponential(2f), Expression.zoom(),
            Expression.stop(8, z8 + edge * 0.8f), Expression.stop(12, z8 + (z14 - z8) * 0.35f + edge),
            Expression.stop(14, z14 + edge * 1.4f), Expression.stop(20, m * 14.53f * near + edge * 3f))
    }

    const val ROUTE_BLUE = "#1A73E8"
    private const val ROUTE_BLUE_NIGHT = "#4C8DF6"

    /** Deixa o mapa limpo, só com as estradas e referências essenciais em destaque. */
    fun applyTheme(style: Style, night: Boolean) {
        addRoadLabels(style)
        val t = if (night) NIGHT else DAY
        poiText(style, if (night) "#DCE4EE" else POI_DAY, t.halo)
        for (layer in style.layers) {
            val id = layer.id
            if (id.startsWith("mr-")) continue
            // o estilo original prefere o nome em inglês ("Meriti River")
            if (layer is SymbolLayer && (id.startsWith("label") || id.startsWith("water"))) layer.setProperties(
                PropertyFactory.textField(Expression.coalesce(Expression.get("name:pt"), Expression.get("name"))),
            )
            if (id == "building" && layer is FillLayer) {
                // quarteirões e prédios bem de leve: de perto o mapa deixa de ser um cinza vazio
                layer.setProperties(
                    PropertyFactory.visibility(Property.VISIBLE),
                    PropertyFactory.fillColor(t.building), PropertyFactory.fillOutlineColor(t.buildingLine),
                    PropertyFactory.fillOpacity(1f),
                )
                layer.minZoom = 15f
                layer.maxZoom = 24f
                continue
            }
            if (id == "landcover_wood" || id == "landcover_grass") {
                // a mata: verde fechado e calmo, sem contorno
                layer.setProperties(PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.fillColor(t.park), PropertyFactory.fillOpacity(0.8f))
                continue
            }
            if (HIDE.any { id.contains(it) }) {
                layer.setProperties(PropertyFactory.visibility(Property.NONE))
                continue
            }
            when (layer) {
                is BackgroundLayer ->
                    layer.setProperties(PropertyFactory.backgroundColor(t.bg))
                is FillLayer -> when (id) {
                    "water" -> layer.setProperties(PropertyFactory.fillColor(t.water))
                    // o estilo original traz uma borda verde-limão em volta de cada parque: some junto
                    "park" -> layer.setProperties(PropertyFactory.fillColor(t.park), PropertyFactory.fillOutlineColor(t.park), PropertyFactory.fillOpacity(0.7f))
                }
                is LineLayer -> {
                    val casing = id.endsWith("_casing")
                    val c = when {
                        id.contains("waterway") -> t.water
                        id.contains("boundary") -> if (night) "#3E4752" else "#B5BCC4"
                        id.contains("motorway") -> if (casing) t.motorwayCase else t.motorway
                        id.contains("trunk_primary") -> if (casing) t.primaryCase else t.primary
                        id.contains("secondary_tertiary") -> if (casing) t.secondaryCase else t.secondary
                        else -> if (casing) t.minorCase else t.minor
                    }
                    layer.setProperties(PropertyFactory.lineColor(c))
                    roadWidth(id, casing)?.let {
                        layer.setProperties(PropertyFactory.lineWidth(it), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                            PropertyFactory.lineCap(if (casing) Property.LINE_CAP_BUTT else Property.LINE_CAP_ROUND))
                    }
                }
                is SymbolLayer -> if (id.startsWith("poi")) {
                    // estabelecimentos (posto, restaurante, farmácia...): aparecem de perto, sem poluir
                    layer.setProperties(
                        PropertyFactory.textColor(if (night) "#C9D3E0" else "#3D4650"),
                        PropertyFactory.textHaloColor(t.halo),
                        PropertyFactory.textHaloWidth(1.4f),
                        PropertyFactory.textSize(11.5f),
                    )
                    layer.minZoom = 14.5f
                } else if (!id.contains("shield")) layer.setProperties(
                    PropertyFactory.textColor(if (id.startsWith("water")) (if (night) "#8CC4EC" else "#1F5F8C") else t.text),
                    PropertyFactory.textHaloColor(t.halo),
                    PropertyFactory.textHaloWidth(1.6f),
                )
            }
        }
        style.getLayer("mr-route-main")?.setProperties(
            PropertyFactory.lineColor(if (night) ROUTE_BLUE_NIGHT else ROUTE_BLUE)
        )
        style.getLayer("mr-route-casing")?.setProperties(
            PropertyFactory.lineColor(if (night) "#0B3574" else "#0D47A1")
        )
        style.getLayer("mr-route-alt")?.setProperties(
            PropertyFactory.lineColor(if (night) "#636E7B" else "#8E96A0")
        )
        style.getLayer(LAYER_ROAD_LABEL)?.setProperties(
            PropertyFactory.textColor(if (night) "#F3D58A" else "#FFFFFF"),
            PropertyFactory.textHaloColor(if (night) "#12161C" else "#52657E"),
            PropertyFactory.textHaloWidth(2f),
        )
        style.getLayer("highway-name-minor")?.setProperties(
            PropertyFactory.textColor(if (night) t.text else "#FFFFFF"),
            PropertyFactory.textHaloColor(if (night) t.halo else "#64788F"),
            PropertyFactory.textHaloWidth(1.8f),
            PropertyFactory.textSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(14, 11f), Expression.stop(17, 13.5f))),
        )
        for (uf in BUILDING_UFS) style.getLayer("mr-predios-$uf")?.setProperties(
            PropertyFactory.fillColor(t.building), PropertyFactory.fillOutlineColor(t.buildingLine),
        )
        val risk = if (night) RISK_NIGHT else RISK_DAY
        for (l in listOf("mr-area-fill", "mr-known-fill", "mr-risk-fill")) style.getLayer(l)?.setProperties(PropertyFactory.fillColor(risk))
        for (l in listOf("mr-area-line", "mr-known-line", "mr-corridor", "mr-risk-line")) style.getLayer(l)?.setProperties(PropertyFactory.lineColor(risk))
        style.getLayer("mr-known-label")?.setProperties(
            PropertyFactory.textColor(if (night) "#F3B4FA" else "#701A75"),
            PropertyFactory.textHaloColor(if (night) "#12161C" else "#FFFFFF")
        )
    }

    private fun arrowBitmap(): Bitmap {
        val size = 48
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val path = Path().apply {
            moveTo(14f, 10f); lineTo(34f, 24f); lineTo(14f, 38f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 7f
            color = android.graphics.Color.WHITE
        }
        c.drawPath(path, paint)
        return bmp
    }

    fun setup(style: Style) {
        style.addSource(GeoJsonSource(SRC_AREAS))
        style.addSource(GeoJsonSource(SRC_RISKS))
        style.addSource(GeoJsonSource(SRC_KNOWN))
        style.addSource(GeoJsonSource(SRC_CORRIDORS))
        style.addSource(GeoJsonSource(SRC_ROUTES))
        style.addSource(GeoJsonSource(SRC_WPS))
        style.addSource(GeoJsonSource(SRC_RADARS))
        style.addSource(GeoJsonSource(SRC_HAZARDS))
        style.addSource(GeoJsonSource(SRC_POIS))

        // a rota vai por CIMA de viadutos e pontes (bridge_*), senão some em cima do viaduto;
        // e abaixo dos nomes das ruas
        val layers = style.layers
        val lastBridge = layers.indexOfLast { it.id.startsWith("bridge") || it.id.contains("_bridge") }
        val labelAnchor = layers.withIndex()
            .firstOrNull { (i, l) -> i > lastBridge && l is SymbolLayer && !l.id.startsWith("mr-") }?.value?.id
        fun below(layer: Layer) {
            if (labelAnchor != null) style.addLayerBelow(layer, labelAnchor) else style.addLayer(layer)
        }

        // a Esri devolve uma imagem CINZA ("sem dados") quando não tem foto naquele zoom (comum acima
        // de 17 fora do centro das cidades). Pedindo no máximo zoom 17, o MapLibre amplia essa foto
        // em vez de mostrar cinza.
        val satTiles = TileSet("2.1.0", SAT_URL).apply {
            maxZoom = 17f
            attribution = "Imagens © Esri, Maxar, Earthstar Geographics"
        }
        style.addSource(RasterSource(SRC_SAT, satTiles, 256))
        val satLayer = RasterLayer(LAYER_SAT, SRC_SAT).withProperties(
            PropertyFactory.visibility(Property.NONE),
        )
        val firstRoad = style.layers.firstOrNull {
            it is LineLayer && (it.id.startsWith("tunnel_") || it.id.startsWith("road_"))
        }?.id
        fun underRoads(l: Layer) { if (firstRoad != null) style.addLayerBelow(l, firstRoad) else below(l) }
        underRoads(satLayer)

        // Casas e prédios: o mapa gratuito quase não tem fora das capitais. Recorte da base aberta Overture (predios.yml), por estado
        for (uf in BUILDING_UFS) {
            style.addSource(VectorSource("mr-predios-$uf", "pmtiles://$BUILDINGS_URL/p$uf.pmtiles"))
            underRoads(FillLayer("mr-predios-$uf", "mr-predios-$uf").apply { sourceLayer = "building"; minZoom = 15.2f })
        }

        // Áreas perigosas (assalto + morte violenta): mancha roxa por BAIXO das ruas, mais forte quanto pior.
        // São 4 contornos um dentro do outro: a transparência se soma.
        underRoads(
            FillLayer("mr-area-fill", SRC_AREAS).withProperties(
                PropertyFactory.fillColor(RISK_DAY),
                PropertyFactory.fillAntialias(false),
                PropertyFactory.fillOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(),
                    Expression.stop(8, 0.14f), Expression.stop(12, 0.105f), Expression.stop(15, 0.06f), Expression.stop(17, 0.036f))),
            )
        )
        underRoads(
            LineLayer("mr-area-line", SRC_AREAS).withProperties(
                PropertyFactory.lineColor(RISK_DAY),
                PropertyFactory.lineWidth(1.1f),
                PropertyFactory.lineOpacity(0.5f),
            ).apply { minZoom = 10f }
        )

        // Trânsito ao vivo (TomTom): só pinta a rua onde está lento. Livre não pinta nada (o verde virava poluição)
        // e não usa amarelo, que é a cor das rodovias do mapa. traffic_level = velocidade agora / velocidade livre.
        if (com.motorota.data.Traffic.enabled) {
            style.addSource(VectorSource(SRC_FLOW, TileSet("2.1.0",
                "https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.pbf?key=${com.motorota.data.Keys.tomtom}",
            ).apply { minZoom = 6f; maxZoom = 16f }))
            below(flowLayer())
        }

        // Áreas bloqueadas pelo usuário
        below(
            FillLayer("mr-risk-fill", SRC_RISKS).withProperties(
                PropertyFactory.fillColor(RISK_DAY),
                PropertyFactory.fillOpacity(0.30f),
            )
        )
        below(
            LineLayer("mr-risk-line", SRC_RISKS).withProperties(
                PropertyFactory.lineColor(RISK_DAY),
                PropertyFactory.lineWidth(3f),
            )
        )

        // Corredores de atenção: realce discreto sob a rodovia (sem poluir o mapa)
        below(
            LineLayer("mr-corridor", SRC_CORRIDORS).withProperties(
                PropertyFactory.lineColor(RISK_DAY),
                PropertyFactory.lineOpacity(0.35f),
                PropertyFactory.lineWidth(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(9, 2f), Expression.stop(13, 6f), Expression.stop(16, 12f)
                    )
                ),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            ).apply { minZoom = 9.5f }
        )

        // Favelas: contorno real, cheio (sob as ruas, para não sujar o trânsito) e bem marcado; nome só de perto
        underRoads(
            FillLayer("mr-known-fill", SRC_KNOWN).withProperties(
                PropertyFactory.fillColor(RISK_DAY),
                PropertyFactory.fillOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(14, 0.42f), Expression.stop(17, 0.24f))),
            ).apply { minZoom = 10f }
        )
        below(
            LineLayer("mr-known-line", SRC_KNOWN).withProperties(
                PropertyFactory.lineColor(RISK_DAY),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11, 0.8f), Expression.stop(15, 2.2f))),
                PropertyFactory.lineOpacity(0.9f),
            ).apply { minZoom = 10.5f }
        )
        style.addLayer(
            SymbolLayer("mr-known-label", SRC_KNOWN).withProperties(
                PropertyFactory.textField(Expression.get("nome")),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textSize(11f),
                PropertyFactory.textColor("#701A75"),
                PropertyFactory.textMaxWidth(8f),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(1.5f),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                PropertyFactory.textAllowOverlap(false),
            ).withFilter(Expression.eq(Expression.geometryType(), Expression.literal("Point")))
                .apply { minZoom = 13.5f }
        )

        // Rotas (alternativas em cinza + selecionada em azul com setas de sentido)
        style.addImage("mr-arrow", arrowBitmap())
        val selected = Expression.eq(Expression.get("sel"), Expression.literal(true))
        below(
            LineLayer("mr-route-alt", SRC_ROUTES).withProperties(
                PropertyFactory.lineColor("#8E96A0"),
                PropertyFactory.lineWidth(zoomWidth(3f, 6f, 13f)),
                PropertyFactory.lineOpacity(0.82f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).withFilter(Expression.not(selected))
        )
        below(
            LineLayer("mr-route-casing", SRC_ROUTES).withProperties(
                PropertyFactory.lineColor("#0D47A1"),
                PropertyFactory.lineWidth(zoomWidth(5.5f, 12.5f, 28f)),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).withFilter(selected)
        )
        below(
            LineLayer("mr-route-main", SRC_ROUTES).withProperties(
                PropertyFactory.lineColor(ROUTE_BLUE),
                PropertyFactory.lineWidth(zoomWidth(3.5f, 9.5f, 22f)),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).withFilter(selected)
        )
        // trecho lento: a PRÓPRIA linha da rota muda de cor (mesmo desenho e largura, sem uma linha ao lado da outra)
        style.addSource(GeoJsonSource(SRC_JAMS))
        below(
            LineLayer("mr-route-jam", SRC_JAMS).withProperties(
                PropertyFactory.lineColor(Expression.get("cor")),
                PropertyFactory.lineWidth(zoomWidth(3.5f, 9.5f, 22f)),
                PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        )
        below(
            SymbolLayer("mr-route-arrows", SRC_ROUTES).withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(95f),
                PropertyFactory.iconImage("mr-arrow"),
                PropertyFactory.iconSize(0.62f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            ).withFilter(selected).apply { minZoom = 11.5f }
        )

        // Seta grande da manobra, pintada em cima da pista certa (só perto dela)
        style.addSource(GeoJsonSource(SRC_TURN))
        style.addImage("mr-turn-head", turnHeadBitmap())
        below(
            LineLayer("mr-turn-casing", SRC_TURN).withProperties(
                PropertyFactory.lineColor("#0B1220"),
                PropertyFactory.lineWidth(zoomWidth(4f, 12f, 30f)),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        )
        below(
            LineLayer("mr-turn-line", SRC_TURN).withProperties(
                PropertyFactory.lineColor("#FFFFFF"),
                PropertyFactory.lineWidth(zoomWidth(2.5f, 8f, 21f)),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        )
        below(
            SymbolLayer("mr-turn-tip", SRC_TURN).withProperties(
                PropertyFactory.iconImage("mr-turn-head"),
                PropertyFactory.iconRotate(Expression.get("b")),
                PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(),
                    Expression.stop(14, 0.45f), Expression.stop(18, 1f))),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            ).withFilter(Expression.has("b"))
        )

        addPoiLayers(style)

        // Radares: só aparecem em zoom urbano/rodoviário próximo para manter o mapa limpo
        style.addLayer(
            CircleLayer("mr-radar", SRC_RADARS).withProperties(
                PropertyFactory.circleRadius(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(13, 4.5f), Expression.stop(16, 10.5f)
                    )
                ),
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circleStrokeColor("#E53935"),
                PropertyFactory.circleStrokeWidth(2.6f),
            ).apply { minZoom = 13.2f }
        )
        style.addLayer(
            SymbolLayer("mr-radar-label", SRC_RADARS).withProperties(
                PropertyFactory.textField(Expression.get("lim")),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textSize(10.5f),
                PropertyFactory.textColor("#111111"),
                PropertyFactory.textAllowOverlap(false),
            ).apply { minZoom = 14.2f }
        )

        // Alertas marcados pelo piloto
        style.addLayer(
            CircleLayer("mr-hazard", SRC_HAZARDS).withProperties(
                PropertyFactory.circleRadius(9.5f),
                PropertyFactory.circleColor(Expression.get("color")),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(2f),
            )
        )
        style.addLayer(
            SymbolLayer("mr-hazard-label", SRC_HAZARDS).withProperties(
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textSize(11.5f),
                PropertyFactory.textOffset(arrayOf(0f, 1.5f)),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textHaloColor("#101214"),
                PropertyFactory.textHaloWidth(1.8f),
                PropertyFactory.textAllowOverlap(false),
            ).apply { minZoom = 11.5f }
        )

        // Pontos do roteiro (Partida, Paradas, Destino)
        style.addLayer(
            CircleLayer("mr-wp", SRC_WPS).withProperties(
                PropertyFactory.circleRadius(8.5f),
                PropertyFactory.circleColor(Expression.get("color")),
                PropertyFactory.circleStrokeColor("#1F242B"),
                PropertyFactory.circleStrokeWidth(2.8f),
            )
        )
        style.addLayer(
            SymbolLayer("mr-wp-label", SRC_WPS).withProperties(
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textSize(12.5f),
                PropertyFactory.textOffset(arrayOf(0f, 1.4f)),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textHaloColor("#101214"),
                PropertyFactory.textHaloWidth(2f),
                PropertyFactory.textAllowOverlap(true),
            )
        )
    }

    /** Espessura que acompanha o zoom: fina de longe (dá para ver as curvas), grossa de perto. */
    private fun zoomWidth(z10: Float, z14: Float, z18: Float) = Expression.interpolate(
        Expression.exponential(1.5f), Expression.zoom(),
        Expression.stop(10, z10), Expression.stop(14, z14), Expression.stop(18, z18),
    )

    fun updateRoutes(style: Style, routes: Map<Mode, RouteResult>, selected: Mode, navigating: Boolean) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_ROUTES) ?: return
        val feats = routes.values
            .filter { !navigating || it.mode == selected }
            .sortedBy { it.mode == selected }
            .map { r ->
                Feature.fromGeometry(LineString.fromLngLats(smoothForDrawing(r.points).map { Point.fromLngLat(it.lon, it.lat) })).apply {
                    addStringProperty("color", r.mode.colorHex)
                    addBooleanProperty("sel", r.mode == selected)
                }
            }
        src.setGeoJson(FeatureCollection.fromFeatures(feats))
    }

    /** Em navegação: desenha apenas o trecho restante a partir da posição projetada da moto. */
    fun updateRemaining(style: Style, route: RouteResult, fromIndex: Int, start: GeoPoint) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_ROUTES) ?: return
        val rest = route.points.subList((fromIndex + 1).coerceAtMost(route.points.size), route.points.size)
        if (rest.isEmpty()) return
        // shortcut: arredonda só os próximos 2.000 pontos (dezenas de km, o que aparece no zoom de navegação);
        // o resto vai cru para não pesar a cada segundo de GPS. Subir se a linha distante parecer quebrada.
        val near = smoothForDrawing(listOf(start) + rest.take(2000)) + rest.drop(2000)
        val f = Feature.fromGeometry(LineString.fromLngLats(near.map { Point.fromLngLat(it.lon, it.lat) }))
            .apply { addBooleanProperty("sel", true) }
        src.setGeoJson(FeatureCollection.fromFeatures(listOf(f)))
    }

    /** Pinta os trechos lentos da rota que ainda estão à frente da moto ([alongM]). */
    fun updateJams(style: Style, route: RouteResult?, jams: List<com.motorota.routing.JamSegment>, alongM: Double) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_JAMS) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(jams.mapNotNull { j ->
            val line = route?.takeIf { j.toM > alongM + 5 }?.let { smoothForDrawing(it.between(maxOf(j.fromM, alongM), j.toM)) }
            if (line == null || line.size < 2) return@mapNotNull null
            Feature.fromGeometry(LineString.fromLngLats(line.map { Point.fromLngLat(it.lon, it.lat) }))
                .apply { addStringProperty("cor", when (j.level) { 1 -> "#F97316"; 2 -> "#E11D1D"; else -> "#991B1B" }) }
        }))
    }

    /** Seta da manobra: de 45 m antes a 55 m depois do ponto [atM] da rota, só à frente da moto ([alongM]). null = apaga. */
    fun updateTurn(style: Style, route: RouteResult?, atM: Double, alongM: Double) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_TURN) ?: return
        val line = route?.let { smoothForDrawing(it.between(maxOf(atM - 45, alongM), atM + 55)) }.orEmpty()
        if (line.size < 2) return src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        val tip = line.last()
        val back = line.last { it.distanceTo(tip) > 6 || it === line.first() }
        val b = Math.toDegrees(kotlin.math.atan2((tip.lon - back.lon) * cos(Math.toRadians(tip.lat)), tip.lat - back.lat))
        src.setGeoJson(FeatureCollection.fromFeatures(listOf(
            Feature.fromGeometry(LineString.fromLngLats(line.map { Point.fromLngLat(it.lon, it.lat) })),
            Feature.fromGeometry(Point.fromLngLat(tip.lon, tip.lat)).apply { addNumberProperty("b", b) },
        )))
    }

    /** ponta da seta da manobra: ponta comprida (triângulo de lados iguais não deixa claro para onde aponta), para cima */
    private fun turnHeadBitmap(): Bitmap {
        val size = 150
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val path = Path().apply { moveTo(75f, 14f); lineTo(121f, 128f); lineTo(75f, 104f); lineTo(29f, 128f); close() }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
        Canvas(bmp).apply {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 20f; paint.color = android.graphics.Color.parseColor("#0B1220")
            drawPath(path, paint)
            paint.style = Paint.Style.FILL; paint.color = android.graphics.Color.WHITE
            drawPath(path, paint)
        }
        return bmp
    }

    fun updateRisks(style: Style, risks: List<RiskArea>) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_RISKS) ?: return
        src.setGeoJson(
            FeatureCollection.fromFeatures(risks.map { Feature.fromGeometry(circle(it.point, it.radiusM.toDouble())) })
        )
    }

    fun updateCorridors(style: Style, list: List<Corridor>) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_CORRIDORS) ?: return
        val feats = list.flatMap { c ->
            c.lines.map { l -> Feature.fromGeometry(LineString.fromLngLats(l.map { Point.fromLngLat(it.lon, it.lat) })) }
        }
        src.setGeoJson(FeatureCollection.fromFeatures(feats))
    }

    /** Favelas com o contorno real. Onde só se conhece o centro, o aviso é por voz: desenhar um círculo enganava. */
    fun updateKnownRisks(style: Style, list: List<KnownRisk>, shapes: List<com.motorota.data.RiskShape>, areasJson: String) {
        style.getSourceAs<GeoJsonSource>(SRC_AREAS)?.setGeoJson(areasJson.ifEmpty { EMPTY })
        val src = style.getSourceAs<GeoJsonSource>(SRC_KNOWN) ?: return
        val feats = ArrayList<Feature>()
        fun add(name: String, rings: List<List<GeoPoint>>) {
            for (r in rings) feats.add(Feature.fromGeometry(Polygon.fromLngLats(listOf(r.map { Point.fromLngLat(it.lon, it.lat) }))))
            val big = rings.maxByOrNull { it.size } ?: return
            feats.add(Feature.fromGeometry(Point.fromLngLat(big.sumOf { it.lon } / big.size, big.sumOf { it.lat } / big.size))
                .apply { addStringProperty("nome", name) })
        }
        for (k in list) add(k.name.substringBefore(" ("), k.shape)
        for (x in shapes) add(x.name, x.rings)
        src.setGeoJson(FeatureCollection.fromFeatures(feats))
    }

    private const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    private fun flowLayer(): LineLayer {
        val level = Expression.toNumber(Expression.get("traffic_level"))
        val oneSide = Expression.eq(Expression.get("traffic_road_coverage"), Expression.literal("one_side"))
        fun cor(hex: String) = Expression.color(android.graphics.Color.parseColor(hex))
        return LineLayer("mr-flow-layer", SRC_FLOW).apply { sourceLayer = "Traffic flow"; minZoom = 9f }.withFilter(
            Expression.lt(level, Expression.literal(0.7f)),
        ).withProperties(
            PropertyFactory.lineColor(Expression.step(level, cor("#991B1B"), Expression.stop(0.2f, cor("#E11D1D")), Expression.stop(0.45f, cor("#F97316")))),
            // cabe dentro da rua: metade dela, do lado certo da mão (one_side = só esse sentido); a rua continua aparecendo
            PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(2f), Expression.zoom(),
                Expression.stop(9, 1.1f), Expression.stop(14, 1.7f), Expression.stop(20, 58f))),
            PropertyFactory.lineOffset(Expression.interpolate(Expression.exponential(2f), Expression.zoom(),
                Expression.stop(13, 0f), Expression.stop(14, Expression.switchCase(oneSide, Expression.literal(0.8f), Expression.literal(0f))),
                Expression.stop(20, Expression.switchCase(oneSide, Expression.literal(42f), Expression.literal(0f))))),
            PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    }

    fun setTraffic(style: Style, on: Boolean) {
        style.getLayer("mr-flow-layer")?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE))
    }

    fun updateWaypoints(style: Style, origin: Waypoint?, stops: List<Waypoint>, dest: Waypoint?) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_WPS) ?: return
        val feats = ArrayList<Feature>()
        fun add(p: GeoPoint, color: String, label: String) {
            feats.add(Feature.fromGeometry(Point.fromLngLat(p.lon, p.lat)).apply {
                addStringProperty("color", color)
                addStringProperty("label", label)
            })
        }
        origin?.let { add(it.point, "#10B981", "Partida") }
        stops.forEachIndexed { i, w -> add(w.point, "#FFFFFF", "${i + 1}") }
        dest?.let { add(it.point, "#EF4444", "Destino") }
        src.setGeoJson(FeatureCollection.fromFeatures(feats))
    }

    fun updateRadars(style: Style, radars: List<Radar>) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_RADARS) ?: return
        src.setGeoJson(
            FeatureCollection.fromFeatures(radars.map { r ->
                Feature.fromGeometry(Point.fromLngLat(r.point.lon, r.point.lat)).apply {
                    addStringProperty("lim", if (r.limitKmh > 0) r.limitKmh.toString() else "")
                }
            })
        )
    }

    /**
     * Estabelecimentos: marcador com o desenho do tipo (bomba, cruz, H...) no lugar das bolinhas. Os que se
     * encostariam somem até aproximar mais (o mais importante fica), então nunca vira um monte de pontinhos.
     */
    private fun addPoiLayers(style: Style) {
        com.motorota.data.Pois.Kind.entries.forEach { style.addImage("mr-poi-${it.name}", poiBitmap(it)) }
        fun layer(id: String, filter: Expression, minZoom: Float, gap: Float) = SymbolLayer(id, SRC_POIS).withProperties(
            PropertyFactory.iconImage(Expression.concat(Expression.literal("mr-poi-"), Expression.get("tipo"))),
            PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(),
                Expression.stop(14, 0.78f), Expression.stop(17, 1f))),
            PropertyFactory.iconPadding(gap),
            PropertyFactory.symbolSortKey(Expression.get("ordem")),
            PropertyFactory.textField(Expression.step(Expression.zoom(), Expression.literal(""), Expression.stop(16, Expression.get("nome")))),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(11.5f),
            PropertyFactory.textMaxWidth(8f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 1.15f)),
            PropertyFactory.textOptional(true),
        ).withFilter(filter).apply { this.minZoom = minZoom }
        val fuel = Expression.eq(Expression.get("tipo"), Expression.literal("POSTO"))
        style.addLayer(layer("mr-poi-resto", Expression.not(fuel), 15.6f, 34f))
        style.addLayer(layer("mr-poi-posto", fuel, 14f, 14f))
    }

    private fun poiBitmap(k: com.motorota.data.Pois.Kind): Bitmap {
        val d = android.content.res.Resources.getSystem().displayMetrics.density
        val size = 26 * d
        val bmp = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888)
        bmp.density = android.content.res.Resources.getSystem().displayMetrics.densityDpi
        val c = Canvas(bmp); val r = size / 2
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0x33000000; c.drawCircle(r, r + d * 0.7f, r - d * 0.7f, paint)
        paint.color = android.graphics.Color.WHITE; c.drawCircle(r, r, r - d * 1.2f, paint)
        paint.color = android.graphics.Color.parseColor(k.color); c.drawCircle(r, r, r - d * 2.7f, paint)
        paint.color = android.graphics.Color.WHITE
        val icon = 13 * d
        c.translate(r - icon / 2, r - icon / 2); c.scale(icon / 24, icon / 24)
        c.drawPath(androidx.core.graphics.PathParser.createPathFromPathData(k.icon), paint)
        return bmp
    }

    private fun poiText(style: Style, color: String, halo: String) = listOf("mr-poi-resto", "mr-poi-posto").forEach {
        style.getLayer(it)?.setProperties(
            // de dia o nome sai na cor do tipo (posto, comida, mercado...), como o ícone
            if (color == POI_DAY) PropertyFactory.textColor(Expression.match(Expression.get("tipo"), Expression.color(android.graphics.Color.parseColor(POI_DAY)),
                *com.motorota.data.Pois.Kind.entries.map { k -> Expression.stop(k.name, Expression.color(darker(k.color))) }.toTypedArray()))
            else PropertyFactory.textColor(color),
            PropertyFactory.textHaloColor(halo), PropertyFactory.textHaloWidth(1.6f),
        )
    }

    private const val POI_DAY = "#2B333C"

    private fun darker(hex: String): Int = android.graphics.Color.parseColor(hex).let {
        fun f(v: Int) = (v * 0.78f).toInt()
        android.graphics.Color.rgb(f(android.graphics.Color.red(it)), f(android.graphics.Color.green(it)), f(android.graphics.Color.blue(it)))
    }

    private const val SRC_CONVOY = "mr-comboio"

    /** Motos do comboio: bolinha verde com o nome (cinza se a posição estiver velha). */
    fun updateConvoy(style: Style, peers: Collection<com.motorota.intercom.ConvoyPeer>) {
        if (style.getSource(SRC_CONVOY) == null) {
            style.addSource(GeoJsonSource(SRC_CONVOY))
            style.addLayer(
                CircleLayer("mr-comboio-ponto", SRC_CONVOY).withProperties(
                    PropertyFactory.circleColor(Expression.get("cor")),
                    PropertyFactory.circleRadius(9f),
                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                    PropertyFactory.circleStrokeWidth(2.5f),
                ),
            )
            style.addLayer(
                SymbolLayer("mr-comboio-nome", SRC_CONVOY).withProperties(
                    PropertyFactory.textField(Expression.get("nome")),
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textSize(13f),
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textHaloColor("#065F46"),
                    PropertyFactory.textHaloWidth(2f),
                    PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                    PropertyFactory.textOffset(arrayOf(0f, -1.1f)),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                ),
            )
        }
        val now = System.currentTimeMillis()
        style.getSourceAs<GeoJsonSource>(SRC_CONVOY)?.setGeoJson(
            FeatureCollection.fromFeatures(peers.map { p ->
                Feature.fromGeometry(Point.fromLngLat(p.lon, p.lat)).apply {
                    addStringProperty("nome", p.name.split(' ').first())
                    addStringProperty("cor", if (now - p.at < 45_000) "#10B981" else "#6B7280")
                }
            }),
        )
    }

    private const val SRC_TRACK = "mr-trilha"

    /** Traçado de uma viagem do Diário (linha laranja). null = esconde. */
    fun updateTrack(style: Style, track: List<GeoPoint>?) {
        if (style.getSource(SRC_TRACK) == null) {
            style.addSource(GeoJsonSource(SRC_TRACK))
            val layer = LineLayer("mr-trilha-linha", SRC_TRACK).withProperties(
                PropertyFactory.lineColor("#F97316"),
                PropertyFactory.lineWidth(5f),
                PropertyFactory.lineOpacity(0.9f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            if (style.getLayer("mr-route-alt") != null) style.addLayerBelow(layer, "mr-route-alt") else style.addLayer(layer)
        }
        val src = style.getSourceAs<GeoJsonSource>(SRC_TRACK) ?: return
        if (track == null || track.size < 2) {
            src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            return
        }
        src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(track.map { Point.fromLngLat(it.lon, it.lat) })))
    }

    fun updatePois(style: Style, pois: List<com.motorota.data.Pois.Poi>) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_POIS) ?: return
        src.setGeoJson(
            FeatureCollection.fromFeatures(pois.map { p ->
                Feature.fromGeometry(Point.fromLngLat(p.point.lon, p.point.lat)).apply {
                    addStringProperty("nome", p.name)
                    addStringProperty("tipo", p.kind.name)
                    addNumberProperty("ordem", p.kind.ordinal)
                }
            })
        )
    }

    fun updateHazards(style: Style, hazards: List<Hazard>) {
        val src = style.getSourceAs<GeoJsonSource>(SRC_HAZARDS) ?: return
        src.setGeoJson(
            FeatureCollection.fromFeatures(hazards.map { h ->
                Feature.fromGeometry(Point.fromLngLat(h.point.lon, h.point.lat)).apply {
                    addStringProperty("label", h.type.label)
                    addStringProperty(
                        "color",
                        when (h.type) {
                            HazardType.POLICIA -> "#1E88E5"
                            HazardType.ACIDENTE -> "#E53935"
                            HazardType.RADAR_MOVEL -> "#8E24AA"
                            HazardType.OBRA -> "#E65100"
                            else -> "#F57C00"
                        }
                    )
                }
            })
        )
    }

    private fun circle(c: GeoPoint, radiusM: Double): Polygon {
        val pts = ArrayList<Point>(49)
        val dLat = radiusM / 110540.0
        val dLon = radiusM / (111320.0 * cos(Math.toRadians(c.lat)))
        for (i in 0..48) {
            val a = 2 * Math.PI * i / 48
            pts.add(Point.fromLngLat(c.lon + dLon * cos(a), c.lat + dLat * sin(a)))
        }
        return Polygon.fromLngLats(listOf(pts))
    }
}
