#!/bin/sh
[ "$$" = 1 ] || exit 1
export PATH=/bin:/sbin:/usr/bin:/usr/sbin
exec >/dev/console 2>&1
echo U39:PID=$$
mount -t proc proc /proc
mount -t sysfs sysfs /sys
mount -t devtmpfs devtmpfs /dev || true
exec >/dev/kmsg 2>&1
echo U39:PID=$$
ls /dev/ub*; cat /proc/partitions
echo U39:kernel=$(uname -r) cpu=$(cat /sys/devices/system/cpu/online) uid=$(id -u)
if [ -b /dev/ubdb ]; then
 fail() { echo U39:fail="$1"; sync; poweroff -f; exit 1; }
 mkdir -p /lower /disk /merged
 mount -t squashfs -o ro /dev/ubdb /lower || fail squashfs
 if ! mount -t ext4 /dev/ubda /disk; then
  [ "$(dd if=/dev/ubda bs=1M count=1 2>/dev/null | tr -d '\000' | wc -c)" -eq 0 ] || fail nonempty
  mkfs.ext4 -F /dev/ubda || fail mkfs
  mount -t ext4 /dev/ubda /disk || fail ext4
 fi
 mkdir -p /disk/up /disk/work
 mount -t overlay overlay -o lowerdir=/lower,upperdir=/disk/up,workdir=/disk/work /merged || fail overlay
 mkdir -p /merged/dev /merged/sys /merged/proc /merged/run
 mount -t tmpfs tmpfs /merged/run
 for i in dev sys proc; do mount -o bind /$i /merged/$i || fail bind; done
 mkdir -p /disk/docker /disk/containers /merged/var/lib/docker /merged/var/lib/containers
 mount -o bind /disk/docker /merged/var/lib/docker || fail docker-disk
 mount -o bind /disk/containers /merged/var/lib/containers || fail podman-disk
 cp /u39engine /merged/run/test.sh
 mkdir -p /merged/mnt/disk /merged/mnt/lower
 mount --move /disk /merged/mnt/disk || fail move-disk
 mount --move /lower /merged/mnt/lower || fail move-lower
 exec /sbin/switch_root /merged /bin/sh /run/test.sh
fi
if [ -b /dev/ubda ]; then
 echo U39test | dd of=/dev/ubda bs=8 count=1 conv=fsync && echo U39:disk=$(dd if=/dev/ubda bs=8 count=1)
fi
echo U39:complete
poweroff -f
