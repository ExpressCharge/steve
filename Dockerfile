# syntax=docker/dockerfile:1.6
#
# Multi-stage SteVe image — builds the .war at image-build time so
# container startup is ~5s instead of the original ~3 min.
#
# The trick: jOOQ code generation + Flyway both need a live MariaDB.
# We run a throwaway MariaDB inside the builder stage, point the
# Flyway/jOOQ Maven plugins at it via -D overrides, package the
# .war, then drop it into a slim runtime stage that only contains
# the JRE + the WAR.

# ---------------------------------------------------------------------------
# Stage 1: dependency cache. No DB; resolves Maven artefacts only.
# Cached across code-only changes via the BuildKit registry cache.
# ---------------------------------------------------------------------------
FROM eclipse-temurin:21-jdk AS deps

ENV LANG=C.UTF-8 LC_ALL=C.UTF-8

WORKDIR /code
COPY mvnw mvnw.cmd ./
COPY .mvn .mvn
COPY pom.xml ./

# Pre-fetch dependency JARs and plugin chains. These tasks don't touch
# the DB so we can run them without a live MariaDB. Subsequent stages
# inherit the populated ~/.m2/repository.
RUN --mount=type=cache,id=mvn-repo,target=/root/.m2/repository \
    ./mvnw -B -ntp \
        dependency:resolve \
        dependency:resolve-plugins \
        -Pdocker

# Materialise the warmed cache into the image so downstream stages
# don't depend on the cache mount being present.
RUN --mount=type=cache,id=mvn-repo,target=/root/.m2/repository \
    mkdir -p /root/.m2-baked \
    && cp -r /root/.m2/repository /root/.m2-baked/

# ---------------------------------------------------------------------------
# Stage 2: build the .war using a throwaway MariaDB.
# We start mariadb in the same container, run Maven against it, get
# target/steve.war, and discard the DB. The runtime container is a
# completely separate stage.
# ---------------------------------------------------------------------------
FROM eclipse-temurin:21-jdk AS builder

ENV LANG=C.UTF-8 LC_ALL=C.UTF-8 \
    DEBIAN_FRONTEND=noninteractive \
    BUILD_DB_USER=steve \
    BUILD_DB_PASSWORD=build-only-not-a-secret \
    BUILD_DB_NAME=stevedb

# Install MariaDB server. mariadb-server-10.x in Debian Bookworm is the
# stock package; we only need it to run for the build, so trim docs +
# locales after install to keep the layer manageable (this layer is
# discarded — the runtime stage doesn't COPY from here except for the
# .war).
RUN apt-get update \
    && apt-get install -y --no-install-recommends mariadb-server \
    && rm -rf /var/lib/apt/lists/*

# Copy warmed Maven cache from stage 1.
COPY --from=deps /root/.m2-baked/repository /root/.m2/repository

WORKDIR /code
COPY . /code

# Bake the .war using a throwaway MariaDB instance.
#   1. Initialise the data dir.
#   2. Start mariadbd as a daemon.
#   3. Wait for the TCP listener, create the DB + user.
#   4. Run `mvn package` against localhost (jOOQ codegen + Flyway run here).
#   5. Shut the daemon down.
# Heredoc form for clarity + isolated failure handling. SHELL switched to
# bash so we can use `set -o pipefail`.
SHELL ["/bin/bash", "-c"]
RUN <<'BASH'
set -euxo pipefail

# Init the data dir (silenced; verbose on failure via -ex above).
mariadb-install-db --user=mysql --datadir=/var/lib/mysql --auth-root-authentication-method=normal >/tmp/install.log

# Start the daemon. --bind-address=0.0.0.0 + --port=3306 give us a TCP
# listener Maven can talk to without a unix socket dance. Pidfile is
# explicit so the shutdown path knows where to look.
mkdir -p /run/mysqld && chown mysql:mysql /run/mysqld
mariadbd --user=mysql --datadir=/var/lib/mysql \
    --bind-address=0.0.0.0 --port=3306 \
    --socket=/run/mysqld/mysqld.sock \
    --pid-file=/tmp/mariadb-build.pid \
    >/tmp/mariadb-build.log 2>&1 &

# Wait for the unix socket to accept connections. We talk to root over
# the socket because the default auth for root@localhost is unix_socket;
# TCP would require a password we don't have. Build user is created
# below for the @'%' identity that JDBC over 127.0.0.1 actually matches.
for i in $(seq 1 60); do
    if mariadb --socket=/run/mysqld/mysqld.sock -uroot -e "SELECT 1" >/dev/null 2>&1; then
        echo "mariadb up after ${i}s"
        break
    fi
    if [ "$i" = "60" ]; then
        echo "mariadb failed to start; log follows:"
        cat /tmp/mariadb-build.log
        exit 1
    fi
    sleep 1
done

# Create build user + db. Bind to ANY host (%) because the JDBC url
# uses 127.0.0.1 which mariadb classifies as a remote (TCP) connection,
# not localhost (which would need unix_socket).
mariadb --socket=/run/mysqld/mysqld.sock -uroot <<SQL
CREATE DATABASE ${BUILD_DB_NAME};
CREATE USER '${BUILD_DB_USER}'@'%' IDENTIFIED BY '${BUILD_DB_PASSWORD}';
CREATE USER IF NOT EXISTS '${BUILD_DB_USER}'@'localhost' IDENTIFIED BY '${BUILD_DB_PASSWORD}';
CREATE USER IF NOT EXISTS '${BUILD_DB_USER}'@'127.0.0.1' IDENTIFIED BY '${BUILD_DB_PASSWORD}';
GRANT ALL PRIVILEGES ON ${BUILD_DB_NAME}.* TO '${BUILD_DB_USER}'@'%';
GRANT ALL PRIVILEGES ON ${BUILD_DB_NAME}.* TO '${BUILD_DB_USER}'@'localhost';
GRANT ALL PRIVILEGES ON ${BUILD_DB_NAME}.* TO '${BUILD_DB_USER}'@'127.0.0.1';
FLUSH PRIVILEGES;
SQL

# The actual build. Override the Maven properties Flyway + jOOQ read:
#   - jdbcUrl: useSSL=false (no certs in the throwaway DB)
#   - db.* override application-docker.properties
./mvnw -B -ntp -o package -Pdocker -DskipTests \
    -DjdbcUrl="jdbc:mysql://127.0.0.1:3306/${BUILD_DB_NAME}?useSSL=false&serverTimezone=UTC" \
    -Ddb.ip=127.0.0.1 \
    -Ddb.port=3306 \
    -Ddb.schema=${BUILD_DB_NAME} \
    -Ddb.user=${BUILD_DB_USER} \
    -Ddb.password=${BUILD_DB_PASSWORD} \
    -Djdk.tls.client.protocols="TLSv1,TLSv1.1,TLSv1.2"

# Shutdown gracefully. SHUTDOWN command via root, then kill the pid as
# a fallback. Don't fail the build on shutdown errors — the WAR is
# already on disk by here.
mariadb --socket=/run/mysqld/mysqld.sock -uroot -e "SHUTDOWN" 2>/dev/null || true
if [ -f /tmp/mariadb-build.pid ]; then
    kill "$(cat /tmp/mariadb-build.pid)" 2>/dev/null || true
fi

# Confirm the war was actually produced this run (i.e. not a stale
# carry-over from a host-side `target/` — also defended by .dockerignore).
test -s /code/target/steve.war
ls -la /code/target/steve.war
BASH

# ---------------------------------------------------------------------------
# Stage 3: runtime. Slim JRE image with the .war + Flyway CLI.
# This is what gets shipped — none of the build artefacts (mariadb,
# .m2 cache, source) are present, but we keep Flyway here because the
# WAR's Spring Boot startup queries the schema (via jOOQ/web_user) on
# boot, so Flyway must apply migrations BEFORE `java -jar` runs.
# Migrations are baked into the image (independent of the WAR).
# ---------------------------------------------------------------------------
FROM eclipse-temurin:21-jre

ENV LANG=C.UTF-8 LC_ALL=C.UTF-8 \
    DEBIAN_FRONTEND=noninteractive

# Install runtime tooling:
#   - dockerize: wait for MariaDB before continuing (avoids racy boot)
#   - flyway CLI: apply schema migrations against the runtime DB at start
#   - mariadb-client: only used by the entrypoint for cheap probes
ENV DOCKERIZE_VERSION=v0.19.0
# Pin to the same major as the SteVe pom.xml's flyway-maven-plugin
# (currently 11.14.1) so the schema_version table layout matches what
# build-time Flyway would have written.
ENV FLYWAY_VERSION=11.14.1
# Keep curl installed: the docker-compose healthcheck on the test stack
# (and likely any prod orchestrator) probes /steve/manager/home with curl.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates mariadb-client \
    && curl -sfL "https://github.com/powerman/dockerize/releases/download/${DOCKERIZE_VERSION}/dockerize-$(uname -s)-$(uname -m)" \
       | install /dev/stdin /usr/local/bin/dockerize \
    && curl -sfL "https://github.com/flyway/flyway/releases/download/flyway-${FLYWAY_VERSION}/flyway-commandline-${FLYWAY_VERSION}-linux-x64.tar.gz" \
       | tar -xz -C /opt \
    && ln -s "/opt/flyway-${FLYWAY_VERSION}/flyway" /usr/local/bin/flyway \
    && rm -rf /var/lib/apt/lists/*

EXPOSE 8180
EXPOSE 8443

WORKDIR /app
COPY --from=builder /code/target/steve.war /app/steve.war
# Migrations are kept separately so the Flyway CLI can read them as
# plain files; the WAR also contains them in its classpath but extracting
# from the war at every boot is wasteful.
COPY --from=builder /code/src/main/resources/db/migration /app/db/migration

# Entrypoint: wait for DB → Flyway migrate → launch SteVe. DB connection
# parameters come from the same env vars `application-docker.properties`
# already references (DB_HOST, DB_PORT, DB_DATABASE, DB_USER, DB_PASSWORD)
# so nothing new to configure at deploy.
SHELL ["/bin/bash", "-c"]
COPY <<'ENTRY' /usr/local/bin/steve-entrypoint
#!/bin/bash
set -euo pipefail

DB_HOST="${DB_HOST:-mariadb}"
DB_PORT="${DB_PORT:-3306}"
DB_DATABASE="${DB_DATABASE:-stevedb}"
DB_USER="${DB_USER:-steve}"
# Secrets are required at runtime; no defaults. The values committed to
# src/main/resources/application-docker.properties are placeholders that
# get overridden by the -D system properties below.
: "${DB_PASSWORD:?DB_PASSWORD must be set}"
: "${AUTH_PASSWORD:?AUTH_PASSWORD must be set (admin Web UI basic auth)}"
: "${WEBAPI_VALUE:?WEBAPI_VALUE must be set (REST API token)}"

dockerize -wait "tcp://${DB_HOST}:${DB_PORT}" -timeout 120s

# Flyway migrate. -table=schema_version preserves the legacy SteVe
# migration history table name (matches the pom.xml's flyway-maven-plugin
# config).
flyway \
    -url="jdbc:mysql://${DB_HOST}:${DB_PORT}/${DB_DATABASE}?useSSL=false&serverTimezone=UTC" \
    -user="${DB_USER}" \
    -password="${DB_PASSWORD}" \
    -locations="filesystem:/app/db/migration" \
    -table=schema_version \
    -outOfOrder=true \
    -baselineOnMigrate=true \
    -initSql="SET default_storage_engine=InnoDB;" \
    migrate

exec java \
    -XX:MaxRAMPercentage=85 \
    -Ddb.password="${DB_PASSWORD}" \
    -Dauth.password="${AUTH_PASSWORD}" \
    -Dwebapi.value="${WEBAPI_VALUE}" \
    -jar /app/steve.war
ENTRY
RUN chmod +x /usr/local/bin/steve-entrypoint

CMD ["/usr/local/bin/steve-entrypoint"]
