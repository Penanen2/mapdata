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
    private static final int BASEMAP_MAX_ZOOM = 11;

    @Override
    public void processFeature(SourceFeature feature, FeatureCollector features) {
        // 0. Sea areas (z0-12)
        // 0. Sea areas (z0-11, simplified coastlines for VFR)
        if ("ocean".equals(feature.getSource())) {
            features.polygon("water_areas")
                .setAttr("class", "ocean")
                .setPixelTolerance(1.5)
                .setMinPixelSize(3.0)
                .setPixelTolerance(2.5)
                .setZoomRange(0, BASEMAP_MAX_ZOOM);
            return;
        }

        // 1. Roads — raised minzoom & exclude minor tracks so aviation overlays pop
        // 1. Roads — major VFR visual landmarks only (motorway, trunk, primary)
        if (feature.canBeLine() && feature.hasTag("highway")) {
            String highway = feature.getString("highway");
            if ("motorway".equals(highway) || "trunk".equals(highway) ||
                "primary".equals(highway) || "secondary".equals(highway)) {
                int minZ = ("motorway".equals(highway) || "trunk".equals(highway)) ? 6 :
                           ("primary".equals(highway) ? 7 : 9);
                "primary".equals(highway)) {
                int minZ = ("motorway".equals(highway) || "trunk".equals(highway)) ? 6 : 7;
                features.line("roads")
                    .setAttr("class", highway)
                    .setPixelTolerance(1.2)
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
                .setMinPixelSize(2.0)
                .setPixelTolerance(1.2)
                .setZoomRange(4, BASEMAP_MAX_ZOOM);
        }

        // 6. Simplified SkyDemon-style landuse (raised minzoom on minor fields/swamps)
        if (feature.canBePolygon()) {
            if (feature.hasTag("landuse", "forest") || feature.hasTag("natural", "wood")) {
                features.polygon("landuse")
                    .setAttr("class", "forest")
                    .setMinPixelSize(2.5)
                    .setPixelTolerance(2.0)
                    .setZoomRange(7, BASEMAP_MAX_ZOOM);
            } else if (feature.hasTag("landuse", "farmland") || feature.hasTag("landuse", "farm")) {
                features.polygon("landuse")
                    .setAttr("class", "field")
                    .setMinPixelSize(3.0)
                    .setPixelTolerance(2.0)
                    .setZoomRange(9, BASEMAP_MAX_ZOOM);
            } else if (feature.hasTag("natural", "wetland")) {
                features.polygon("landuse")
                    .setAttr("class", "swamp")
                    .setMinPixelSize(2.5)
                    .setPixelTolerance(2.0)
                    .setZoomRange(9, BASEMAP_MAX_ZOOM);
            } else if (feature.hasTag("landuse", "residential") || feature.hasTag("landuse", "commercial") ||
                       feature.hasTag("landuse", "industrial") || feature.hasTag("landuse", "retail")) {
                features.polygon("landuse")
                    .setAttr("class", "urban")
                    .setMinPixelSize(1.5)
                    .setPixelTolerance(1.5)
                    .setZoomRange(7, BASEMAP_MAX_ZOOM);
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

        var runner = Planetiler.create(Arguments.fromArgs("maxzoom=" + BASEMAP_MAX_ZOOM, "nodata=true", "force=true"))
            .setProfile(new AeroToolsBasemapProfile())
            .addOsmSource("osm", Path.of("data", "raw.osm.pbf"));

        if (Files.exists(oceanPath)) {
            runner.addShapefileSource("ocean", oceanPath);
        }

        runner.overwriteOutput(Path.of("data", country + "_basemap.pmtiles")).run();
    }
}
