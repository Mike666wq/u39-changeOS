#!/bin/sh
[ "$$" = 1 ] && [ -b /dev/ubdc ] || exit 1
export PATH=/usr/local/bin:/usr/bin:/usr/sbin:/bin:/sbin HOME=/root
mkdir -p /dev/pts /dev/shm /sys/fs/cgroup /tmp /run /var/lib/docker
mount -t devpts devpts /dev/pts
mount -t tmpfs tmpfs /dev/shm
mount -t cgroup2 none /sys/fs/cgroup
ip link set lo up
if [ -e /sys/class/net/vec0 ]; then
 ip link set vec0 up && ip addr add 10.0.2.15/24 dev vec0 && ip route add default via 10.0.2.2 && echo U39:vec-ok
fi
echo U39:alpine=$(cat /etc/alpine-release)
docker --version; docker compose version; podman --version
cd /tmp
if grep -q 'u39.podman=1' /proc/cmdline; then
 trap 'sync; sleep 1; /bin/busybox poweroff -f' EXIT
 set -e
 test -s /var/lib/docker/volumes/u39_state/_data/value && echo U39:prior-volume-present
 mkdir -p /tmp/mini/bin /tmp/mini/lib
 cp /bin/busybox mini/bin/; cp -L /lib/ld-musl-aarch64.so.1 mini/lib/
 tar -C mini -cf - . | podman import - localhost/u39:test
 podman run --network=none --rm --pull=never localhost/u39:test /bin/busybox echo U39:podman-run-ok
 exit 0
fi
dockerd --host=unix:///run/docker.sock > /run/dlog 2>&1 &
p=$!
trap 'kill -TERM "$p" 2>/dev/null; wait "$p"; tail -2 /run/dlog; sync; sleep 1; /bin/busybox poweroff -f' EXIT
for i in $(seq 1 45); do kill -0 "$p" || break; [ -S /run/docker.sock ] && docker info >/dev/null 2>&1 && break; sleep 1; done
docker info --format 'U39:docker={{.ServerVersion}} driver={{.Driver}}' || { tail -12 /run/dlog; exit 1; }
set -e
if ! docker image inspect u39:local >/dev/null 2>&1; then
 mkdir -p mini/bin mini/lib mini/www
 cp /bin/busybox mini/bin/; cp -L /lib/ld-musl-aarch64.so.1 mini/lib/
 echo U39-web-ok >mini/www/index.html
 tar -C mini -cf - . | docker import - u39:local
fi
docker run --rm u39:local /bin/busybox echo U39:docker-run-ok
docker rm -f u39-web-1 >/dev/null 2>&1 || true
docker image inspect nginx:alpine >/dev/null 2>&1 || docker load -i /dev/ubdc
echo U39:arch=$(docker inspect nginx:alpine --format '{{.Architecture}}')
cat >/tmp/compose.yml <<'YAML'
services:
  web:
    image: nginx:alpine
    ports: ["18080:80"]
    volumes: ["state:/usr/share/nginx/html"]
volumes:
  state: {}
YAML
docker compose -p u39 up -d --pull never
sleep 2
docker compose -p u39 logs --tail=5 web
curl -fsS --max-time 5 -o /tmp/response -w '%{http_code} %{time_total}' http://127.0.0.1:18080/ > /tmp/http
grep -q 'Welcome to nginx' /tmp/response && echo U39:HTTP=$(cat /tmp/http) || exit 1
echo U39:mount=$(docker inspect -f '{{range .Mounts}}{{.Name}}:{{.Destination}}{{end}}' u39-web-1)
docker exec u39-web-1 ls -ld /usr/share/nginx/html || echo U39:exec-failed
echo U39-volume-$(cat /proc/sys/kernel/random/uuid) >/tmp/expected
docker run --rm -i -v u39_state:/state u39:local /bin/busybox sh -c '/bin/busybox cat > /state/value' </tmp/expected
curl -fsS http://127.0.0.1:18080/value | cmp - /tmp/expected
docker compose -p u39 down
docker compose -p u39 up -d --pull never
sleep 2
curl -fsS http://127.0.0.1:18080/value | cmp - /tmp/expected
echo U39:volume-ok
docker compose -p u39 down
echo U39:compose-ok
