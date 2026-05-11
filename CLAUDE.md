# expresscharge/steve — project notes for Claude

A friendly fork of [steve-community/steve](https://github.com/steve-community/steve)
with ExpressCharge-specific customizations. The default branch is
`expressync-preauth`, where the ExpresSync integration commits live on top
of upstream `master`.

## ExpresSync customizations (commits ahead of upstream)

- **Initial import**: vendored steve-community/steve 3.12.0
- **HttpMeterValueHook**: outbound webhook fires on every MeterValues frame
  so ExpresSync can stream live consumption without polling.
- **`GET /api/v1/operations/tasks/{taskId}`**: resolver endpoint for
  ExpresSync's pre-authorization flow — returns 404 cleanly on a missing
  task (upstream returned a 500 + stack trace).
- **MariaDB build-user grants + entrypoint env wiring**: `BUILD_DB_PASSWORD`
  for Maven Flyway at build time; `DB_PASSWORD` / `AUTH_PASSWORD` /
  `WEBAPI_VALUE` env vars override the committed placeholders at runtime
  via `-D` JVM properties.

## Secrets

**Nothing real is committed.** The three runtime secrets live in
`docker-compose.app.env` (gitignored), and are injected at JVM startup:

| env var       | overrides property              | what it is                       |
|---------------|---------------------------------|----------------------------------|
| `DB_PASSWORD` | `db.password`                   | MariaDB `steve` user password    |
| `AUTH_PASSWORD` | `auth.password`               | Admin Web UI basic-auth password |
| `WEBAPI_VALUE` | `webapi.value`                 | REST API token header value      |

The committed `application-docker.properties` has placeholders only. To
spin up a stack locally, copy the two `.example` env files:

```bash
cp docker-compose.app.env.example docker-compose.app.env
cp docker-compose.mariadb.env.example docker-compose.mariadb.env
# Edit both files with the real `DB_PASSWORD` / `MYSQL_PASSWORD` (must
# match) and the `AUTH_PASSWORD` + `WEBAPI_VALUE` values.
```

`DB_PASSWORD` (app) and `MYSQL_PASSWORD` (mariadb) MUST match — they're the
same credential, used by two consumers.

## Build & run

```bash
docker compose build
docker compose up -d
docker compose logs app -f   # boot takes ~30s; Flyway runs before Jetty
```

The image bakes the Maven build artifacts. Source changes require
`docker compose build` (no live-reload at runtime).

## Local CI fallback

The fork inherits upstream's CI (Maven build, tests). No GitHub Actions
workflow is added by ExpressCharge yet — `./mvnw clean test` is the
canonical local check.

## Syncing with upstream

The `upstream` remote points at `steve-community/steve`. Pull new releases:

```bash
git fetch upstream
git checkout expressync-preauth
git rebase upstream/master   # or merge if rebase is too disruptive
# Resolve any conflicts in src/main/resources/application-docker.properties
# (the placeholder values must NOT regress to real upstream defaults).
```

## License

GPL v3 (inherited from upstream). See `LICENSE.txt`.
