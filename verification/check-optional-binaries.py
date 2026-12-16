#!/usr/bin/env python3
"""Reject engine payloads and implicit engine dependencies on every library target."""
import argparse
import hashlib
import io
import json
import lzma
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile
from publication_versions import expected_coordinates, is_binary_module, kotlin_version, validate_versions

API_PLATFORMS = {
    'linuxX64', 'linuxArm64', 'macosArm64', 'mingwX64',
    'iosArm64', 'iosSimulatorArm64', 'js', 'wasmJs',
}


def check_kar(artifact, archive, version):
    entries = set(archive.namelist())
    required = {'manifest.json', 'metadata/kotlin-project-structure-metadata.json',
                'metadata/commonMain/default/manifest'}
    manifests = {f'platform/{platform}/default/manifest' for platform in API_PLATFORMS}
    missing = (required | manifests) - entries
    if missing:
        raise RuntimeError(f'Incomplete API Kotlin Archive: {sorted(missing)}')
    compiler = 'compiler_version=' + kotlin_version()
    for manifest in manifests:
        if compiler not in archive.read(manifest).decode().splitlines():
            raise RuntimeError('Unexpected Kotlin compiler in ' + manifest)

    metadata = artifact.with_name(artifact.name.removesuffix('.kar.xz') + '.module')
    digest = hashlib.sha256(artifact.read_bytes()).hexdigest()
    variants = {v['name']: v for v in json.loads(metadata.read_text())['variants']}
    expected = {t + 'ApiElements-published' for t in API_PLATFORMS | {'metadata'}}
    expected.update({'jsRuntimeElements-published', 'wasmJsRuntimeElements-published'})
    for name in expected:
        files = variants.get(name, {}).get('files', [])
        # The logical URL retains -SNAPSHOT for timestamped Maven uploads.
        if len(files) != 1 or files[0].get('url') != f'gdal4k-{version}.kar.xz' or files[0].get('sha256') != digest:
            raise RuntimeError(f'Kotlin Archive does not match Gradle metadata for {name}: {artifact}')


p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--repo', type=Path, required=True)
p.add_argument('--partial', action='store_true', help='Check a local publication subset')
a = p.parse_args()
base = a.repo.resolve()/'dev/tronto/gdal4k'
items = []
checked = 0
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
for directory in sorted(base.iterdir()):
    poms = list(directory.glob('*/*.pom'))
    if len(poms) != 1:
        raise RuntimeError('Expected one tested coordinate version: '+str(directory))
    xml = ET.parse(poms[0])
    coordinate = [xml.findtext('m:'+key, namespaces=ns) for key in ['groupId', 'artifactId', 'version']]
    items.append({'coordinate': coordinate})
    if is_binary_module(directory.name):
        continue
    if directory.name == 'gdal4k' and not a.partial:
        if len(list(directory.glob('*/*.kar.xz'))) != 1:
            raise RuntimeError('Expected one API Kotlin Archive')
    for dependency in xml.findall('.//m:dependency', ns):
        if dependency.findtext('m:groupId', namespaces=ns) != 'dev.tronto.gdal4k':
            continue
        module = dependency.findtext('m:artifactId', namespaces=ns)
        if is_binary_module(module):
            raise RuntimeError('Library POM includes an implicit engine: '+str(poms[0]))
        if module not in expected_coordinates():
            raise RuntimeError('Unknown library dependency in POM: ' + module)
    for metadata in directory.glob('*/*.module'):
        for variant in json.loads(metadata.read_text())['variants']:
            for dependency in variant.get('dependencies', []):
                if dependency['group'] == 'dev.tronto.gdal4k' and is_binary_module(dependency['module']):
                    raise RuntimeError('Library Gradle metadata includes an implicit engine: '+str(metadata))
    for artifact in directory.glob('*/*'):
        kar = artifact.name.endswith('.kar.xz')
        if not kar and artifact.suffix not in {'.jar', '.klib', '.aar'}:
            continue
        source = io.BytesIO(lzma.decompress(artifact.read_bytes())) if kar else artifact
        with zipfile.ZipFile(source) as archive:
            if kar:
                check_kar(artifact, archive, coordinate[2])
            if any(name.endswith(('.a', '.so', '.dylib', '.dll', '.wasm')) or name.rsplit('/', 1)[-1] in {'gdal4k.mjs', 'gdal4k-worker.mjs', 'gdal4k-data.wasm'} for name in archive.namelist()):
                raise RuntimeError('Library artifact contains an engine payload: '+str(artifact))
        checked += 1
validate_versions(items)
if not a.partial and {item['coordinate'][1] for item in items} != expected_coordinates():
    raise RuntimeError('Incomplete or unexpected complete Maven repository')
print(f'Checked {checked} library archives: no engine payload or implicit binary dependency on any target.')
