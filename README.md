# Corporate Maker-Checker Workflow System

Maker-Checker is a Spring Boot application for submitting, independently
reviewing, and tracking corporate requests. Makers submit and resubmit;
checkers approve, return, or reject. The application evaluates account,
service, and amount-based approval rules, and records decisions and iteration
history. The web UI uses plain HTML, CSS, and JavaScript.

## Prerequisites

- Git and Java 21 (`java -version`). The Maven Wrapper is included.
- An Oracle database with the Maker-Checker schema, required migrations, and
  development users and approval rules provisioned.
- OpenSSL to generate local keys. Python 3 is needed only for the acceptance
  report generator.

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

**A fresh clone cannot create a working database on its own.** The local
database export is excluded from Git. Ask the maintainer or DBA for an
approved base schema or a provisioned development database. The base setup
must include the required tables, packages, and development fixtures (users,
entity and account roles, services, and approval rules).

Apply any pending [Oracle migrations](src/main/resources/db/migration) in
version order against that schema. The scripts are not applied automatically
at startup. Do not run them against the wrong database or reapply scripts
that have already run.

## Configure and run locally

Set these variables in the terminal that will launch the app. The connection
below is an example; use the URL and account supplied for your database.
The shell examples use Bash or Zsh:

```sh
export SPRING_DATASOURCE_URL='jdbc:oracle:thin:@//localhost:1521/FREEPDB1'
export SPRING_DATASOURCE_USERNAME='MAKER_CHECKER'
printf 'Oracle password: '
read -r -s SPRING_DATASOURCE_PASSWORD
printf '\n'
export SPRING_DATASOURCE_PASSWORD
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
in with a development account supplied by the maintainer. Use separate maker
and checker accounts to exercise approval, return, and resubmission. A user
may need to enroll their existing transaction PIN on their first protected
action. If port 8080 is in use, add `SERVER_PORT=8081` to the startup command
and open port 8081 instead.

The `dev` profile permits loopback HTTP and on-screen demo OTPs. Do not use
it for production. The current session registry is designed for a single
application instance; users must sign in again after a restart.

## Run the tests

For a quick OTP hashing test without Oracle:

```sh
./mvnw -Dtest=OtpHashServiceTest test
```

For the full suite, point all database settings at a **disposable Oracle
test database named `MC_LOAD_...`**, supply separate test keys, and then run:

```sh
SPRING_PROFILES_ACTIVE=dev MC_QUEUE_ORACLE_TEST=true bash scripts/run-acceptance-tests.sh
```

Do not run database integration tests against a shared or production database.
See the [acceptance testing guide](ACCEPTANCE-TESTING-README.md) for details.
