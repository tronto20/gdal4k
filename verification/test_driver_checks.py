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

    def test_pairs_each_capability_and_the_separate_jpeg_xl_consumer(self):
        rows = self.run_check(True)
        self.assertEqual({'raster', 'vector'}, {r['kind'] for r in rows if r['driver'] == 'GPKG'})
        self.assertEqual('PublishedConsumerTest.defaultRuntimeAndJxl',
                         next(r['consumer_test'] for r in rows if r['driver'] == 'JPEGXL'))

    def test_other_platform_and_missing_xml_cannot_fill_the_pair(self):
        self.published.write_text(self.published.read_text().replace('wasmJs, browser', 'wasmJs, node'))
        self.bind_consumer_xml()
        self.assertTrue(all(row['consumer'] == 'missing' for row in self.run_check(False)))
        self.source.unlink()
        self.assertTrue(all(row['source'] == 'missing' for row in self.run_check(False)))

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
