import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.FeatureMerge;
import com.onthegomap.planetiler.Planetiler;
import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.config.Arguments;
import com.onthegomap.planetiler.reader.SourceFeature;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Simplified SkyDemon-style VFR Basemap profile capped at Z12 for MapLibre Native
 * client-side overzooming.
 *
 * Aeronautical features (airspaces, runways, airports, navaids, reporting points,
 * obstacles) live in the separate AIRAC-cycle {@code <country>_aero.pmtiles} archive.
 */
public class AeroToolsBasemapProfile implements Profile {

    private static final int BASEMAP_MAX_ZOOM = 12;
    private static final int AIRPORT_MAX_ZOOM = 14;

    @Override
    public void processFeature(SourceFeature feature, FeatureCollector features) {
        // 0. Sea areas (z0-12, smooth archipelago coastlines)
        if ("ocean".equals(feature.getSource())) {
            features.polygon("water_areas")
                .setAttr("class", "ocean")
                .setMinPixelSize(1.5)
                .setPixelTolerance(0.6)
                .setZoomRange(0, BASEMAP_MAX_ZOOM);
            return;
        }

        // 1. Roads — major VFR visual landmarks only (motorway, trunk, primary)
        if (feature.canBeLine() && feature.hasTag("highway")) {
            String highway = feature.getString("highway");
            if ("motorway".equals(highway) || "trunk".equals(highway) ||
                "primary".equals(highway)) {
                int minZ = ("motorway".equals(highway) || "trunk".equals(highway)) ? 6 : 7;
                features.line("roads")
                    .setAttr("class", highway)
                    .setPixelTolerance(2.0)
                    .setZoomRange(minZ, BASEMAP_MAX_ZOOM);
            }
        }

        // 2. Railways — main rail lines only (z7-12)
        if (feature.canBeLine() && "rail".equals(feature.getString("railway"))) {
            String service = feature.getString("service");
            if (service == null || service.isEmpty()) {
                features.line("railways")
                    .setPixelTolerance(1.2)
                    .setZoomRange(7, BASEMAP_MAX_ZOOM);
            }
        }

        // 3. Power transmission lines (z8-12)
        if (feature.canBeLine() && "line".equals(feature.getString("power"))) {
            features.line("power_lines")
                .setPixelTolerance(1.2)
                .setZoomRange(8, BASEMAP_MAX_ZOOM);
        }

        // 4. Major rivers & canals (z6-12 / z9-12)
        if (feature.canBeLine() && (feature.hasTag("waterway", "river") || feature.hasTag("waterway", "canal"))) {
            String ww = feature.getString("waterway");
            int minZ = "river".equals(ww) ? 6 : 9;
            features.line("waterways")
                .setAttr("class", ww)
                .setPixelTolerance(1.0)
                .setZoomRange(minZ, BASEMAP_MAX_ZOOM);
        }

        // 5. Lakes & reservoirs (z4-12)
        if (feature.canBePolygon() && (feature.hasTag("natural", "water") ||
                                       feature.hasTag("landuse", "reservoir") ||
                                       feature.hasTag("waterway", "riverbank"))) {
            features.polygon("water_areas")
                .setAttr("class", "lake")
                .setMinPixelSize(1.5)
                .setPixelTolerance(0.6)
                .setZoomRange(4, BASEMAP_MAX_ZOOM);
        }

        // 6. Simplified SkyDemon-style landuse
        if (feature.canBePolygon()) {
            if (feature.hasTag("landuse", "forest") || feature.hasTag("natural", "wood")) {
                features.polygon("landuse")
                    .setAttr("class", "forest")
                    .setMinPixelSize(1.5)
                    .setPixelTolerance(0.8)
                    .setZoomRange(6, BASEMAP_MAX_ZOOM);
            } else if (feature.hasTag("landuse", "farmland") || feature.hasTag("landuse", "farm")) {
                features.polygon("landuse")
                    .setAttr("class", "field")
                    .setMinPixelSize(2.0)
                    .setPixelTolerance(0.8)
                    .setZoomRange(7, BASEMAP_MAX_ZOOM);
            } else if (feature.hasTag("natural", "wetland")) {
                features.polygon("landuse")
                    .setAttr("class", "swamp")
                    .setMinPixelSize(1.5)
                    .setPixelTolerance(0.8)
                    .setZoomRange(7, BASEMAP_MAX_ZOOM);
            } else if (feature.hasTag("landuse", "residential") || feature.hasTag("landuse", "commercial") ||
                       feature.hasTag("landuse", "industrial") || feature.hasTag("landuse", "retail")) {
                features.polygon("landuse")
                    .setAttr("class", "urban")
                    .setMinPixelSize(1.2)
                    .setPixelTolerance(0.8)
                    .setZoomRange(6, BASEMAP_MAX_ZOOM);
            }
        }

        // 7. Place labels — raise minzoom so low-zoom overview stays clean for airspaces
        if (feature.isPoint() && feature.hasTag("place")) {
            String place = feature.getString("place");
            if ("city".equals(place) || "town".equals(place)) {
                String name = feature.getString("name");
                if (name != null && !name.isEmpty()) {
                    int minZ = "city".equals(place) ? 6 : 8;
                    features.point("labels")
                        .setAttr("name", name)
                        .setAttr("class", place)
                        .setZoomRange(minZ, BASEMAP_MAX_ZOOM);
                }
            }
        }

        // 8. Zoomed-in Aerodrome Details (Z12-14 only, zero countryside bloat)
        if (feature.hasTag("aeroway")) {
            String aeroway = feature.getString("aeroway");
            String ref = feature.getString("ref", "");
            String name = feature.getString("name", "");

            if (feature.canBePolygon()) {
                if ("aerodrome".equals(aeroway) || "apron".equals(aeroway) || "taxiway".equals(aeroway)) {
                    features.polygon("aeroways")
                        .setAttr("class", aeroway)
                        .setPixelTolerance(0.0)
                        .setZoomRange(12, AIRPORT_MAX_ZOOM);
                } else if ("terminal".equals(aeroway) || "hangar".equals(aeroway) ||
                           "tower".equals(aeroway) || "control_tower".equals(aeroway)) {
                    String bldg = "control_tower".equals(aeroway) ? "tower" : aeroway;
                    features.polygon("aeroways")
                        .setAttr("class", bldg)
                        .setAttr("name", name)
                        .setPixelTolerance(0.0)
                        .setZoomRange(12, AIRPORT_MAX_ZOOM);
                }
            } else if (feature.canBeLine() && ("taxiway".equals(aeroway) || "taxilane".equals(aeroway) || "parking_position".equals(aeroway))) {
                features.line("aeroway_lines")
                    .setAttr("class", aeroway)
                    .setAttr("ref", ref)
                    .setPixelTolerance(0.5)
                    .setZoomRange(12, AIRPORT_MAX_ZOOM);
            } else if (feature.isPoint()) {
                if ("holding_position".equals(aeroway)) {
                    features.point("aeroway_points")
                        .setAttr("class", "holding_position")
                        .setAttr("ref", ref)
                        .setZoomRange(13, AIRPORT_MAX_ZOOM);
                } else if ("windsock".equals(aeroway)) {
                    features.point("aeroway_points")
                        .setAttr("class", "windsock")
                        .setZoomRange(12, AIRPORT_MAX_ZOOM);
                } else if ("papi".equals(aeroway) || "vasi".equals(aeroway) || "navigationaid".equals(aeroway)) {
                    String nav = feature.getString("navigationaid", aeroway).toLowerCase();
                    if (nav.contains("papi") || nav.contains("vasi")) {
                        features.point("aeroway_points")
                            .setAttr("class", nav.contains("vasi") ? "vasi" : "papi")
                            .setZoomRange(12, AIRPORT_MAX_ZOOM);
                    }
                } else if ("parking_position".equals(aeroway)) {
                    String stand = !ref.isBlank() ? ref : name;
                    if (!stand.isBlank()) {
                        features.point("aeroway_points")
                            .setAttr("class", "parking_position")
                            .setAttr("ref", stand)
                            .setZoomRange(13, AIRPORT_MAX_ZOOM);
                    }
                } else if ("fuel".equals(aeroway)) {
                    features.point("aeroway_points")
                        .setAttr("class", "fuel")
                        .setAttr("name", !name.isBlank() ? name : "FUEL")
                        .setZoomRange(13, AIRPORT_MAX_ZOOM);
                } else if ("helipad".equals(aeroway) || "heliport".equals(aeroway)) {
                    features.point("aeroway_points")
                        .setAttr("class", "helipad")
                        .setAttr("ref", !ref.isBlank() ? ref : "H")
                        .setZoomRange(12, AIRPORT_MAX_ZOOM);
                } else if ("tower".equals(aeroway) || "control_tower".equals(aeroway)) {
                    features.point("aeroway_points")
                        .setAttr("class", "tower")
                        .setAttr("name", !name.isBlank() ? name : "TWR")
                        .setZoomRange(13, AIRPORT_MAX_ZOOM);
                }
            }
        }
    }

    @Override
    public List<VectorTile.Feature> postProcessLayerFeatures(String layer, int zoom, List<VectorTile.Feature> items) {
        if ("landuse".equals(layer)) {
            try {
                double dist = zoom <= 9 ? 6.0 : 3.0;
                return FeatureMerge.mergeNearbyPolygons(items, 64, 64, dist, dist);
            } catch (Exception e) {
                return items;
            }
        }
        if ("roads".equals(layer)) {
            return FeatureMerge.mergeLineStrings(items, 0.5, 0.2, 4.0);
        }
        return items;
    }

    @Override
    public String name() {
        return "AeroTools SkyDemon-Style VFR Basemap";
    }

    public static void main(String[] args) throws Exception {
        String envCountry = System.getenv("MAP_COUNTRY");
        String country = (envCountry != null && !envCountry.trim().isEmpty())
            ? envCountry.trim().toLowerCase()
            : "finland";

        Path oceanPath = Path.of("data", "water-polygons-split-3857.zip");

        var runner = Planetiler.create(Arguments.fromArgs("maxzoom=" + AIRPORT_MAX_ZOOM, "nodata=true", "force=true"))
            .setProfile(new AeroToolsBasemapProfile())
            .addOsmSource("osm", Path.of("data", "raw.osm.pbf"));

        if (Files.exists(oceanPath)) {
            runner.addShapefileSource("ocean", oceanPath);
        }

        runner.overwriteOutput(Path.of("data", country + "_basemap.pmtiles")).run();
    }
}
