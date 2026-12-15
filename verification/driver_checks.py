"""Compare representative default-driver cases in source and Maven consumer JUnit XML."""
import argparse
import csv
import hashlib
import json
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TARGETS = ('jvm', 'linuxX64', 'macosArm64', 'mingwX64', 'iosSimulatorArm64',
           'js', 'js-browser', 'wasmJs', 'wasmJs-browser')
# One operation per row. A driver can have multiple independent capabilities.
CASES = {
    ('MEM', 'raster'): 'DatasetApiTest.multibandWindowsAndTypes',
    ('GTiff', 'raster'): 'FileTransferApiTest.directOutputKeepsRandomAccessAndCallerOwnership',
    ('COG', 'raster'): 'MosaicApiTest.multiInputWarpReprojectsAndWritesDirectly',
    ('VRT', 'raster'): 'MosaicApiTest.adjacentVirtualMosaicAndSeparateBands',
    ('JPEGXL', 'raster'): 'GdalIntegrationTest.publicApi',
    ('PNG', 'raster'): 'PortableRasterDriverTest.pngPreservesUnsignedSamples',
    ('JPEG', 'raster'): 'PortableRasterDriverTest.jpegPreservesGrayscaleLevelsWithinTolerance',
    ('WEBP', 'raster'): 'PortableRasterDriverTest.webpPreservesLosslessRgbChannels',
    ('JP2OpenJPEG', 'raster'): 'PortableRasterDriverTest.jpeg2000PreservesReversibleSamples',
    ('GRIB', 'raster'): 'PortableRasterDriverTest.grib2PreservesWindGridAndParameterMetadata',
    ('GPKG', 'raster'): 'PortableRasterDriverTest.geoPackagePreservesPngRasterTiles',
    ('GPKG', 'vector'): 'DatasetApiTest.layersSqlAndTransactions',
    ('GeoJSON', 'vector'): 'OgrVectorApiTest.newGeometryPersistsThroughFeatureEditingAndOwnershipTransfer',
    ('ESRI Shapefile', 'vector'): 'FileTransferApiTest.shapefileSidecarsAndUtf8FieldsRemainPortableAfterClose',
    ('CSV', 'vector'): 'PortableVectorDriverTest.csvRoundTripsQuotedUtf8AndWkt',
    ('FlatGeobuf', 'vector'): 'PortableVectorDriverTest.flatGeobufRoundTripsIndexedPoints',
    ('GeoJSONSeq', 'vector'): 'PortableVectorDriverTest.geoJsonSeqRoundTripsRecordSeparatedFeatures',
    ('SQLite', 'vector'): 'PortableVectorDriverTest.sqliteRoundTripsTypedFieldsAndGeometry',
    ('OGR_VRT', 'vector'): 'PortableVectorDriverTest.ogrVrtResolvesRelativeCsvAndBuildsPointGeometry',
    ('Zarr', 'array'): 'PortableArrayDriverTest.zarrPreservesChunkedInt64AndPartialUpdates',
}


def results(directory, package, platform, hashes=None):
    cases = defaultdict(list)
    for path in directory.glob('TEST-*.xml'):
        if hashes is not None and path.name not in hashes:
            continue
        data = path.read_bytes()
        if hashes is not None and hashlib.sha256(data).hexdigest() != hashes[path.name]:
            raise ValueError(f'Consumer XML changed after the run: {path}')
        for test in ET.fromstring(data).iter('testcase'):
            name, _, suffix = test.get('name', '').partition('[')
            labels = suffix[:-1].split(', ')
            if not suffix.endswith(']') or labels[:len(platform)] != platform:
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
    source = results(root / 'gdal4k-runtime/build/test-results' / task, 'dev.gdal4k', platform)
    published = results(consumer / 'test-results' / task, 'consumer', platform, receipt['junit_xml_sha256'])
    rows = []
    for (driver, kind), test in CASES.items():
        # The standalone JPEG XL test has different inputs in the two projects.
        other = 'PublishedConsumerTest.defaultRuntimeAndJxl' if driver == 'JPEGXL' else test
        rows.append((target, driver, kind, test, other, source.get(test, 'missing'), published.get(other, 'missing')))
    return rows


def check(targets, output, root=ROOT):
    writer = csv.writer(output, lineterminator='\n')
    writer.writerow(('target', 'driver', 'kind', 'source_test', 'consumer_test', 'source', 'consumer'))
    passed = True
    for target in targets:
        rows = report(target, root)
        writer.writerows(rows)
        passed &= all(row[-2:] == ('passed', 'passed') for row in rows)
    return passed


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('targets', choices=TARGETS, nargs='+')
    args = parser.parse_args()
    sys.exit(0 if check(args.targets, sys.stdout) else 1)
