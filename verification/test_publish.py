"""Offline release lifecycle checks; no credentials or remote publication required."""
import contextlib
import io
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
import unittest
import zipfile
from unittest.mock import patch
from urllib.error import HTTPError

from central_release import CentralRelease
from publication_versions import expected_coordinates, validate_versions

ROOT = Path(__file__).resolve().parent
ENV = {'MAVEN_CENTRAL_USERNAME': 'fixture-user', 'MAVEN_CENTRAL_PASSWORD': 'fixture-password',
       'SIGNING_KEY': 'fixture-key'}


class CentralLifecycleTest(unittest.TestCase):
    def setUp(self):
        self.release = CentralRelease('dev.tronto.gdal4k', 'fixture-user', 'fixture-password')

    def responses(self, states):
        return [json.dumps({'repositories': [{'key': 'current'}]}), '',
                json.dumps({'repositories': [
                    {'key': 'old', 'portal_deployment_id': 'old-id'},
                    {'key': 'current', 'portal_deployment_id': 'current-id'}]})] + [
                    json.dumps({'deploymentId': 'current-id', 'deploymentState': state}) for state in states]

    def test_waits_for_current_deployment_to_be_published(self):
        with patch.object(self.release, 'request', side_effect=self.responses(['VALIDATING', 'VALIDATED', 'PUBLISHING', 'PUBLISHED'])) as request, patch('central_release.time.sleep'):
            self.assertEqual(self.release.finalize(), 'current-id')
        self.assertIn('publishing_type=automatic', request.call_args_list[1].args[1])
        self.assertTrue(all('id=current-id' in c.args[1] for c in request.call_args_list[3:]))

    def test_validation_failure_is_not_success(self):
        with patch.object(self.release, 'request', side_effect=self.responses(['FAILED'])):
            with self.assertRaisesRegex(RuntimeError, 'failed'):
                self.release.finalize()

    def test_transfer_failure_is_not_retried(self):
        responses = self.responses([])[:1] + [RuntimeError('transfer failed')]
        with patch.object(self.release, 'request', side_effect=responses) as request:
            with self.assertRaisesRegex(RuntimeError, 'transfer failed'):
                self.release.finalize()
        self.assertEqual(request.call_count, 2)

    def test_ambiguous_staging_does_not_release(self):
        with patch.object(self.release, 'request', return_value=json.dumps({'repositories': [{'key': 'a'}, {'key': 'b'}]})) as request:
            with self.assertRaisesRegex(RuntimeError, 'exactly one'):
                self.release.finalize()
        self.assertEqual(request.call_count, 1)

    def test_timeout_is_not_success(self):
        with patch.object(self.release, 'request', side_effect=self.responses([])[:2]):
            with self.assertRaisesRegex(RuntimeError, 'timed out'):
                self.release.finalize(timeout=0)

    def test_response_must_match_deployment(self):
        responses = self.responses([]) + [json.dumps({'deploymentId': 'old-id', 'deploymentState': 'PUBLISHED'})]
        with patch.object(self.release, 'request', side_effect=responses):
            with self.assertRaisesRegex(RuntimeError, 'different deployment'):
                self.release.finalize()

    def test_http_error_does_not_leak_credentials_or_retry(self):
        with patch('central_release.urlopen', side_effect=HTTPError('https://fixture', 401, 'fixture-password', {}, None)) as request:
            with self.assertRaisesRegex(RuntimeError, 'HTTP 401') as error:
                self.release.request('POST', 'https://fixture')
        self.assertNotIn('fixture-password', str(error.exception))
        self.assertEqual(request.call_count, 1)

    def test_request_authentication_and_redaction(self):
        with patch('central_release.urlopen') as request:
            request.return_value.__enter__.return_value.read.return_value = b'{}'
            self.assertEqual(self.release.request('POST', 'https://fixture'), '{}')
        actual = request.call_args.args[0]
        self.assertEqual(actual.get_header('Authorization'), 'Bearer ' + self.release.authorization)
        self.assertEqual(actual.method, 'POST')
        self.assertNotIn('fixture-password', self.release.redact('error fixture-password'))


class PublisherRoutingTest(unittest.TestCase):
    def run_publisher(self, version='0.1.0', target='mavenCentral', local=False, fail_upload=False,
                      missing_key=False, wrong_binary_version=False, kar_defect=None):
        coordinates = expected_coordinates()
        with tempfile.TemporaryDirectory() as temporary:
            repo = Path(temporary) / 'repo'
            destination = Path(temporary) / 'destination'
            for coordinate in coordinates:
                published_version = version
                if wrong_binary_version and coordinate == 'gdal4k-engine':
                    published_version = '0.2.0'
                directory = repo / 'dev/tronto/gdal4k' / coordinate / published_version
                directory.mkdir(parents=True)
                (directory / f'{coordinate}-{published_version}.pom').write_text(
                    '<project xmlns="http://maven.apache.org/POM/4.0.0"><groupId>dev.tronto.gdal4k</groupId>' +
                    f'<artifactId>{coordinate}</artifactId><version>{published_version}</version></project>')
                prefix = f'{coordinate}-{published_version}'
                if coordinate == 'gdal4k':
                    if kar_defect != 'missing-archive':
                        (directory / f'{prefix}.kar.xz').write_bytes(b'compressed Kotlin Archive')
                    if kar_defect != 'missing-metadata':
                        metadata = {'variants': [{'files': [{'url': f'{prefix}.kar.xz'}]}]}
                        (directory / f'{prefix}.module').write_text(json.dumps(metadata))
                    (directory / f'{prefix}-sources.jar').write_bytes(b'sources')
                    (directory / f'{prefix}-kotlin-tooling-metadata.json').write_text('{}')
                    (directory / f'{prefix}.kar.xz.sha256').write_text('ignored')
                    (directory / f'{prefix}.kar.xz.asc').write_text('ignored')
                    (directory / f'{prefix}.xz').write_text('unrelated')
                else:
                    extension = {'gdal4k-android': 'aar', 'gdal4k-runtime-js': 'klib'}.get(coordinate, 'jar')
                    (directory / f'{prefix}.{extension}').write_bytes(b'fixture')
            arguments = ['publish.py', '--repo', str(repo)]
            if local:
                arguments += ['--destination', str(destination)]
            events = self.events = []

            def upload(command, **kwargs):
                events.append('upload')
                if fail_upload:
                    raise subprocess.CalledProcessError(1, ['fixture-gradle'])
                project = Path(command[command.index('-p') + 1])
                items = json.loads((project / 'artifacts.json').read_text())
                self.artifacts = {item['coordinate'][1]: item['artifacts'] for item in items}
                if local:
                    self.stage_api(destination, version, kar_defect)

            def finalize():
                events.append('finalize')
                return 'fixture-deployment'

            environment = {**ENV, 'PUBLISH_TARGET': target}
            if missing_key:
                del environment['SIGNING_KEY']
            with patch.dict(os.environ, environment, clear=True), patch('sys.argv', arguments), patch('subprocess.run', side_effect=upload), patch.object(CentralRelease, 'finalize', side_effect=finalize), contextlib.redirect_stdout(io.StringIO()):
                runpy.run_path(str(ROOT / 'publish.py'), run_name='__main__')
            return events

    def stage_api(self, destination, version, defect):
        directory = destination / 'dev/tronto/gdal4k/gdal4k' / version
        directory.mkdir(parents=True)
        published = version.replace('SNAPSHOT', '20260701.120000-2')
        snapshots = []
        for artifact in self.artifacts['gdal4k']:
            if artifact['classifier']:
                continue
            extension = artifact['extension']
            output = directory / f'gdal4k-{published}.{extension}'
            shutil.copyfile(artifact['file'], output)
            if extension == defect:
                output.write_bytes(b'damaged upload')
            if defect == 'snapshot' and extension == 'kar.xz':
                extension = 'xz'
            snapshots.append(f'<snapshotVersion><extension>{extension}</extension><value>{published}</value></snapshotVersion>')
        if version.endswith('SNAPSHOT'):
            (directory / 'maven-metadata.xml').write_text(
                '<metadata><versioning><snapshotVersions>' + ''.join(snapshots) +
                '</snapshotVersions></versioning></metadata>')

    def test_kar_and_platform_artifacts_retain_maven_extensions_and_classifiers(self):
        for options in [{}, {'local': True, 'version': '0.1.0-SNAPSHOT'}]:
            with self.subTest(options=options):
                self.run_publisher(**options)
                self.assertCountEqual(
                    [(item['extension'], item['classifier']) for item in self.artifacts['gdal4k']],
                    [('kar.xz', ''), ('module', ''), ('jar', 'sources'), ('json', 'kotlin-tooling-metadata')])
                for module, extension in [('gdal4k-jvm', 'jar'), ('gdal4k-android', 'aar'), ('gdal4k-runtime-js', 'klib')]:
                    self.assertEqual(self.artifacts[module][0]['extension'], extension)

    def test_missing_kar_or_metadata_fails_before_upload_even_with_sources(self):
        for defect in ['missing-archive', 'missing-metadata']:
            with self.subTest(defect=defect):
                with self.assertRaisesRegex(SystemExit, 'Missing tested Kotlin Archive'):
                    self.run_publisher(kar_defect=defect)
                self.assertEqual(self.events, [])

    def test_kar_roundtrip_rejects_damaged_archive_metadata_or_wrong_snapshot_extension(self):
        for defect in ['kar.xz', 'module', 'snapshot']:
            with self.subTest(defect=defect), self.assertRaisesRegex(SystemExit, 'Kotlin Archive'):
                self.run_publisher(version='0.1.0-SNAPSHOT', local=True, kar_defect=defect)

    def test_release_upload_finishes_before_finalization(self):
        self.assertEqual(self.run_publisher(), ['upload', 'finalize'])

    def test_snapshot_github_and_local_never_finalize(self):
        for options in [{'version': '0.1.0-SNAPSHOT'}, {'target': 'githubPackages'}, {'local': True}]:
            with self.subTest(options=options):
                self.assertEqual(self.run_publisher(**options, missing_key=True), ['upload'])

    def test_failed_upload_never_finalizes(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_publisher(fail_upload=True)
        self.assertEqual(self.events, ['upload'])

    def test_missing_release_key_fails_before_upload(self):
        with self.assertRaisesRegex(ValueError, 'SIGNING_KEY'):
            self.run_publisher(missing_key=True)
        self.assertEqual(self.events, [])

    def test_incompatible_binary_version_fails_before_upload(self):
        with self.assertRaisesRegex(ValueError, 'Unexpected coordinate version'):
            self.run_publisher(wrong_binary_version=True)
        self.assertEqual(self.events, [])


class PublicationVersionsTest(unittest.TestCase):
    def test_mixed_snapshot_and_release_are_rejected(self):
        items = [{'coordinate': ['dev.tronto.gdal4k', 'gdal4k', '0.1.0-SNAPSHOT']},
                 {'coordinate': ['dev.tronto.gdal4k', 'gdal4k-engine', '0.1.0']}]
        with self.assertRaisesRegex(ValueError, 'Unexpected coordinate version'):
            validate_versions(items)


class OptionalBinariesTest(unittest.TestCase):
    def check_repository(self, defect=None):
        with tempfile.TemporaryDirectory() as temporary:
            repo = Path(temporary)
            for module in ['gdal4k', 'gdal4k-runtime']:
                directory = repo/'dev/tronto/gdal4k'/module/'0.1.0-SNAPSHOT'
                directory.mkdir(parents=True)
                dependency = ''
                if defect == 'pom' and module == 'gdal4k-runtime':
                    dependency = '<dependencies><dependency><groupId>dev.tronto.gdal4k</groupId><artifactId>gdal4k-engine</artifactId></dependency></dependencies>'
                (directory/(module+'.pom')).write_text(
                    '<project xmlns="http://maven.apache.org/POM/4.0.0"><groupId>dev.tronto.gdal4k</groupId>'+
                    '<artifactId>'+module+'</artifactId><version>0.1.0-SNAPSHOT</version>'+dependency+'</project>')
                metadata = {'variants': []}
                if defect == 'metadata' and module == 'gdal4k-runtime':
                    metadata['variants'] = [{'dependencies': [{'group': 'dev.tronto.gdal4k', 'module': 'gdal4k-engine-android-arm64'}]}]
                (directory/(module+'.module')).write_text(json.dumps(metadata))
                with zipfile.ZipFile(directory/(module+'.klib'), 'w') as archive:
                    archive.writestr('default/manifest', 'fixture')
                    if defect == 'payload' and module == 'gdal4k-runtime':
                        archive.writestr('default/targets/macos_arm64/included/libgdal4k.a', b'fixture')
            with patch('sys.argv', ['check-optional-binaries.py', '--repo', str(repo), '--partial']), contextlib.redirect_stdout(io.StringIO()):
                runpy.run_path(str(ROOT/'check-optional-binaries.py'), run_name='__main__')

    def test_library_without_payload_or_engine_dependency(self):
        self.check_repository()

    def test_implicit_engine_pom_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, 'implicit engine'):
            self.check_repository('pom')

    def test_implicit_engine_metadata_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, 'implicit engine'):
            self.check_repository('metadata')

    def test_engine_embedded_in_library_klib_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, 'engine payload'):
            self.check_repository('payload')


if __name__ == '__main__':
    unittest.main()
