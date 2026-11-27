#!/usr/bin/env python3
"""Summarize Maven Surefire XML into target/acceptance-report.md."""
from pathlib import Path
import xml.etree.ElementTree as ET
from datetime import datetime

root = Path(__file__).resolve().parents[1]
report_dir = root / "target" / "surefire-reports"
out = root / "target" / "acceptance-report.md"
files = sorted(report_dir.glob("TEST-*.xml")) if report_dir.exists() else []

rows = []
for path in files:
    try:
        suite = ET.parse(path).getroot()
        rows.append((path.name.removeprefix("TEST-").removesuffix(".xml"),
                     int(suite.attrib.get("tests", 0)),
                     int(suite.attrib.get("failures", 0)),
                     int(suite.attrib.get("errors", 0)),
                     int(suite.attrib.get("skipped", 0))))
    except (ET.ParseError, OSError, ValueError):
        rows.append((path.name, 0, 0, 1, 0))

tests = sum(r[1] for r in rows)
failures = sum(r[2] for r in rows)
errors = sum(r[3] for r in rows)
skipped = sum(r[4] for r in rows)
passed = tests - failures - errors - skipped

lines = [
    "# Maker-Checker automated test report", "",
    f"Generated: {datetime.now().astimezone().isoformat(timespec='seconds')}", "",
    "> This report summarizes Maven Surefire test execution. A passing test suite is not, by itself, proof that all 26 FSD acceptance scenarios are covered. See `docs/FSD_ACCEPTANCE_MATRIX.md` for scenario-level coverage notes.", "",
    "## Summary", "",
    "| Metric | Count |", "|---|---:|",
    f"| Test suites with XML reports | {len(rows)} |",
    f"| Test cases | {tests} |",
    f"| Passed | {passed} |",
    f"| Failed | {failures} |",
    f"| Errors | {errors} |",
    f"| Skipped | {skipped} |", "",
    "## Per-class results", "",
    "| Test class | Tests | Failures | Errors | Skipped |", "|---|---:|---:|---:|---:|"
]
for name, count, fail, err, skip in rows:
    lines.append(f"| `{name}` | {count} | {fail} | {err} | {skip} |")
if not rows:
    lines += ["", "No Surefire XML reports found. Run this script after `./mvnw test` or `./mvnw clean verify`."]
lines.append("")
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text("\n".join(lines), encoding="utf-8")
print(f"\nSurefire summary: {tests} tests, {failures} failures, {errors} errors, {skipped} skipped.")
print(f"Wrote {out.relative_to(root)}")
if not rows:
    raise SystemExit(1)
