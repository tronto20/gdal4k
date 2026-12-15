"""Test API Kotlin Archive publication independently of the platform engine builds."""
import contextlib
import hashlib
import io
import json
import lzma
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from publication_versions import (
    expected_coordinates, kotlin_version, library_publication_tasks, library_target_coordinates,
)

ROOT = Path(__file__).resolve().parent
TARGETS = ('linuxArm64', 'linuxX64', 'mingwX64', 'macosArm64', 'iosArm64', 'iosSimulatorArm64', 'js', 'wasmJs')


class KotlinArchiveTest(unittest.TestCase):
    def test_producer_and_consumer_use_the_same_compiler(self):
        toolchains = runpy.run_path(str(ROOT.parent / 'gdal4k-engine/tools/toolchains.py'))
        self.assertEqual(kotlin_version(), toolchains['KOTLIN_VERSION'])

    def test_publications_keep_runtime_and_engine_platform_artifacts(self):
        coordinates = expected_coordinates()
        self.assertEqual(24, len(coordinates))
        for target in TARGETS:
            suffix = 'wasm-js' if target == 'wasmJs' else target.lower()
            self.assertEqual(['gdal4k-runtime-' + suffix], library_target_coordinates(target))
            self.assertNotIn('gdal4k-' + suffix, coordinates)
            tasks = library_publication_tasks(target)
            title = target[0].upper() + target[1:]
            self.assertIn(':gdal4k:publishKotlinMultiplatformPublicationToMavenLocal', tasks)
            self.assertIn(f':gdal4k-runtime:publish{title}PublicationToMavenLocal', tasks)
            self.assertNotIn(f':gdal4k:publish{title}PublicationToMavenLocal', tasks)
        for target in ['jvm', 'android']:
            self.assertIn('gdal4k-' + target, library_target_coordinates(target))

    def check_api(self, defect=None):
        with tempfile.TemporaryDirectory() as temporary:
            version = '0.1.0-SNAPSHOT'
            directory = Path(temporary) / 'dev/tronto/gdal4k/gdal4k' / version
            directory.mkdir(parents=True)
            prefix = 'gdal4k-' + version
            (directory / (prefix + '.pom')).write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0"><groupId>dev.tronto.gdal4k</groupId>'
                f'<artifactId>gdal4k</artifactId><version>{version}</version><packaging>kar.xz</packaging></project>')
            if defect == 'pom':
                runtime = directory.parents[1] / 'gdal4k-runtime-js' / version
                runtime.mkdir(parents=True)
                (runtime / 'runtime.pom').write_text(
                    '<project xmlns="http://maven.apache.org/POM/4.0.0"><groupId>dev.tronto.gdal4k</groupId>'
                    f'<artifactId>gdal4k-runtime-js</artifactId><version>{version}</version>'
                    '<dependencies><dependency><groupId>dev.tronto.gdal4k</groupId>'
                    '<artifactId>gdal4k-js</artifactId></dependency></dependencies></project>')
            raw = io.BytesIO()
            with zipfile.ZipFile(raw, 'w') as archive:
                archive.writestr('manifest.json', '{"version":"1.0"}')
                archive.writestr('metadata/kotlin-project-structure-metadata.json', '{}')
                archive.writestr('metadata/commonMain/default/manifest', 'metadata')
                for target in TARGETS:
                    if defect == 'missing' and target == 'iosSimulatorArm64':
                        continue
                    compiler = '2.4.0' if defect == 'old' and target == 'js' else kotlin_version()
                    archive.writestr(f'platform/{target}/default/manifest', 'compiler_version=' + compiler)
                if defect == 'payload':
                    archive.writestr('resources/js/gdal4k.wasm', 'unexpected')
            data = lzma.compress(raw.getvalue())
            (directory / (prefix + '.kar.xz')).write_bytes(data)
            variants = []
            for name in [t + 'ApiElements' for t in (*TARGETS, 'metadata')] + ['jsRuntimeElements', 'wasmJsRuntimeElements']:
                if defect == 'variant' and name == 'jsRuntimeElements':
                    continue
                digest = 'wrong' if defect == 'hash' else hashlib.sha256(data).hexdigest()
                variants.append(dict(name=name + '-published', files=[dict(url=prefix + '.kar.xz', sha256=digest)]))
            (directory / (prefix + '.module')).write_text(json.dumps(dict(variants=variants)))
            with patch('sys.argv', ['check-optional-binaries.py', '--repo', temporary, '--partial']), contextlib.redirect_stdout(io.StringIO()):
                runpy.run_path(str(ROOT / 'check-optional-binaries.py'), run_name='__main__')

    def test_complete_api(self):
        self.check_api()

    def test_damaged_or_mixed_publications_fail(self):
        for defect, expected in [('missing', 'iosSimulatorArm64'), ('old', 'compiler'), ('variant', 'jsRuntime'),
                                 ('hash', 'Gradle metadata'), ('payload', 'engine payload'), ('pom', 'Unknown library')]:
            with self.subTest(defect=defect), self.assertRaisesRegex(RuntimeError, expected):
                self.check_api(defect)
