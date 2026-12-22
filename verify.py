import pathlib,sys,zipfile,subprocess as s,hashlib,tempfile,gzip,time,re
P=pathlib.Path(__file__).resolve().parent
if not __debug__ or sys.argv[1:] not in (['fullnet'],['fullpodman']):
 sys.exit('Use python verify.py fullnet or python verify.py fullpodman without -O')
D='/data/local/tmp/u39uml-'+str(time.time_ns())
for filename,digest in [('nginx-arm64.tar','9b00a8b929b7ceb48541a3d635b8d1d812245e77e412139748239071c321a21f'),('router','3e498260fb2ca9f3eec265a410622974940ed3e5a58c24dcc087f346051b9181')]:
 with (P/filename).open('rb') as fh:
  if hashlib.file_digest(fh,'sha256').hexdigest()!=digest:sys.exit('Digest mismatch: '+filename)
def run(c,timeout=45):
 p=s.run(['adb','-d','shell','-T',c],stdin=s.DEVNULL,capture_output=True,timeout=timeout);return (p.stdout+p.stderr).decode(errors='replace').replace('\r','').strip()
assert run('getprop ro.hardware; id -u; uname -r; getenforce').split()==['mt8788','2000','4.4.146','Enforcing']
apk=P/'Podroid-v1.3.0-release.apk';assert hashlib.file_digest(apk.open('rb'),'sha256').hexdigest()=='705d7f400e32d8e0b0f49b52c97dc25cd20bc8719bcecc1d24eb070b4456d6a3'
z=zipfile.ZipFile(apk)
def push(name,b):
 h=hashlib.sha256(b).hexdigest()
 if h not in run(f'cd {D} && sha256sum {name}'):
  with tempfile.TemporaryDirectory(dir=P) as td:
   p=pathlib.Path(td)/name;p.write_bytes(b);s.run(['adb','-d','push',str(p),D+'/'+name],check=True,timeout=120)
  assert h in run(f'cd {D} && sha256sum {name}')
def pad(b):return b+b'\0'*(-len(b)%4)
def entry(name,b,i):
 n=name.encode()+b'\0';return pad(b'070701'+b''.join(('%08x'%x).encode() for x in (i,0o100755,0,0,1,0,len(b),0,0,0,0,len(n),0))+n)+pad(b)
init=z.read('assets/initrd.img');raw=gzip.decompress(init);idx=raw.rindex(b'TRAILER!!!\0')-110;assert raw[idx:idx+6]==b'070701'
script=(P/'guest.sh').read_bytes().replace(b'\r\n',b'\n');blob=raw[:idx]+entry('u39check',script,900001)+entry('u39engine',(P/'engine.sh').read_bytes().replace(b'\r\n',b'\n'),900002)+raw[idx:]
mode=sys.argv[1];extra=''
if 'full' in mode:
 import atexit
 if run(f'umask 077; mkdir {D} && echo ready')!='ready':sys.exit('Cannot create temporary directory')
 def cleanup():
  ok=run(f'test -z "$(pidof libuml-4k.so router libqemu-system-aarch64.so)" && test ! -L {D} && rm -rf {D} && test ! -e {D} && echo clean')
  print('cleanup', 'OK' if ok=='clean' else 'check '+D)
 atexit.register(cleanup)
 assert run(f'mkdir {D}/empty && echo ready')=='ready'
 for n in ['libuml-4k.so','libumlstub-4k.so','libqemu-system-aarch64.so','libslirp.so']:
  push(n,z.read('lib/arm64-v8a/'+n));run(f'chmod 700 {D}/{n}')
if 'full' in mode:
 push('system.sq',z.read('assets/alpine-rootfs.squashfs'));push('nginx.tar',(P/'nginx-arm64.tar').read_bytes());extra='ubd1r=$PWD/system.sq ubd2r=$PWD/nginx.tar'
push('check.gz',gzip.compress(blob,compresslevel=1,mtime=0))
if 'podman' in mode:extra+=' u39.podman=1'
opts='ncpus=1 seccomp=off' if 'single' in mode else 'ncpus=2 seccomp=on';seconds=140 if 'full' in mode else 22
cmd=f'cd {D} && test $(id -u) = 2000 && export TMPDIR=$PWD HOME=$PWD LD_LIBRARY_PATH=$PWD && exec timeout -k 4 {seconds} ./libuml-4k.so mem=512M {opts} stub_exe=$PWD/libumlstub-4k.so initrd=$PWD/check.gz ubd0=$PWD/probe.img {extra} hostfs=$PWD/empty con=null con0=fd:0,fd:1 ssl=null rdinit=/u39check panic=1'
if 'full' in mode:
 assert 'ready' in run(f'cd {D} && (test -f data.img || truncate -s 1073741824 data.img) && echo ready')
 cmd=cmd.replace('probe.img','data.img')
if 'net' in mode:
 push('router',(P/'router').read_bytes());run('chmod 700 '+D+'/router');cmd=cmd.replace('./libuml-4k.so','./router ./libuml-4k.so')
cmd+=' loglevel=8'
start=time.monotonic()
with s.Popen(['adb','-d','shell','-T',cmd],stdin=s.PIPE,stdout=s.PIPE,stderr=s.STDOUT) as session:
 log=session.stdout.read().decode(errors='replace').replace('\r','')
print('exit',session.returncode);
log=re.sub('(?im)^.*(?:password|token|private key|secret|credential).*$', '[redacted]',log);(P/(mode+'-'+str(time.time_ns())+'.log')).write_text(log,encoding='utf8');print('elapsed',round(time.monotonic()-start,1));print(log[-1250:]);print('markers',[l for l in log.splitlines() if 'U39:' in l][:20])
required=['U39:PID=1','U39:kernel=7.2.0-rc4','Userspace mode: SECCOMP','reboot: Power down']
required+=['U39:podman-run-ok'] if mode=='fullpodman' else ['U39:docker-run-ok','U39:arch=arm64','U39:HTTP=200','U39:mount=u39_state:/usr/share/nginx/html','U39:volume-ok','U39:compose-ok']
missing=[key for key in required if key not in log]
if session.returncode or missing or 'U39:exec-failed' in log:sys.exit('FAIL '+str(missing))
print('PASS',mode)
