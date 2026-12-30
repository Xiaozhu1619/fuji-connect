package com.fujixfer.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Google Maps look (the 2024+ palette) on the OpenStreetMap style (OpenFreeMap "liberty"), recoloured after it
 * loads, kept flat (no edges, relief, textures or 3D): pale green countryside, blue-grey towns, light blue water, green parks, white streets, blue-grey motorways, dark grey labels; minor points of interest and 3D buildings hidden so the photo
 * circles stand out. In dark mode the colours of Google's dark map. Layers are recognised by their name (the
 * OpenMapTiles names: water, park, landcover_wood, landuse_residential, building, highway_motorway, poi_r20...);
 * unknown ones stay as they are.
 */
object MapLook {
    private class Palette(
        val land: String, val town: String, val green: String, val water: String, val waterText: String,
        val park: String, val wood: String, val building: String, val buildingEdge: String,
        val road: String, val roadEdge: String, val major: String, val majorEdge: String,
        val highway: String, val highwayEdge: String, val text: String, val textMinor: String,
        val halo: String, val rail: String, val boundary: String,
    )

    private val day = Palette(
        land = "#F4F1EA", town = "#ECE8DF", green = "#EAE4D8", water = "#D9D4C9", waterText = "#8A8479",
        park = "#E6E0D3", wood = "#DED7C9", building = "#E9E4DA", buildingEdge = "#E9E4DA",
        road = "#FAF8F3", roadEdge = "#DCD6CB", major = "#FAF8F3", majorEdge = "#CFC8BC",
        highway = "#E1DACE", highwayEdge = "#C9C1B4", text = "#5A554D", textMinor = "#9A9489",
        halo = "#FAF8F3", rail = "#CCC5B9", boundary = "#B8B0A3",
    )

    private val night = Palette(
        land = "#0C0C0D", town = "#151514", green = "#151613", water = "#1D1C1A", waterText = "#8A8479",
        park = "#171814", wood = "#151613", building = "#1B1A18", buildingEdge = "#1B1A18",
        road = "#2A2825", roadEdge = "#151514", major = "#34312D", majorEdge = "#151514",
        highway = "#3B3631", highwayEdge = "#201E1B", text = "#D9D3C8", textMinor = "#8F887C",
        halo = "#0C0C0D", rail = "#3A3631", boundary = "#5A554D",
    )

    /**
     * Everything that is not flat colour or plain text: small points of interest (shops, cafés...), road
     * shields, one-way arrows, textures, the shaded relief of the low zooms, the edges drawn along roads, parks
     * and bridges. The map stays a flat background for the photo circles.
     */
    private fun notFlat(id: String) = id.startsWith("poi_r20") || id.startsWith("poi_r7") || id == "poi" ||
        "shield" in id || "oneway" in id || "pattern" in id || "casing" in id || "outline" in id ||
        "hillshade" in id || "natural_earth" in id

    fun apply(context: Context, style: Style) {
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val p = if (dark) night else day
        fun c(hex: String) = Color.parseColor(hex)
        for (layer in style.layers) {
            val id = layer.id.lowercase()
            try {
                if (layer is FillExtrusionLayer || layer is RasterLayer || layer is HillshadeLayer || notFlat(id)) {
                    layer.setProperties(PropertyFactory.visibility(Property.NONE))
                    continue
                }
                when (layer) {
                    is BackgroundLayer -> layer.setProperties(PropertyFactory.backgroundColor(c(p.land)))
                    is FillLayer -> when {
                        "water" in id || "ocean" in id -> layer.setProperties(PropertyFactory.fillColor(c(p.water)))
                        "building" in id -> layer.setProperties(
                            PropertyFactory.fillColor(c(p.building)),
                            PropertyFactory.fillOutlineColor(c(p.building)),
                            PropertyFactory.fillOpacity(1f),
                        )
                        "wood" in id || "forest" in id -> layer.setProperties(PropertyFactory.fillColor(c(p.wood)))
                        "park" in id || "garden" in id || "cemetery" in id || "pitch" in id ->
                            layer.setProperties(PropertyFactory.fillColor(c(p.park)), PropertyFactory.fillOpacity(1f))
                        "grass" in id || "farm" in id || "wetland" in id || "scrub" in id || "natural" in id ->
                            layer.setProperties(PropertyFactory.fillColor(c(p.green)), PropertyFactory.fillOpacity(1f))
                        "ice" in id || "glacier" in id -> Unit
                        "residential" in id || "landuse" in id || "industrial" in id || "commercial" in id ->
                            layer.setProperties(PropertyFactory.fillColor(c(p.town)), PropertyFactory.fillOpacity(1f))
                        "aeroway" in id -> layer.setProperties(PropertyFactory.fillColor(c(p.town)))
                    }
                    is LineLayer -> when {
                        "water" in id || "river" in id || "stream" in id || "canal" in id ->
                            layer.setProperties(PropertyFactory.lineColor(c(p.water)))
                        "rail" in id || "transit" in id -> layer.setProperties(PropertyFactory.lineColor(c(p.rail)))
                        "boundary" in id || "admin" in id -> layer.setProperties(PropertyFactory.lineColor(c(p.boundary)))
                        "park" in id -> layer.setProperties(PropertyFactory.lineOpacity(0f))
                        "motorway" in id || "trunk" in id ->
                            layer.setProperties(PropertyFactory.lineColor(c(if ("casing" in id) p.highwayEdge else p.highway)))
                        "primary" in id || "secondary" in id ->
                            layer.setProperties(PropertyFactory.lineColor(c(if ("casing" in id) p.majorEdge else p.major)))
                        "highway" in id || "road" in id || "street" in id || "minor" in id || "tertiary" in id ||
                            "service" in id || "path" in id || "track" in id || "link" in id ->
                            layer.setProperties(PropertyFactory.lineColor(c(if ("casing" in id) p.roadEdge else p.road)))
                    }
                    is SymbolLayer -> {
                        val big = "city" in id || "town" in id || "capital" in id || "country" in id || "state" in id
                        layer.setProperties(
                            PropertyFactory.textColor(
                                c(if ("water" in id || "ocean" in id || "sea" in id) p.waterText else if (big) p.text else p.textMinor),
                            ),
                            PropertyFactory.textHaloColor(c(p.halo)),
                            PropertyFactory.textHaloWidth(1f),
                            PropertyFactory.textHaloBlur(0f),
                        )
                    }
                }
            } catch (e: RuntimeException) {
                // a layer that does not take this property: leave it as the style draws it
            }
        }
    }
}
