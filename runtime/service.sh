#!/bin/sh
[ "$$" = 1 ] && [ -b /dev/ubdc ] || exit 1
export PATH=/usr/local/bin:/usr/bin:/usr/sbin:/bin:/sbin HOME=/root
exec </dev/tty0 >/dev/tty0 2>&1
stty -echo 2>/dev/null || true
ptypid=""
stop(){
 trap - EXIT INT TERM
 echo U39:STOPPING
 cd /
 if [ -n "$ptypid" ]; then
  kill -TERM "$ptypid" 2>/dev/null || true
  wait "$ptypid" 2>/dev/null || true
 fi
 if [ -n "$dp" ]; then
  # Let dockerd gracefully stop running containers on SIGTERM without calling
  # `docker stop`, which would set HasBeenManuallyStopped=true and break
  # `--restart unless-stopped` auto-recovery on the next UML boot.
  kill -TERM "$dp" 2>/dev/null; wait "$dp"
 fi
 sync
 umount /var/lib/docker || true
 if umount /persist; then echo U39:CLEAN; else echo U39:ERROR-disk-busy; mount -o remount,ro /persist; fi
 sync; sleep 1; /bin/busybox poweroff -f
}
trap stop EXIT TERM INT
fail(){ echo "U39:ERROR $1"; exit 1; }
mkdir -p /dev/pts /dev/shm /sys/fs/cgroup /tmp /var/lib/docker /persist/docker /persist/projects /persist/www
mount -t devpts devpts /dev/pts
mount -t tmpfs tmpfs /dev/shm
mount -t cgroup2 none /sys/fs/cgroup || fail cgroup
mount -o bind /persist/docker /var/lib/docker || fail docker-data
ip link set lo up
ip link set vec0 up && ip addr add 10.0.2.15/24 dev vec0 && ip route add default via 10.0.2.2 || fail net
printf 'nameserver 10.0.2.3\n' >/etc/resolv.conf
pull=never
proxy=""
if grep -qw 'u39_online=1' /proc/cmdline; then
 echo U39:NETWORK
 pull=missing
 # Android hosts lack /etc/resolv.conf so QEMU SLIRP 10.0.2.3 UDP DNS times out without a proxy.
 # Use public DNS first in online mode, keeping 10.0.2.3 as fallback.
 printf 'nameserver 223.5.5.5\nnameserver 8.8.8.8\nnameserver 1.1.1.1\nnameserver 10.0.2.3\n' >/etc/resolv.conf
 if [ -b /dev/ubdg ]; then
  proxy=$(tr -d '\000' </dev/ubdg)
  printf '%s' "$proxy" | grep -Eq '^http://[a-zA-Z0-9.-]+:[0-9]{1,5}$' || fail proxy
  export HTTP_PROXY="$proxy" HTTPS_PROXY="$proxy" http_proxy="$proxy" https_proxy="$proxy" NO_PROXY=localhost,127.0.0.1,::1 no_proxy=localhost,127.0.0.1,::1
 fi
fi
project=u39demo
if [ -b /dev/ubdd ]; then
 tr -d '\000' </dev/ubdd >/run/app.yml || fail import
 project=u39$(sha256sum /run/app.yml | cut -c1-12)
else
 cat >/run/app.yml <<'YML'
services:
  web:
    image: nginx:alpine
    restart: unless-stopped
    ports: ["18080:80"]
    volumes: ["site:/usr/share/nginx/html"]
volumes:
  site: {}
YML
fi
# Allow Android launcher to pass explicit stable Compose project name (P0 #1)
req_proj=$(tr ' ' '\n' </proc/cmdline | sed -n 's/^u39_proj=//p' | head -n1)
if [ -n "$req_proj" ] && printf '%s' "$req_proj" | grep -Eq '^[a-z0-9][a-z0-9_-]{0,47}$'; then
 project="$req_proj"
fi
# Extract optional Docker registry mirror from kernel cmdline (validate URL)
mirror=$(tr ' ' '\n' </proc/cmdline | sed -n 's/^u39_mirror=//p' | head -n1)
if [ -n "$mirror" ]; then
 if printf '%s' "$mirror" | grep -Eq '^https?://[A-Za-z0-9.:-]+/?$'; then
  mkdir -p /etc/docker
  printf '{"registry-mirrors":["%s"]}\n' "$mirror" >/etc/docker/daemon.json
 else
  echo "U39:OUT:忽略无效镜像加速源格式"
 fi
fi
# Extract per-session token for local PTY/EXEC daemon if provided
tok=$(tr ' ' '\n' </proc/cmdline | sed -n 's/^u39_tok=//p' | head -n1 | tr -cd 'a-fA-F0-9')
if [ -n "$tok" ]; then
 umask 077
 printf '%s\n' "$tok" >/run/u39.tok
 umask 022
fi
[ -b /dev/ubde ] || fail control-device
blockdev --setra 0 /dev/ubde || fail readahead
echo U39:DOCKER
dockerd --host=unix:///run/docker.sock --log-opt max-size=4m --log-opt max-file=2 >/run/docker.log 2>&1 &
dp=$!
for i in $(seq 1 60); do kill -0 "$dp" || fail daemon; [ -S /run/docker.sock ] && docker info >/dev/null 2>&1 && break; sleep 1; done
docker info >/dev/null 2>&1 || fail timeout
# P0 #1: Never export global COMPOSE_FILE / COMPOSE_PROJECT_NAME to avoid cross-project pollution.
rm -f /etc/profile.d/u39.sh
if [ -n "$proxy" ]; then
 cat >/etc/profile.d/u39.sh <<EOF 2>/dev/null || true
export HTTP_PROXY="$proxy" HTTPS_PROXY="$proxy" http_proxy="$proxy" https_proxy="$proxy" NO_PROXY=localhost,127.0.0.1,::1 no_proxy=localhost,127.0.0.1,::1
EOF
fi
cd /persist/projects || fail cwd
docker image inspect nginx:alpine >/dev/null 2>&1 || docker load -i /dev/ubdc || fail load
loaded=yes
if [ -b /dev/ubdf ]; then
 echo U39:IMAGES
 if timeout 200 docker load -i /dev/ubdf > /run/import.log 2>&1; then echo U39:LOADED; else loaded=no; echo U39:OUT:镜像导入失败，请检查文件格式、架构和剩余空间; fi
fi
# Start local authenticated PTY/EXEC daemon right after dockerd so terminal is immediately usable
if [ -x /run/u39pty ] && [ -s /run/u39.tok ]; then
 /run/u39pty >/run/u39pty.log 2>&1 &
 ptypid=$!
 echo U39:PTY
fi
compose_ok=yes
if grep -qw 'u39_nocompose=1' /proc/cmdline; then
 echo U39:READY
else
 if [ "$pull" = missing ] && [ "$project" != u39demo ]; then echo U39:PULL; fi
 if ! docker compose --project-name "$project" --file /run/app.yml config -q; then
  compose_ok=no
  echo U39:OUT:Compose配置无效
  echo U39:ERROR-compose-up
 elif [ "$loaded" != yes ] || ! timeout -k 5 240 docker compose --project-name "$project" --file /run/app.yml --ansi never --progress plain up -d --pull "$pull" >/run/up.log 2>&1; then
  compose_ok=no
  if grep -qiE 'no space|disk full' /run/up.log; then echo U39:OUT:数据盘空间不足
  elif grep -qiE 'timeout|lookup|connection|proxyconnect' /run/up.log; then echo U39:OUT:网络连接失败，请检查代理和网络
  elif grep -qiE 'limit|429' /run/up.log; then echo U39:OUT:镜像仓库限流，请稍后重试
  else echo U39:OUT:请核对镜像名、架构、端口和联网设置; fi
  echo U39:ERROR-compose-up
 else
  if [ "$project" = u39demo ]; then
   for i in $(seq 1 20); do curl --max-time 2 -fs http://127.0.0.1:18080/ >/dev/null && break; sleep 1; done
   curl -fs --max-time 4 http://127.0.0.1:18080/ >/dev/null || fail nginx
  fi
 fi
 if [ "$compose_ok" = yes ]; then
  echo U39:READY
 fi
fi
n=1
while :; do
 blockdev --flushbufs /dev/ubde || fail refresh
 frame=$(dd if=/dev/ubde bs=4096 skip=$n count=1 2>/dev/null | tr -d '\000')
 case "$frame" in "$n:"*":$n") line=${frame#*:}; line=${line%:*}; n=$((n+1));; *) sleep 1; continue;; esac
 case "$line" in
 poweroff|shutdown) break;;
 '') continue;;
 *) (timeout -k 3 60 /bin/sh -c "$line" </dev/null 2>&1; echo $? >/run/result) | tr -d '\r\000' | cut -c1-400 | tail -n 40 | sed 's/^/U39:OUT:/'
    printf '\nU39:EXIT=%s\n' "$(cat /run/result)"; rm -f /run/result;;
 esac
done
exit 0
