#!/usr/bin/env python3
"""
Packages Mapzen Terrarium raster-DEM PNG tiles into a single offline
PMTiles v3 archive (<country>_terrain.pmtiles) for MapLibre `raster-dem`
hillshade and spot elevation queries.

Requires: pip install pmtiles requests
"""

import argparse
import math
import time
import requests
from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import write as pmtiles_write


def deg_to_tile(lat: float, lon: float, z: int):
    lat_rad = math.radians(lat)
    n = 2.0 ** z
    x = int((lon + 180.0) / 360.0 * n)
    y = int((1.0 - math.asinh(math.tan(lat_rad)) / math.pi) / 2.0 * n)
    return x, y


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--min-lat', type=float, required=True)
    parser.add_argument('--max-lat', type=float, required=True)
    parser.add_argument('--min-lon', type=float, required=True)
    parser.add_argument('--max-lon', type=float, required=True)
    parser.add_argument('--min-zoom', type=int, default=5)
    parser.add_argument('--max-zoom', type=int, default=9)
    parser.add_argument('--out', required=True)
    args = parser.parse_args()

    session = requests.Session()
    fetched = 0

    with pmtiles_write(args.out) as writer:
        for z in range(args.min_zoom, args.max_zoom + 1):
            x0, y1 = deg_to_tile(args.min_lat, args.min_lon, z)
            x1, y0 = deg_to_tile(args.max_lat, args.max_lon, z)
            for tx in range(min(x0, x1), max(x0, x1) + 1):
                for ty in range(min(y0, y1), max(y0, y1) + 1):
                    url = f"https://elevation-tiles-prod.s3.amazonaws.com/terrarium/{z}/{tx}/{ty}.png"
                    r = session.get(url, timeout=20)
                    r.raise_for_status()
                    writer.write_tile(zxy_to_tileid(z, tx, ty), r.content)
                    fetched += 1
            time.sleep(0.25)

        writer.finalize(
            header={
                'tile_type': TileType.PNG,
                'tile_compression': Compression.NONE,
                'min_zoom': args.min_zoom,
                'max_zoom': args.max_zoom,
                'min_lon_e7': int(args.min_lon * 1e7),
                'min_lat_e7': int(args.min_lat * 1e7),
                'max_lon_e7': int(args.max_lon * 1e7),
                'max_lat_e7': int(args.max_lat * 1e7),
                'center_zoom': args.min_zoom + 1,
                'center_lon_e7': int(((args.min_lon + args.max_lon) * 0.5) * 1e7),
                'center_lat_e7': int(((args.min_lat + args.max_lat) * 0.5) * 1e7),
            },
            metadata={
                'name': 'AeroTools Terrarium DEM',
                'encoding': 'terrarium',
                'attribution': 'Mapzen Terrarium DEM (AWS Open Data)',
            },
        )
    print(f"Wrote {fetched} Terrarium DEM tiles to {args.out}")


if __name__ == '__main__':
    main()
