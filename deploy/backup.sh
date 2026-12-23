#!/usr/bin/env bash
# Nightly Postgres backup. Keeps the newest 7 dumps.
# Cron example (as the deploy user):  15 3 * * * /opt/tomato/app/deploy/backup.sh >> /opt/tomato/backups/backup.log 2>&1
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/tomato/app}"
BACKUP_DIR="${BACKUP_DIR:-/opt/tomato/backups}"
KEEP="${KEEP:-7}"
COMPOSE=(docker compose -f "$APP_DIR/compose.prod.yaml" --env-file "$APP_DIR/.env")

mkdir -p "$BACKUP_DIR"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
tmp="$BACKUP_DIR/.tomato-$stamp.sql.gz.part"
out="$BACKUP_DIR/tomato-$stamp.sql.gz"

# Never leave a partial dump behind if pg_dump/gzip fails or the script is interrupted.
trap 'rm -f -- "$tmp"' ERR EXIT

# Credentials come from the container's own environment, so nothing secret appears here.
"${COMPOSE[@]}" exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner' | gzip -9 > "$tmp"
mv "$tmp" "$out"
echo "$(date -u +%FT%TZ) backup written: $out ($(du -h "$out" | cut -f1))"

# Delete everything but the newest $KEEP dumps.
ls -1t "$BACKUP_DIR"/tomato-*.sql.gz | tail -n +"$((KEEP + 1))" | xargs -r rm -f --
