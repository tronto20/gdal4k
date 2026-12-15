"""Pair the two cross-linked Kotlin/Native test runs on the Linux ARM64 host."""
import csv
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

import driver_checks


def results(text, package):
    """Require a complete GTest run with one matching OK after each RUN."""
    markers = [line for line in text.splitlines() if line.startswith('[') and not line.startswith('[----------]')]
    start = re.fullmatch(r'\[==========\] Running (\d+) tests from (\d+) test cases\.', markers[0]) if markers else None
    if not start or len(markers) != 2 * int(start[1]) + 3 or int(start[1]) == 0 or int(start[2]) == 0:
        raise ValueError('Missing or incomplete Native test output')
    count, suites = start.groups()
    if (not re.fullmatch(rf'\[==========\] {count} tests from {suites} test cases ran\. \(\d+ ms total\)', markers[-2])
            or markers[-1] != f'[  PASSED  ] {count} tests.'):
        raise ValueError('Native test totals do not match')
    passed = {}
    for run, ok in zip(markers[1:-2:2], markers[2:-2:2]):
        case = re.fullmatch(r'\[ RUN      \] (\S+)', run)
        result = re.fullmatch(r'\[       OK \] (\S+) \(\d+ ms\)', ok)
        if not case or not result or case[1] != result[1] or not case[1].startswith(package + '.'):
            raise ValueError(f'Unexpected or unsuccessful Native test: {run} / {ok}')
        name = case[1][len(package) + 1:]
        if name in passed:
            raise ValueError(f'Duplicate Native test: {case[1]}')
        passed[name] = 'passed'
    if len({name.rpartition('.')[0] for name in passed}) != int(suites):
        raise ValueError('Native test suite count does not match')
    return passed


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def run_checks(target, root, source, consumer):
    directory = root / 'verification/results' / ('native-drivers-' + target)
    directory.mkdir(parents=True, exist_ok=True)
    receipt = directory / 'result.json'
    report = directory / 'driver-checks.csv'
    for path in (receipt, report, directory / 'source.stdout', directory / 'consumer.stdout'):
        path.unlink(missing_ok=True)
    evidence = {'target': target}

    def execute(role, binary, package):
        before = sha256(binary)
        log = directory / (role + '.stdout')
        with log.open('wb') as output, subprocess.Popen(
                [binary, '--ktest_logger=GTEST'], cwd=root, stdout=subprocess.PIPE) as process:
            for line in process.stdout:
                output.write(line)
                sys.stdout.buffer.write(line)
                sys.stdout.buffer.flush()
            if process.wait() != 0:
                raise subprocess.CalledProcessError(process.returncode, process.args)
        if sha256(binary) != before:
            raise RuntimeError(f'Native executable changed during execution: {binary}')
        passed = results(log.read_text(encoding='utf-8'), package)
        evidence[role] = dict(executable=binary.relative_to(root).as_posix(), executable_sha256=before,
                              stdout_sha256=sha256(log), tests=len(passed))
        return passed

    source_cases = execute('source', source, 'dev.gdal4k')
    consumer_cases = execute('consumer', consumer, 'consumer')
    rows = driver_checks.paired_rows(target, source_cases, consumer_cases)
    missing = [row[1] for row in rows if row[-2:] != ('passed', 'passed')]
    if not rows or missing:
        raise RuntimeError(f'Incomplete Native driver checks for {target}: {missing}')
    with report.open('w', encoding='utf-8', newline='') as output:
        writer = csv.writer(output, lineterminator='\n')
        writer.writerow(driver_checks.COLUMNS)
        writer.writerows(rows)
    evidence.update(result='passed', cases=len(rows), driver_checks_sha256=sha256(report))
    receipt.write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print(f'Paired driver checks passed for {target} ({len(rows)} cases)')


if __name__ == '__main__':
    run_checks('linuxArm64', driver_checks.ROOT, Path(sys.argv[1]), Path(sys.argv[2]))
