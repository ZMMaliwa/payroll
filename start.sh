#!/bin/sh
# With JDBC_URL set, uses that database. Without it, runs a small PostgreSQL in this
# container for the demo, whose data goes when the container does.
set -e
if [ -z "$JDBC_URL" ]; then
  [ -s /data/pg/PG_VERSION ] || initdb -D /data/pg -U payroll --auth=trust -E UTF8 --locale=C >/dev/null
  pg_ctl -D /data/pg -w -l /data/pg.log -o "-c listen_addresses=127.0.0.1 -c shared_buffers=16MB -c max_connections=12 -c fsync=off" start >/dev/null
  createdb -h 127.0.0.1 -U payroll payroll 2>/dev/null || true
fi
exec java -Xmx160m -Xss512k -XX:+UseSerialGC -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1 -jar payroll.jar
