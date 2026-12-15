"""Test the Linux ARM64 cross-linked Native runtime check without a cross compiler."""
import csv
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

import driver_checks
import native_driver_checks as native


def suite(package, tests):
    count = len({name.rpartition('.')[0] for name in tests})
    lines = [f'[==========] Running {len(tests)} tests from {count} test cases.']
    for test in tests:
        lines += [f'[ RUN      ] {package}.{test}', f'[       OK ] {package}.{test} (10 ms)']
    lines += [f'[==========] {len(tests)} tests from {count} test cases ran. (20 ms total)',
              f'[  PASSED  ] {len(tests)} tests.']
    return '\n'.join(lines) + '\n'


class NativeDriverChecksTest(unittest.TestCase):
    def test_requires_complete_ordered_unique_success_markers(self):
        raw = suite('consumer', ['Example.first', 'Example.second'])
        self.assertEqual({'Example.first': 'passed', 'Example.second': 'passed'}, native.results(raw, 'consumer'))
        for bad in ('', raw + raw, raw.replace('first', 'second'), raw.replace('consumer.', 'dev.gdal4k.'),
                    raw.replace('OK ]', 'FAILED ]'), raw.replace('OK ]', 'SKIPPED ]'),
                    raw.replace('OK ] consumer.Example.first', 'OK ] consumer.Example.second'),
                    raw.replace('PASSED  ] 2', 'PASSED  ] 1'), raw.replace('Running 2', 'Running 3'),
                    raw.replace('1 test cases', '2 test cases'),
                    raw.replace('[ RUN      ] consumer.Example.first\n', '')):
            with self.subTest(output=bad), self.assertRaises(ValueError):
                native.results(bad, 'consumer')

    def test_receipt_requires_paired_catalog_and_clean_exits(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(subprocess, 'Popen') as popen, \
                patch.object(native.sys, 'stdout') as console:
            root = Path(tmp)
            source, consumer = root / 'source.kexe', root / 'consumer.kexe'
            source.write_bytes(b'source')
            consumer.write_bytes(b'published')
            directory = root / 'verification/results/native-drivers-linuxArm64'
            receipt = directory / 'result.json'
            report = directory / 'driver-checks.csv'
            cases = list(driver_checks.CATALOG.values())

            def run(published, exit_code=0):
                first = suite('dev.gdal4k', [c.source_test for c in cases])
                second = suite('consumer', [c.consumer_test for c in published])
                popen.return_value.__enter__.side_effect = [
                    Mock(stdout=io.BytesIO(first.encode()), wait=lambda: 0),
                    Mock(stdout=io.BytesIO(second.encode()), returncode=exit_code, wait=lambda: exit_code),
                ]
                native.run_checks('linuxArm64', root, source, consumer)

            run(cases)
            record = json.loads(receipt.read_bytes())
            self.assertEqual(native.sha256(source), record['source']['executable_sha256'])
            self.assertEqual(native.sha256(consumer), record['consumer']['executable_sha256'])
            self.assertEqual(native.sha256(report), record['driver_checks_sha256'])
            with report.open(encoding='utf-8') as stream:
                self.assertEqual(167, len(list(csv.DictReader(stream))))
            self.assertTrue(console.buffer.write.called)
            for role in ('source', 'consumer'):
                self.assertEqual(native.sha256(directory / (role + '.stdout')), record[role]['stdout_sha256'])
            with self.assertRaisesRegex(RuntimeError, 'Incomplete Native'):
                run(cases[:-1])
            self.assertFalse(receipt.exists())
            self.assertFalse(report.exists())
            with self.assertRaises(subprocess.CalledProcessError):
                run(cases, exit_code=1)
            self.assertFalse(receipt.exists())
