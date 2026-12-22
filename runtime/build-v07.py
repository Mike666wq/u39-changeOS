import pathlib, os, hashlib, zipfile, gzip, shutil, subprocess

T = pathlib.Path(__file__).resolve().parent
P = T.parent
A = P / 'bundle/assets'
L = P / 'bundle/lib'
A.mkdir(parents=True, exist_ok=True)
L.mkdir(parents=True, exist_ok=True)

def verify(p, h):
    with p.open('rb') as f:
        if hashlib.file_digest(f, 'sha256').hexdigest() != h:
            raise ValueError(p.name)

apk = P / 'Podroid-v1.3.0-release.apk'
verify(apk, '705d7f400e32d8e0b0f49b52c97dc25cd20bc8719bcecc1d24eb070b4456d6a3')
verify(P / 'nginx-arm64.tar', '9b00a8b929b7ceb48541a3d635b8d1d812245e77e412139748239071c321a21f')

z = zipfile.ZipFile(apk)
for n in ['libuml-4k.so', 'libumlstub-4k.so', 'libqemu-system-aarch64.so', 'libslirp.so']:
    (L / n).write_bytes(z.read('lib/arm64-v8a/' + n))
(A / 'system.sq').write_bytes(z.read('assets/alpine-rootfs.squashfs'))
shutil.copyfile(P / 'nginx-arm64.tar', A / 'nginx.tar')

zig = P / '_zig'
zig_exe = str(zig / 'ziglang/zig.exe')
env = dict(os.environ, ZIG_GLOBAL_CACHE_DIR=str(zig / 'global'), ZIG_LOCAL_CACHE_DIR=str(zig / 'local'))

# 1. Compile static ARM64 u39pty daemon
pty_bin = T / 'u39pty'
subprocess.run([zig_exe, 'cc', '-target', 'aarch64-linux-musl', '-O2', '-static', '-s',
                '-o', str(pty_bin), str(T / 'u39pty.c')], env=env, check=True)

# 2. Repack check.gz initrd with init.sh, service.sh, and u39pty
def pad(b):
    return b + b'\0' * (-len(b) % 4)

def entry(name, data_bytes, ino):
    n = name.encode() + b'\0'
    hdr = b'070701' + b''.join(('%08x' % x).encode() for x in (
        ino, 0o100755, 0, 0, 1, 0, len(data_bytes), 0, 0, 0, 0, len(n), 0))
    return pad(hdr + n) + pad(data_bytes)

raw = gzip.decompress(z.read('assets/initrd.img'))
idx = raw.rindex(b'TRAILER!!!\0') - 110
assert raw[idx:idx + 6] == b'070701'

init_bytes = (T / 'init.sh').read_bytes().replace(b'\r\n', b'\n')
svc_bytes = (T / 'service.sh').read_bytes().replace(b'\r\n', b'\n')
pty_bytes = pty_bin.read_bytes()

(A / 'check.gz').write_bytes(gzip.compress(
    raw[:idx]
    + entry('u39check', init_bytes, 900001)
    + entry('u39engine', svc_bytes, 900002)
    + entry('u39pty', pty_bytes, 900003)
    + raw[idx:],
    compresslevel=1, mtime=0
))

# 3. Compile librouter.so with dual localhost port forwarding: 39488->18080 (Compose), 39489->18089 (PTY/EXEC)
src = (P / 'router.c').read_text()
src = src.replace('getuid()!=2000', '(getuid()!=2000 && getuid()<10000)')
src = src.replace('execl("./libqemu-system-aarch64.so",',
                  'char q[1024];snprintf(q,sizeof q,"%s/libqemu-system-aarch64.so",getenv("U39_LIB"));execl(q,')
old_fwd = '"user,id=net0,ipv6=off,restrict=on,hostfwd=tcp:127.0.0.1:39488-:18080"'
assert old_fwd in src
new_off = '"user,id=net0,ipv6=off,restrict=on,hostfwd=tcp:127.0.0.1:39488-:18080,hostfwd=tcp:127.0.0.1:39489-:18089"'
new_on = '"user,id=net0,ipv6=off,restrict=off,hostfwd=tcp:127.0.0.1:39488-:18080,hostfwd=tcp:127.0.0.1:39489-:18089"'
src = src.replace(old_fwd, '(getenv("U39_ONLINE") && getenv("U39_ONLINE")[0]==\'1\' ? ' + new_on + ' : ' + new_off + ')')
(T / 'router-app.c').write_text(src)

subprocess.run([zig_exe, 'cc', '-target', 'aarch64-linux-musl', '-O2', '-static', '-s',
                '-o', str(L / 'librouter.so'), str(T / 'router-app.c')], env=env, check=True)

print("BUILD_V07_OK", "u39pty:", pty_bin.stat().st_size, "bytes", "librouter.so:", (L / 'librouter.so').stat().st_size, "bytes")
