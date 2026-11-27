# Maker-Checker acceptance automation pack

Copy `scripts/` and `docs/` into the root of your existing `makerchecker` repository. Keep your current `src/`, `pom.xml`, and Maven wrapper.

Run from the project root:

```bash
chmod +x scripts/run-acceptance-tests.sh scripts/summarize-acceptance-results.py
./scripts/run-acceptance-tests.sh
```

The runner executes `./mvnw clean verify`, then summarizes Surefire XML into `target/acceptance-report.md`. Point the Oracle integration tests at a disposable database and configure its credentials and a separate test PIN verifier key before running the suite.

## OTP hashing key

Set `MAKERCHECKER_OTP_HASH_SECRET` in the environment before starting the app
or running Spring integration tests. It must contain a Base64-encoded random
32-byte key. Use a test-only key for the disposable integration environment:

```sh
export MAKERCHECKER_OTP_HASH_SECRET="$(openssl rand -base64 32)"
```

For app deployments, store a different key in a secret manager or owner-only
file outside the repository. Inject the same key across restarts and into all
processes serving the same OTPs. Do not commit it. Changing it invalidates any
outstanding OTP; the user must request a new one.

Important: this pack automates execution/reporting for the tests already in the repository and provides a conservative FSD coverage matrix. It does not pretend all 26 acceptance scenarios are implemented. The matrix identifies missing scenario-specific tests to build next.
