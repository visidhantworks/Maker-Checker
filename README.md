# Corporate Maker-Checker Workflow System

Maker-Checker is a Spring Boot application for submitting, independently
reviewing, and tracking corporate requests. Makers submit and resubmit;
checkers approve, return, or reject. The application evaluates account,
service, and amount-based approval rules, and records decisions and iteration
history. The web UI uses plain HTML, CSS, and JavaScript.

## Prerequisites

- Git and Java 21 (`java -version`). The Maven Wrapper is included.
- An Oracle pluggable database. The bootstrap was verified on Oracle AI
  Database 26ai Free using SQL*Plus.
- OpenSSL to generate local keys. The optional demo credential tool also
  uses `unzip`. Python 3 is needed only for the acceptance report generator.

## Clone and build

Use a GitHub account with access to the repository.

```sh
git clone https://github.com/visidhantworks/Maker-Checker.git
cd Maker-Checker
./mvnw -DskipTests package
```

The JAR is created under `target/`. This command builds the application
without running tests or starting the app. On Windows, use `mvnw.cmd` in
place of `./mvnw`.

## Prepare Oracle

**New database:** Have a DBA provision an empty pluggable database and
an empty `MAKER_CHECKER` schema owner with a password, `CREATE SESSION`,
and quota on its default tablespace. Put the `db/` directory somewhere
SQL*Plus can read it, including inside the Oracle container if needed.
As SYSDBA, switch to the new PDB and run the installer once:

```sql
ALTER SESSION SET CONTAINER = MC_LOAD_DEV;
@db/bootstrap.sql
```

`MC_LOAD_DEV` is an example disposable PDB name. The
[bootstrap](db/bootstrap.sql) refuses a non-empty schema. It installs
the schema and trusted contexts **through migration `V20261127_02`**. It
does not load records, add login users, or reset credentials. Do not apply
earlier migrations on top of this baseline.

**Existing database:** Do not use the bootstrap. Apply only the
[Oracle migrations](src/main/resources/db/migration) that are pending for
that schema, in version order, after DBA review. Migrations are not run
automatically at application startup.

### Optional demo data

For a disposable PDB named `MC_LOAD_...`, connect as `MAKER_CHECKER` in
SQL*Plus and run `@db/demo-data.sql` once. This adds synthetic maker and
checker accounts, one payment service and account, and a one-checker rule.
The script prints the service and account IDs for the submission form. It
does not create passwords, PINs, or requests.

## Configure and run locally

Set these variables in the terminal that will launch the app. Use the URL
and account supplied by your DBA. This example targets the disposable PDB
above. The shell examples use Bash or Zsh:

```sh
export SPRING_DATASOURCE_URL='jdbc:oracle:thin:@//localhost:1521/MC_LOAD_DEV'
export SPRING_DATASOURCE_USERNAME='MAKER_CHECKER'
printf 'Oracle password: '
read -r -s SPRING_DATASOURCE_PASSWORD
printf '\n'
export SPRING_DATASOURCE_PASSWORD
```

If you loaded the demo fixtures, run the credential initializer once after
building the app. It prompts privately for passwords and transaction PINs
for `DEMO_MAKER` and `DEMO_CHECKER`. It only accepts local `MC_LOAD_`
databases and refuses to overwrite existing credentials.

```sh
bash db/init-demo-credentials.sh
```

The application also needs two separate Base64-encoded, random 32-byte keys:
`MAKERCHECKER_OTP_HASH_SECRET` and
`MAKERCHECKER_SECURITY_PIN_VERIFIER_KEY`. If the database already has enrolled
PIN verifiers, use its original verifier key. For a new local setup, the
following commands generate keys once and store them outside the repository:

```sh
key_dir="$HOME/.config/makerchecker"
(
  umask 077
  mkdir -p "$key_dir"
  for name in otp-hash.key pin-verifier-v2.key; do
    if [ ! -f "$key_dir/$name" ]; then
      (set -C; openssl rand -base64 32 > "$key_dir/$name") || exit 1
    fi
  done
)
export MAKERCHECKER_OTP_HASH_SECRET="$(cat "$key_dir/otp-hash.key")"
export MAKERCHECKER_SECURITY_PIN_VERIFIER_KEY="$(cat "$key_dir/pin-verifier-v2.key")"
```

Keep these keys private and reuse them across restarts. Never commit the keys,
database passwords, OTPs, or PINs. Changing the OTP key invalidates outstanding
OTPs; changing the PIN verifier key requires a credential recovery plan.

Start one local instance:

```sh
SPRING_PROFILES_ACTIVE=dev SERVER_ADDRESS=127.0.0.1 ./mvnw spring-boot:run
```

Open [http://localhost:8080/](http://localhost:8080/) in your browser and sign
in with your development credentials. For the demo, sign in as
`DEMO_MAKER` to submit, then as `DEMO_CHECKER` to return or approve.
Enter an amount such as 1500 to exercise OTP. The first protected action
enrolls the user's existing transaction PIN. If port 8080 is in use, add
`SERVER_PORT=8081` to the startup command and open port 8081 instead.

The `dev` profile permits loopback HTTP and on-screen demo OTPs. Do not use
it for production. The current session registry is designed for a single
application instance; users must sign in again after a restart.

## Run the tests

For a quick OTP hashing test without Oracle:

```sh
./mvnw -Dtest=OtpHashServiceTest test
```

For the full suite, point all database settings at a **disposable Oracle
test database named `MC_LOAD_...`** that contains the acceptance-test
fixtures. The two-account demo above is for manual walkthroughs, not the full
suite. Supply separate test keys and then run:

```sh
SPRING_PROFILES_ACTIVE=dev MC_QUEUE_ORACLE_TEST=true bash scripts/run-acceptance-tests.sh
```

Do not run database integration tests against a shared or production database.
See the [acceptance testing guide](ACCEPTANCE-TESTING-README.md) for details.
