"""Test the source/consumer JUnit comparison without building GDAL."""
import csv
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

import driver_checks


class DriverChecksTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        consumer = self.root / 'verification/results/published-consumer-wasmJs-browser'
        self.source = self.root / 'gdal4k-runtime/build/test-results/wasmJsBrowserTest/TEST-source.xml'
        self.published = consumer / 'test-results/wasmJsBrowserTest/TEST-consumer.xml'
        self.receipt = consumer / 'result.json'
        for path, package in [(self.source, 'dev.gdal4k'), (self.published, 'consumer')]:
            path.parent.mkdir(parents=True)
            suite = ET.Element('testsuite')
            for test in driver_checks.CASES.values():
                if package == 'consumer' and test == 'GdalIntegrationTest.publicApi':
                    test = 'PublishedConsumerTest.defaultRuntimeAndJxl'
                name, method = test.split('.')
                ET.SubElement(suite, 'testcase', classname=f'{package}.{name}',
                              name=f'{method}[wasmJs, browser, ChromeHeadless154.0.0.0, Linux0.0.0]')
            ET.ElementTree(suite).write(path)
        self.bind_consumer_xml()

    def bind_consumer_xml(self):
        hashes = {self.published.name: hashlib.sha256(self.published.read_bytes()).hexdigest()}
        self.receipt.write_text(json.dumps(dict(target='wasmJs', result='passed', browser=True,
                                                expected_missing_binary=False, compiled_only=False,
                                                junit_xml_sha256=hashes)))

    def run_check(self, passed):
        output = io.StringIO()
        self.assertEqual(passed, driver_checks.check(['wasmJs-browser'], output, self.root))
        return list(csv.DictReader(io.StringIO(output.getvalue())))

    def test_list_describes_checks_without_claiming_a_test_result(self):
        out = io.StringIO()
        self.assertEqual(0, driver_checks.main(['--list'], out))
        rows = list(csv.DictReader(io.StringIO(out.getvalue())))
        self.assertEqual(167, len(rows))
        self.assertEqual(driver_checks.DRIVERS, {r['driver'] for r in rows})
        self.assertEqual({'ADBC', 'GNMDatabase', 'GPSBabel'},
                         {r['driver'] for r in rows if r['coverage'] == 'rejection-only'})
        self.assertNotIn('source', rows[0])
        self.assertNotIn('consumer', rows[0])

    def test_pairs_each_capability_and_the_separate_jpeg_xl_consumer(self):
        rows = self.run_check(True)
        self.assertEqual({'raster', 'vector'}, {r['kind'] for r in rows if r['driver'] == 'GPKG'})
        self.assertEqual('PublishedConsumerTest.defaultRuntimeAndJxl',
                         next(r['consumer_test'] for r in rows if r['driver'] == 'JPEGXL'))
        self.assertEqual(167, len(rows))
        self.assertEqual(166, len(driver_checks.DRIVERS))
        self.assertEqual(driver_checks.DRIVERS, {r['driver'] for r in rows})
        self.assertEqual(('source', 'consumer'), driver_checks.COLUMNS[-2:])
        self.assertTrue(all(r['operation'].strip() for r in rows))
        self.assertTrue(all(r['source_test'] == r['consumer_test'] for r in rows if r['driver'] != 'JPEGXL'))

    def test_passing_rejection_case_does_not_imply_successful_io(self):
        rows = self.run_check(True)
        self.assertEqual({'functional', 'rejection-only'}, {r['coverage'] for r in rows})
        for driver, kind, coverage in [('SNAP_TIFF', 'raster', 'functional'),
                                       ('MapInfo File', 'vector', 'functional'),
                                       ('GNMFile', 'network', 'functional'),
                                       ('GNMDatabase', 'network', 'rejection-only')]:
            with self.subTest(driver=driver):
                row = next(r for r in rows if r['driver'] == driver)
                self.assertEqual((kind, coverage), (row['kind'], row['coverage']))
                self.assertEqual(('passed', 'passed'), (row['source'], row['consumer']))
        self.assertIn('PostgreSQL', next(r['operation'] for r in rows if r['driver'] == 'GNMDatabase'))

    def test_catalog_rejects_missing_duplicate_unbound_or_mislabeled_cases(self):
        for name in driver_checks.ANNOTATED:
            fixture = name + '.kt'
            (self.root / fixture).write_bytes((driver_checks.FIXTURES / fixture).read_bytes())
        self.assertEqual(driver_checks.CATALOG, driver_checks.catalog(self.root))
        path = self.root / 'PortableRasterSourcesTest.kt'
        text = path.read_text(encoding='utf-8')
        gti = driver_checks.CASES['GTI', 'raster'].split('.')[1]
        derived = driver_checks.CASES['DERIVED', 'raster'].split('.')[1]
        for modified, error in [
            (text.replace('GDAL: GTI |', 'GDAL: UnknownName |'), 'missing=.*GTI.*extra=.*UnknownName'),
            (text.replace('GDAL: GTI |', 'GDAL: DERIVED |'), 'duplicate driver'),
            (text.replace('GDAL: GTI |', 'GDAL: GTI /'), 'expected a driver marker'),
            (text.replace(f'{gti}()', f'{derived}()'), 'Duplicate source_test'),
            (text + '\n    @Test fun untrackedFixture() = Unit\n', 'expected a driver marker'),
            (text + '\n    // GDAL: Extra | Detached marker.\n', 'driver marker without a test'),
        ]:
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, error):
                path.write_text(modified, encoding='utf-8')
                driver_checks.catalog(self.root)

    def test_missing_new_driver_case_fails_even_when_other_cases_match(self):
        suite = ET.parse(self.published).getroot()
        test = driver_checks.CASES['MapInfo File', 'vector']
        cls, name = test.split('.')
        suite.remove(next(case for case in suite if case.get('classname') == 'consumer.' + cls
                          and case.get('name').startswith(name + '[')))
        ET.ElementTree(suite).write(self.published)
        self.bind_consumer_xml()
        rows = self.run_check(False)
        self.assertEqual(['MapInfo File'], [r['driver'] for r in rows if r['consumer'] == 'missing'])

    def test_other_platform_and_missing_xml_cannot_fill_the_pair(self):
        self.published.write_text(self.published.read_text().replace('wasmJs, browser', 'wasmJs, node'))
        self.bind_consumer_xml()
        self.assertTrue(all(row['consumer'] == 'missing' for row in self.run_check(False)))
        self.source.unlink()
        self.assertTrue(all(row['source'] == 'missing' for row in self.run_check(False)))

    def test_android_requires_instrumentation_results_and_current_consumer_hashes(self):
        consumer = self.root / 'verification/results/published-consumer-android'
        source_dir = self.root / 'gdal4k-runtime/build/outputs' / driver_checks.ANDROID_REPORTS
        device_dir = consumer / driver_checks.ANDROID_REPORTS
        for original, directory in [(self.source, source_dir), (self.published, device_dir)]:
            directory.mkdir(parents=True)
            suite = ET.parse(original)
            for test in suite.iter('testcase'):
                test.set('name', test.get('name').split('[')[0])
            suite.write(directory / 'TEST-device.xml')
        published = device_dir / 'TEST-device.xml'
        receipt = json.loads(self.receipt.read_text())
        receipt.update(target='android', browser=False,
                       junit_xml_sha256={published.name: hashlib.sha256(published.read_bytes()).hexdigest()})
        (consumer / 'result.json').write_text(json.dumps(receipt))
        (device_dir / 'TEST-old.xml').write_bytes(published.read_bytes())
        self.assertTrue(driver_checks.check(['android'], io.StringIO(), self.root))
        (source_dir / 'TEST-device.xml').write_bytes(self.source.read_bytes())
        self.assertFalse(driver_checks.check(['android'], io.StringIO(), self.root))
        published.write_text('<testsuite/>')
        with self.assertRaisesRegex(ValueError, 'XML changed'):
            driver_checks.check(['android'], io.StringIO(), self.root)

    def test_old_reports_do_not_supply_missing_tests_and_modified_reports_fail(self):
        self.published.with_name('TEST-old.xml').write_bytes(self.published.read_bytes())
        self.published.write_text('<testsuite/>')
        with self.assertRaisesRegex(ValueError, 'XML changed'):
            self.run_check(False)
        self.bind_consumer_xml()
        self.assertTrue(all(row['consumer'] == 'missing' for row in self.run_check(False)))

    def test_skips_duplicates_and_failures_are_visible(self):
        suite = ET.parse(self.source).getroot()
        for case, problem in zip(suite, ('skipped', 'failure', 'error')):
            ET.SubElement(case, problem)
        suite.append(suite[-1])
        ET.ElementTree(suite).write(self.source)
        self.assertEqual({'skipped', 'failure', 'error', 'duplicate', 'passed'},
                         {row['source'] for row in self.run_check(False)})

    def test_invalid_consumer_receipt_is_rejected_even_with_passing_xml(self):
        receipt = json.loads(self.receipt.read_text())
        for key, value in [('result', 'failed'), ('target', 'js'), ('browser', False),
                           ('expected_missing_binary', True), ('compiled_only', True), ('junit_xml_sha256', None)]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.receipt.write_text(json.dumps({**receipt, key: value}))
                self.run_check(False)
