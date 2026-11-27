# Maker-Checker acceptance automation pack

Copy `scripts/` and `docs/` into the root of your existing `makerchecker` repository. Keep your current `src/`, `pom.xml`, and Maven wrapper.

Run from the project root:

```bash
chmod +x scripts/run-acceptance-tests.sh scripts/summarize-acceptance-results.py
./scripts/run-acceptance-tests.sh
```

The runner executes `./mvnw clean verify`, then summarizes Surefire XML into `target/acceptance-report.md`. Oracle integration tests need the configured Oracle database and schema available.

Important: this pack automates execution/reporting for the tests already in the repository and provides a conservative FSD coverage matrix. It does not pretend all 26 acceptance scenarios are implemented. The matrix identifies missing scenario-specific tests to build next.
