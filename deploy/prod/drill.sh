#!/usr/bin/env bash
# Exercise all three stores with synthetic data. No host ports or SMS calls.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
source_project="fairdrop-drill-$(openssl rand -hex 12)"
restored=
if docker compose version >/dev/null 2>&1; then compose=(docker compose); else compose=(docker-compose); fi
dc() { "${compose[@]}" -f "$here/compose.yml" --env-file "$work/.env" -p "$@"; }

# Override inherited deployment variables. Only storage containers will be started.
while IFS='=' read -r var _; do
    export "$var=$(openssl rand -hex 32)"
done < "$here/.env.example"
export FAIRDROP_TLS_DIR="$work"
touch "$work/.env"
cleanup() {
    dc "$source_project" down --volumes
    if [[ "$restored" =~ ^fairdrop-restore-[0-9a-f]{32}$ ]]; then dc "$restored" down --volumes; fi
    rm -rf "$work"
}
trap cleanup EXIT

sql() {
    dc "$1" exec -T mysql sh -ec 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -N -ufairdrop fairdrop' <<<"$2"
}
redis() { dc "$1" exec -T redis redis-cli --raw "${@:2}"; }
# Use the frontend build image as a client on the isolated data network.
rabbit() {
    docker run --rm --network "${1}_data" -e FAIRDROP_RABBITMQ_PASSWORD node:24.22.3-alpine3.24 \
        node --input-type=module -e '
        const [method, path, body] = process.argv.slice(1);
        const auth = Buffer.from("fairdrop:" + process.env.FAIRDROP_RABBITMQ_PASSWORD).toString("base64");
        const res = await fetch("http://rabbitmq:15672/api/" + path, {
            method, body, headers: { Authorization: "Basic " + auth, "Content-Type": "application/json" }
        });
        if (!res.ok) throw new Error("Management API returned " + res.status);
        console.log(await res.text());
    ' "$2" "$3" "$4"
}
dc "$source_project" up -d --wait mysql
sql "$source_project" "CREATE TABLE drill_receipt(id INT PRIMARY KEY, note VARCHAR(32)); INSERT INTO drill_receipt VALUES (7,'drop-ready');"
dc "$source_project" stop mysql
dc "$source_project" up -d --wait redis
[[ $(redis "$source_project" SET drill:drop ready) == OK ]]
dc "$source_project" stop redis
dc "$source_project" up -d --wait rabbitmq
rabbit "$source_project" PUT 'queues/%2F/drill' '{"durable":true,"auto_delete":false,"arguments":{}}'
rabbit "$source_project" POST 'exchanges/%2F/amq.default/publish' \
    '{"properties":{"delivery_mode":2},"routing_key":"drill","payload":"drop-ready","payload_encoding":"string"}' |
    python3 -c 'import json,sys; assert json.load(sys.stdin)["routed"]'

if python3 "$here/snapshot.py" backup "$source_project" "$work/live"; then exit 1; fi
dc "$source_project" stop rabbitmq
python3 "$here/snapshot.py" backup "$source_project" "$work/backup"
mkdir "$work/incomplete"
cp "$work/backup/manifest.json" "$work/incomplete/"
if python3 "$here/snapshot.py" restore "$work/incomplete" --env-file "$work/.env"; then exit 1; fi
dc "$source_project" down --volumes
restored=$(python3 "$here/snapshot.py" restore "$work/backup" --env-file "$work/.env")
[[ "$restored" =~ ^fairdrop-restore-[0-9a-f]{32}$ ]]
dc "$restored" up -d --wait mysql
[[ $(sql "$restored" 'SELECT note FROM drill_receipt WHERE id=7') == drop-ready ]]
dc "$restored" stop mysql
dc "$restored" up -d --wait redis
[[ $(redis "$restored" GET drill:drop) == ready ]]
dc "$restored" stop redis
dc "$restored" up -d --wait rabbitmq
rabbit "$restored" POST 'queues/%2F/drill/get' \
    '{"count":1,"ackmode":"ack_requeue_false","encoding":"auto","truncate":200}' |
    python3 -c 'import json,sys; rows=json.load(sys.stdin); assert len(rows)==1 and rows[0]["payload"]=="drop-ready" and rows[0]["properties"]["delivery_mode"]==2'
echo 'Recovered MySQL 7=drop-ready, Redis drill:drop=ready, RabbitMQ durable queue drill and persistent message drop-ready.'
