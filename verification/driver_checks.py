"""Compare representative default-driver cases in source and Maven consumer JUnit XML."""
import argparse
import csv
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path
from typing import NamedTuple

ROOT = Path(__file__).resolve().parents[1]
ANDROID_REPORTS = Path('androidTest-results/connected/androidMain')
TARGETS = ('jvm', 'linuxX64', 'macosArm64', 'mingwX64', 'iosSimulatorArm64', 'android',
           'js', 'js-browser', 'wasmJs', 'wasmJs-browser')
# GDAL 3.12.4 default registry shared by the Linux and web engines. Keep these
# names independent of the tests so a missing fixture cannot shrink the audit.
DRIVERS = frozenset((
    'DERIVED', 'GTI', 'SNAP_TIFF', 'GTiff', 'COG', 'LIBERTIFF', 'VRT', 'NITF',
    'RPFTOC', 'ECRGTOC', 'HFA', 'SAR_CEOS', 'CEOS', 'JAXAPALSAR', 'GFF', 'ESRIC',
    'AIG', 'AAIGrid', 'GRASSASCIIGrid', 'ISG', 'DTED', 'PNG', 'JPEG', 'MEM',
    'JDEM', 'ESAT', 'BSB', 'BMP', 'DIMAP', 'AirSAR', 'RS2', 'SAFE',
    'PCIDSK', 'PCRaster', 'ILWIS', 'SRTMHGT', 'Leveller', 'Terragen', 'ISIS3', 'ISIS2',
    'PDS', 'PDS4', 'VICAR', 'TIL', 'ERS', 'JP2OpenJPEG', 'L1B', 'GRIB',
    'RMF', 'MSGN', 'RST', 'GSAG', 'GSBG', 'GS7BG', 'COSAR', 'TSX',
    'COASP', 'MAP', 'KMLSUPEROVERLAY', 'WEBP', 'PDF', 'MBTiles', 'CALS', 'WMTS',
    'SENTINEL2', 'MRF', 'PNM', 'DOQ1', 'DOQ2', 'MFF', 'MFF2', 'GSC',
    'FAST', 'BT', 'LAN', 'CPG', 'NDF', 'EIR', 'LCP', 'GTX',
    'LOSLAS', 'NTv2', 'ACE2', 'SNODAS', 'KRO', 'ROI_PAC', 'RRASTER', 'BYN',
    'NOAA_B', 'NSIDCbin', 'RIK', 'USGSDEM', 'GXF', 'NWT_GRD', 'NWT_GRC', 'ADRG',
    'SRP', 'SAGA', 'XYZ', 'HF2', 'CTG', 'ZMap', 'NGSGEOID', 'IRIS',
    'PRF', 'SIGDEM', 'TGA', 'STACTA', 'STACIT', 'JPEGXL', 'GDALG', 'GNMFile',
    'GNMDatabase', 'ESRI Shapefile', 'MapInfo File', 'LVBAG', 'S57', 'DGN', 'OGR_VRT', 'CSV',
    'GML', 'GPX', 'KML', 'GeoJSON', 'GeoJSONSeq', 'ESRIJSON', 'TopoJSON', 'OGR_GMT',
    'GPKG', 'SQLite', 'WAsP', 'OpenFileGDB', 'DXF', 'FlatGeobuf', 'GeoRSS', 'VFK',
    'PGDUMP', 'OSM', 'GPSBabel', 'OGR_PDS', 'EDIGEO', 'Idrisi', 'ODS', 'XLSX',
    'SXF', 'Selafin', 'JML', 'VDV', 'MVT', 'MapML', 'GTFS', 'PMTiles',
    'JSONFG', 'MiraMonVector', 'ADBC', 'AVCBin', 'AVCE00', 'AIVector', 'PAux', 'GenBin',
    'ENVI', 'EHdr', 'ISCE', 'Zarr', 'RCM', 'MiraMonRaster',
))
FIXTURES = ROOT / 'gdal4k-runtime/src/commonTest/kotlin/dev/gdal4k'
ANNOTATED = (
    'PortableRasterFilesTest', 'PortableRasterSourcesTest', 'PortableRasterTilesTest',
    'PortableRasterGridsTest', 'PortableRasterScienceTest',
    'PortableVectorFormatsTest', 'PortableVectorExchangeTest',
)
COLUMNS = ('target', 'driver', 'kind', 'source_test', 'consumer_test',
           'coverage', 'operation', 'source', 'consumer')


class Case(NamedTuple):
    source_test: str
    consumer_test: str
    coverage: str
    operation: str


# Earlier common tests predate the per-test driver descriptions. GPKG has
# independent raster and vector contracts. JPEG XL uses a separate consumer.
BASE = {
    ('MEM', 'raster'): ('DatasetApiTest.multibandWindowsAndTypes',
                        'Write two Float64 bands, read a window and resample by averaging.'),
    ('GTiff', 'raster'): ('FileTransferApiTest.directOutputKeepsRandomAccessAndCallerOwnership',
                          'Write a tiled GeoTIFF, close the source and read a window by offset.'),
    ('COG', 'raster'): ('MosaicApiTest.multiInputWarpReprojectsAndWritesDirectly',
                        'Warp two inputs into a mosaic, reopen and check pixels and EPSG:3857.'),
    ('VRT', 'raster'): ('MosaicApiTest.adjacentVirtualMosaicAndSeparateBands',
                        'Mosaic adjacent inputs and check the grid, separate bands and NoData.'),
    ('JPEGXL', 'raster'): ('GdalIntegrationTest.publicApi',
                           'Encode standalone lossless JPEG XL and compare the decoded bytes.'),
    ('PNG', 'raster'): ('PortableRasterDriverTest.pngPreservesUnsignedSamples',
                        'Reopen the image alone and compare all 256 unsigned byte values.'),
    ('JPEG', 'raster'): ('PortableRasterDriverTest.jpegPreservesGrayscaleLevelsWithinTolerance',
                         'Compare grayscale blocks at quality 100 with a tolerance of one level.'),
    ('WEBP', 'raster'): ('PortableRasterDriverTest.webpPreservesLosslessRgbChannels',
                         'Encode lossless RGB and compare the three bands independently.'),
    ('JP2OpenJPEG', 'raster'): ('PortableRasterDriverTest.jpeg2000PreservesReversibleSamples',
                                'Encode reversible JPEG 2000 and check every sample.'),
    ('GRIB', 'raster'): ('PortableRasterDriverTest.grib2PreservesWindGridAndParameterMetadata',
                         'Write a GRIB2 wind grid and verify values, geotransform, units and height.'),
    ('GPKG', 'raster'): ('PortableRasterDriverTest.geoPackagePreservesPngRasterTiles',
                         'Reopen PNG tiles as a single byte band and verify the grid and values.'),
    ('GPKG', 'vector'): ('DatasetApiTest.layersSqlAndTransactions',
                         'Commit and roll back feature edits, run SQL and copy and delete a layer.'),
    ('GeoJSON', 'vector'): ('OgrVectorApiTest.newGeometryPersistsThroughFeatureEditingAndOwnershipTransfer',
                            'Export an edited feature and verify its attribute and replacement point.'),
    ('ESRI Shapefile', 'vector'): ('FileTransferApiTest.shapefileSidecarsAndUtf8FieldsRemainPortableAfterClose',
                                   'Reopen the file set after source closure and check UTF-8 fields and geometry.'),
    ('CSV', 'vector'): ('PortableVectorDriverTest.csvRoundTripsQuotedUtf8AndWkt',
                        'Preserve quoted UTF-8 text, WKT points and integer types via the CSVT sidecar.'),
    ('FlatGeobuf', 'vector'): ('PortableVectorDriverTest.flatGeobufRoundTripsIndexedPoints',
                               'Build a spatial index and select one of two points by rectangle.'),
    ('GeoJSONSeq', 'vector'): ('PortableVectorDriverTest.geoJsonSeqRoundTripsRecordSeparatedFeatures',
                               'Check two record separators and reopen both features.'),
    ('SQLite', 'vector'): ('PortableVectorDriverTest.sqliteRoundTripsTypedFieldsAndGeometry',
                           'Check the SQLite header, integer fields, UTF-8 text and point coordinates.'),
    ('OGR_VRT', 'vector'): ('PortableVectorDriverTest.ogrVrtResolvesRelativeCsvAndBuildsPointGeometry',
                            'Build a geographic point from two columns in a sibling CSV.'),
    ('Zarr', 'array'): ('PortableArrayDriverTest.zarrPreservesChunkedInt64AndPartialUpdates',
                        'Edit exact Int64 values across compressed array chunks and reopen the array.'),
}


def catalog(directory=FIXTURES):
    """Bind each declared driver check to the immediately following Kotlin test."""
    cases = {}
    for key, (test, operation) in BASE.items():
        other = 'PublishedConsumerTest.defaultRuntimeAndJxl' if key[0] == 'JPEGXL' else test
        cases[key] = Case(test, other, 'functional', operation)
    seen = {driver for driver, _ in cases}
    for name in ANNOTATED:
        path = directory / (name + '.kt')
        lines = path.read_text(encoding='utf-8').splitlines()
        kind = 'raster' if name.startswith('PortableRaster') else 'vector'
        for i, line in enumerate(lines):
            line = line.strip()
            if line.startswith('// GDAL:') or line.startswith('// GDAL-LIMIT:'):
                if i + 1 == len(lines) or not lines[i + 1].strip().startswith('@Test'):
                    raise ValueError(f'{path}:{i+1}: driver marker without a test')
            if not line.startswith('@Test'):
                continue
            marker = re.fullmatch(r'// GDAL(-LIMIT)?: (.+?) \| (.+)', lines[i-1].strip()) if i else None
            method = re.match(r'@Test\s+fun\s+(\w+)\s*\(\)', line)
            if not marker or not method:
                raise ValueError(f'{path}:{i+1}: expected a driver marker immediately above @Test fun')
            limit, driver, operation = marker.groups()
            if driver in seen:
                raise ValueError(f'{path}:{i+1}: duplicate driver {driver}')
            seen.add(driver)
            test = name + '.' + method.group(1)
            coverage = 'rejection-only' if limit else 'functional'
            scope = 'network' if driver in ('GNMFile', 'GNMDatabase') else kind
            cases[driver, scope] = Case(test, test, coverage, operation)
    if seen != DRIVERS:
        raise ValueError(f'Driver inventory differs: missing={sorted(DRIVERS - seen)}, extra={sorted(seen - DRIVERS)}')
    for side in ('source_test', 'consumer_test'):
        if len({getattr(case, side) for case in cases.values()}) != len(cases):
            raise ValueError(f'Duplicate {side} in driver catalog')
    return cases


CATALOG = catalog()
CASES = {key: case.source_test for key, case in CATALOG.items()}


def results(directory, package, platform, hashes=None):
    cases = defaultdict(list)
    for path in directory.glob('TEST-*.xml'):
        if hashes is not None and path.name not in hashes:
            continue
        data = path.read_bytes()
        if hashes is not None and hashlib.sha256(data).hexdigest() != hashes[path.name]:
            raise ValueError(f'Consumer XML changed after the run: {path}')
        for test in ET.fromstring(data).iter('testcase'):
            name, bracket, suffix = test.get('name', '').partition('[')
            if platform == ['android']:
                # Instrumentation records the device in suite properties, with bare method names.
                if bracket:
                    continue
            elif not suffix.endswith(']') or suffix[:-1].split(', ')[:len(platform)] != platform:
                continue
            key = test.get('classname', '') + '.' + name
            if key.startswith(package + '.'):
                status = next((c.tag for c in test if c.tag in ('failure', 'error', 'skipped')), 'passed')
                cases[key[len(package) + 1:]].append(status)
    return {key: values[0] if len(values) == 1 else 'duplicate' for key, values in cases.items()}


def report(target, root=ROOT):
    platform = target.split('-')
    if target in ('js', 'wasmJs'):
        platform.append('node')
    task = platform[0] + ''.join(s.title() for s in platform[1:]) + 'Test'
    consumer = root / 'verification/results' / ('published-consumer-' + target)
    receipt = json.loads((consumer / 'result.json').read_text(encoding='utf-8'))
    browser = 'browser' in platform
    if (receipt.get('target') != platform[0] or receipt.get('browser') is not browser
            or receipt.get('compiled_only') is not False or receipt.get('result') != 'passed'
            or receipt.get('expected_missing_binary') is not False
            or not isinstance(receipt.get('junit_xml_sha256'), dict)):
        raise ValueError(f'No successful consumer execution for {target}')
    if target == 'android':
        source_dir = root / 'gdal4k-runtime/build/outputs' / ANDROID_REPORTS
        consumer_dir = consumer / ANDROID_REPORTS
    else:
        source_dir = root / 'gdal4k-runtime/build/test-results' / task
        consumer_dir = consumer / 'test-results' / task
    source = results(source_dir, 'dev.gdal4k', platform)
    published = results(consumer_dir, 'consumer', platform, receipt['junit_xml_sha256'])
    return paired_rows(target, source, published)


def paired_rows(target, source, published):
    rows = []
    for (driver, kind), case in CATALOG.items():
        rows.append((target, driver, kind, *case, source.get(case.source_test, 'missing'),
                     published.get(case.consumer_test, 'missing')))
    return rows


def check(targets, output, root=ROOT):
    writer = csv.writer(output, lineterminator='\n')
    writer.writerow(COLUMNS)
    passed = True
    for target in targets:
        rows = report(target, root)
        writer.writerows(rows)
        passed &= all(row[-2:] == ('passed', 'passed') for row in rows)
    return passed


def write_report(target, root=ROOT):
    path = root / 'verification/results' / ('published-consumer-' + target) / 'driver-checks.csv'
    with path.open('w', encoding='utf-8', newline='') as output:
        passed = check([target], output, root)
    if not passed:
        raise RuntimeError(f'Driver checks did not pass for {target}\n{path.read_text(encoding="utf-8")}')
    print(f'Paired driver checks passed for {target} ({len(CASES)} cases)')


def main(argv, output):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--list', action='store_true', help='Show the catalog without reading test results')
    parser.add_argument('targets', metavar='TARGET', nargs='*', help=', '.join(TARGETS))
    args = parser.parse_args(argv)
    if args.list:
        if args.targets:
            parser.error('--list does not accept targets')
        writer = csv.writer(output, lineterminator='\n')
        writer.writerow(COLUMNS[1:-2])
        for key, case in sorted(CATALOG.items()):
            writer.writerow((*key, *case))
        return 0
    if not args.targets or set(args.targets) - set(TARGETS):
        parser.error('Expected one or more of ' + ', '.join(TARGETS))
    return 0 if check(args.targets, output) else 1


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:], sys.stdout))
