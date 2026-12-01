#!/usr/bin/env python3
"""
Builds the split AIRAC-cycle aeronautical vector tile archive (<country>_aero.pmtiles)
from OFMX XML + ICAO obstacles GeoJSON + OurAirports runways CSV.

Layers emitted into the vector PMTiles (tippecanoe):
  - airspaces        (polygons with name, type, class, lower/upper display)
  - airports         (points with icao, name, type, elev_ft, paved)
  - runways          (build-time polygons + centerline metadata: icao, designator, length_ft, width_ft, surface)
  - obstacles        (points from ICAO obstacles GeoJSON)
  (Reserved future layers: ifr_airways, ifr_waypoints, ifr_procedures)

Usage:
  python build_aero_pmtiles.py --country finland --ofmx ofmx_ef.ofmx --obstacles data/obstacles_ef.geojson \
      --airports-csv data/airports.csv --runways-csv data/runways.csv --iso FI --out data/finland_aero.pmtiles
"""

import argparse
import csv
import json
import math
import os
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET


def parse_ofmx_coord(lat_raw: str, lon_raw: str):
    def parse_one(val: str):
        val = val.strip()
        m = re.match(r'^([0-9.]+)([NSEW])$', val, re.IGNORECASE)
        if not m:
            return float(val)
        deg = float(m.group(1))
        hemi = m.group(2).upper()
        return -deg if hemi in ('S', 'W') else deg

    return parse_one(lon_raw), parse_one(lat_raw)


def parse_ofmx_airspaces(ofmx_path: str):
    tree = ET.parse(ofmx_path)
    root = tree.getroot()

    ase_meta = {}
    for ase in root.findall('.//Ase'):
        uid_el = ase.find('AseUid')
        if uid_el is None:
            continue
        mid = uid_el.attrib.get('mid', '')
        code_type = (uid_el.findtext('codeType') or '').strip()
        code_id = (uid_el.findtext('codeId') or '').strip()
        txt_name = (ase.findtext('txtName') or code_id).strip()
        code_class = (ase.findtext('codeClass') or '').strip()
        lower = ase.findtext('valDistVerLower') or 'GND'
        upper = ase.findtext('valDistVerUpper') or ''
        ase_meta[mid] = {
            'id': mid or code_id,
            'name': txt_name,
            'type': code_type,
            'class': code_class,
            'lower': lower.strip(),
            'upper': upper.strip(),
        }

    features = []
    for abd in root.findall('.//Abd'):
        ase_uid = abd.find('.//AseUid')
        if ase_uid is None:
            continue
        mid = ase_uid.attrib.get('mid', '')
        ring = []
        for avx in abd.findall('.//Avx'):
            lat_s = avx.findtext('geoLat')
            lon_s = avx.findtext('geoLong')
            if lat_s and lon_s:
                lon, lat = parse_ofmx_coord(lat_s, lon_s)
                ring.append([round(lon, 6), round(lat, 6)])
        if len(ring) < 3:
            continue
        if ring[0] != ring[-1]:
            ring.append(ring[0])
        props = ase_meta.get(mid, {'id': mid, 'name': mid, 'type': 'OTHER', 'class': '', 'lower': '', 'upper': ''})
        features.append({
            'type': 'Feature',
            'properties': props,
            'geometry': {'type': 'Polygon', 'coordinates': [ring]},
        })
    return features


def runway_polygon_from_endpoints(lon1, lat1, lon2, lat2, width_m: float):
    mid_lat = math.radians((lat1 + lat2) * 0.5)
    m_per_deg_lat = 111320.0
    m_per_deg_lon = max(1.0, m_per_deg_lat * math.cos(mid_lat))
    dx = (lon2 - lon1) * m_per_deg_lon
    dy = (lat2 - lat1) * m_per_deg_lat
    length = math.hypot(dx, dy)
    if length < 1.0:
        return None
    half_w = max(width_m, 15.0) * 0.5
    nx = (-dy / length) * half_w / m_per_deg_lon
    ny = (dx / length) * half_w / m_per_deg_lat
    ring = [
        [round(lon1 + nx, 7), round(lat1 + ny, 7)],
        [round(lon2 + nx, 7), round(lat2 + ny, 7)],
        [round(lon2 - nx, 7), round(lat2 - ny, 7)],
        [round(lon1 - nx, 7), round(lat1 - ny, 7)],
        [round(lon1 + nx, 7), round(lat1 + ny, 7)],
    ]
    return ring


def parse_ourairports(airports_csv: str, runways_csv: str, iso_country: str):
    airports_by_ident = {}
    airport_features = []
    with open(airports_csv, newline='', encoding='utf-8') as f:
        for row in csv.DictReader(f):
            if row.get('iso_country', '').upper() != iso_country.upper():
                continue
            atype = row.get('type', '')
            if atype == 'closed':
                continue
            ident = row.get('ident', '').strip()
            lat = float(row['latitude_deg'])
            lon = float(row['longitude_deg'])
            elev = int(float(row['elevation_ft'])) if row.get('elevation_ft') else None
            airports_by_ident[ident] = (lon, lat, row.get('name', ident), atype)
            airport_features.append({
                'type': 'Feature',
                'properties': {
                    'icao': ident,
                    'name': row.get('name', ident),
                    'type': atype,
                    'elev_ft': elev,
                },
                'geometry': {'type': 'Point', 'coordinates': [round(lon, 6), round(lat, 6)]},
            })

    runway_features = []
    with open(runways_csv, newline='', encoding='utf-8') as f:
        for row in csv.DictReader(f):
            if row.get('closed') == '1':
                continue
            ident = row.get('airport_ident', '').strip()
            if ident not in airports_by_ident:
                continue
            try:
                le_lat = float(row['le_latitude_deg'])
                le_lon = float(row['le_longitude_deg'])
                he_lat = float(row['he_latitude_deg'])
                he_lon = float(row['he_longitude_deg'])
            except (TypeError, ValueError):
                continue
            length_ft = int(float(row['length_ft'])) if row.get('length_ft') else 3000
            width_ft = int(float(row['width_ft'])) if row.get('width_ft') else 60
            surface = (row.get('surface') or 'UNK').strip()
            le_id = (row.get('le_ident') or '').strip()
            he_id = (row.get('he_ident') or '').strip()
            designator = f"{le_id}/{he_id}".strip('/')
            ring = runway_polygon_from_endpoints(le_lon, le_lat, he_lon, he_lat, width_ft * 0.3048)
            if not ring:
                continue
            runway_features.append({
                'type': 'Feature',
                'properties': {
                    'icao': ident,
                    'designator': designator,
                    'length_ft': length_ft,
                    'width_ft': width_ft,
                    'surface': surface,
                },
                'geometry': {'type': 'Polygon', 'coordinates': [ring]},
            })

    return airport_features, runway_features


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--country', required=True)
    parser.add_argument('--ofmx', required=True)
    parser.add_argument('--obstacles', required=True)
    parser.add_argument('--airports-csv', required=True)
    parser.add_argument('--runways-csv', required=True)
    parser.add_argument('--iso', required=True)
    parser.add_argument('--out', required=True)
    args = parser.parse_args()

    airspaces = parse_ofmx_airspaces(args.ofmx)
    airports, runways = parse_ourairports(args.airports_csv, args.runways_csv, args.iso)

    with tempfile.TemporaryDirectory() as tmp:
        airspaces_gj = os.path.join(tmp, 'airspaces.geojson')
        airports_gj = os.path.join(tmp, 'airports.geojson')
        runways_gj = os.path.join(tmp, 'runways.geojson')

        with open(airspaces_gj, 'w', encoding='utf-8') as f:
            json.dump({'type': 'FeatureCollection', 'features': airspaces}, f)
        with open(airports_gj, 'w', encoding='utf-8') as f:
            json.dump({'type': 'FeatureCollection', 'features': airports}, f)
        with open(runways_gj, 'w', encoding='utf-8') as f:
            json.dump({'type': 'FeatureCollection', 'features': runways}, f)

        cmd = [
            'tippecanoe',
            '--force',
            '--minimum-zoom=4',
            '--maximum-zoom=14',
            '--no-tile-size-limit',
            '--no-feature-limit',
            f'--output={args.out}',
            f'--named-layer=airspaces:{airspaces_gj}',
            f'--named-layer=airports:{airports_gj}',
            f'--named-layer=runways:{runways_gj}',
            f'--named-layer=obstacles:{args.obstacles}',
        ]
        subprocess.check_call(cmd)
        print(
            f"Built {args.out}: {len(airspaces)} airspaces, {len(airports)} airports, "
            f"{len(runways)} runway polygons."
        )


if __name__ == '__main__':
    main()
