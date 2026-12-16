"""Coordinate and payload policy for independently selected GDAL engine publications."""
import hashlib
from pathlib import Path
import tomllib
import xml.etree.ElementTree as ET
import zipfile

LIBRARY_TARGETS = ['jvm','android','js','wasm-js','macosarm64','linuxx64','linuxarm64','mingwx64','iosarm64','iossimulatorarm64']
ENGINE_COORDINATES = {
    'js': 'gdal4k-engine-js',
    'wasm-js': 'gdal4k-engine-wasm-js',
    'macosarm64': 'gdal4k-engine-native-macos-arm64',
    'linuxx64': 'gdal4k-engine-native-linux-x64-gnu',
    'linuxarm64': 'gdal4k-engine-native-linux-arm64-gnu',
    'mingwx64': 'gdal4k-engine-native-mingw-x64',
    'iosarm64': 'gdal4k-engine-native-ios-arm64',
    'iossimulatorarm64': 'gdal4k-engine-native-ios-simulator-arm64',
}
ENGINE_TARGETS = list(ENGINE_COORDINATES)
ANDROID_ENGINE = 'gdal4k-engine-android-arm64'


def native_archive_sha256(klib):
    """Hash the actual static library that a consumer will link."""
    with zipfile.ZipFile(klib) as archive:
        members = [n for n in archive.namelist() if n.endswith('/included/libgdal4k.a')]
        if len(members) != 1 or b'libraryPaths=' in archive.read('default/manifest'):
            raise ValueError(f'Expected one self-contained native archive in {klib}')
        with archive.open(members[0]) as file:
            return hashlib.file_digest(file, 'sha256').hexdigest()


def is_binary_module(module):
    return module == 'gdal4k-engine' or module.startswith('gdal4k-engine-')


def kotlin_version():
    with (Path(__file__).resolve().parents[1] / 'gradle/libs.versions.toml').open('rb') as catalog:
        return tomllib.load(catalog)['versions']['kotlin']


def library_target_modules(target):
    # The API's JS, Wasm and Native KLIBs live inside the root Kotlin Archive.
    suffix = target.lower().replace('wasmjs', 'wasm-js')
    if suffix not in LIBRARY_TARGETS:
        raise ValueError('Unknown library target ' + target)
    modules = ['gdal4k-runtime']
    if suffix in ('jvm', 'android'):
        modules.append('gdal4k')
    return modules


def library_target_coordinates(target):
    suffix = target.lower().replace('wasmjs', 'wasm-js')
    return [module + '-' + suffix for module in library_target_modules(target)]


def library_publication_tasks(target):
    title = target[0].upper() + target[1:]
    tasks = [f':{m}:publishKotlinMultiplatformPublicationToMavenLocal' for m in ('gdal4k', 'gdal4k-runtime')]
    tasks += [f':{m}:publish{title}PublicationToMavenLocal' for m in library_target_modules(target)]
    return tasks


def expected_coordinates():
    targets = {m for t in LIBRARY_TARGETS for m in library_target_coordinates(t)}
    return {'gdal4k', 'gdal4k-runtime', 'gdal4k-engine', ANDROID_ENGINE} | targets | set(ENGINE_COORDINATES.values())


def library_version_from_repo(repo):
    poms = list((repo/'dev/tronto/gdal4k/gdal4k').glob('*/*.pom'))
    if len(poms) != 1:
        raise ValueError('Expected exactly one tested gdal4k library version in '+str(repo))
    version = ET.parse(poms[0]).findtext('{http://maven.apache.org/POM/4.0.0}version')
    if not version:
        raise ValueError('Missing gdal4k library version')
    return version


def validate_versions(items):
    library_versions = [item['coordinate'][2] for item in items if item['coordinate'][1] == 'gdal4k']
    if len(library_versions) != 1:
        raise ValueError('Expected exactly one gdal4k root coordinate')
    library_version = library_versions[0]
    for item in items:
        group, module, version = item['coordinate']
        expected = library_version
        if group != 'dev.tronto.gdal4k' or version != expected:
            raise ValueError(f'Unexpected coordinate version: {group}:{module}:{version}; expected {expected}')
    return library_version
