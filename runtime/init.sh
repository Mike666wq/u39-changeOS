#!/bin/sh
[ "$$" = 1 ] || exit 1
export PATH=/bin:/sbin:/usr/bin:/usr/sbin
exec >/dev/console 2>&1
fail(){ echo "U39:ERROR $1"; sync; poweroff -f; exit 1; }
mount -t proc proc /proc && mount -t sysfs sysfs /sys || fail proc
mount -t devtmpfs devtmpfs /dev || true
mkdir -p /lower /disk /merged /scratch
mount -t squashfs -o ro /dev/ubdb /lower || fail squashfs
if grep -qw 'u39_new=1' /proc/cmdline && ! mount -t ext4 /dev/ubda /disk; then
 [ "$(dd if=/dev/ubda bs=1M count=1 2>/dev/null | tr -d '\000' | wc -c)" -eq 0 ] || fail not-blank
 mkfs.ext4 -F -m 1 /dev/ubda || fail mkfs
fi
grep -q ' /disk ' /proc/mounts || mount -t ext4 /dev/ubda /disk || fail data-mount
mount -t tmpfs -o size=96m tmpfs /scratch || fail scratch
mkdir -p /scratch/up /scratch/work
mount -t overlay overlay -o lowerdir=/lower,upperdir=/scratch/up,workdir=/scratch/work /merged || fail overlay
mkdir -p /merged/dev /merged/sys /merged/proc /merged/run /merged/persist /merged/mnt/lower /merged/mnt/scratch
mount -t tmpfs -o size=48m tmpfs /merged/run || fail run
for i in dev sys proc; do mount -o bind /$i /merged/$i || fail bind; done
cp /u39engine /merged/run/engine.sh || fail copy
[ -f /u39pty ] && cp /u39pty /merged/run/u39pty && chmod 755 /merged/run/u39pty || true
mount --move /disk /merged/persist || fail move-data
mount --move /lower /merged/mnt/lower || fail move-lower
mount --move /scratch /merged/mnt/scratch || fail move-scratch
exec /sbin/switch_root /merged /bin/sh /run/engine.sh
