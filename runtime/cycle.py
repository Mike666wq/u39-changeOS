import subprocess as s,pathlib,time,hashlib,sys,re,threading,queue,uuid
P=pathlib.Path(__file__).resolve().parent.parent;D='/data/local/tmp/u39day-'+uuid.uuid4().hex[:10];print(D,flush=True)
def sh(c):return s.check_output(['adb','-d','shell','-T',c],timeout=30).decode().strip()
assert sh('getprop ro.hardware; id -u; getenforce').split()==['mt8788','2000','Enforcing']
sh(f'umask 077; mkdir {D} && mkdir {D}/empty && truncate -s 2147483648 {D}/data.img')
for f in (P/'bundle').glob('*/*'):
 s.run(['adb','-d','push',str(f),D+'/'+f.name],check=True,stdout=s.DEVNULL,stderr=s.PIPE,timeout=120)
 assert hashlib.sha256(f.read_bytes()).hexdigest() in sh(f'cd {D} && chmod 700 {f.name} && sha256sum {f.name}')
mark=uuid.uuid4().hex[:12]
online='--online' in sys.argv
custom=online or '--custom' in sys.argv
proxy=None
if online:
 proxy=re.search(r'HttpProxy: \[([\w.-]+)\] (\d+)',sh('dumpsys connectivity'))
 print('manual proxy',bool(proxy))
if custom:
 import tempfile
 with tempfile.TemporaryDirectory(dir=P) as td:
  if proxy:
   host='10.0.2.2' if proxy[1]=='127.0.0.1' else proxy[1];tmp=pathlib.Path(td)/'proxy.img';tmp.write_bytes(f'http://{host}:{proxy[2]}'.encode().ljust(512,b'\0'));s.run(['adb','-d','push',str(tmp),D+'/proxy.img'],check=True,capture_output=True)
  y=(P/('在线拉取示例.yml' if online else '双服务示例.yml')).read_bytes();f=pathlib.Path(td)/'project.img';f.write_bytes(y+b'\0'*(-len(y)%512));s.run(['adb','-d','push',str(f),D+'/project.img'],check=True)
 sh(f'cd {D} && cp nginx.tar images.tar')
first=None
for rnd in [1,2]:
 sh(f'cd {D} && rm -f inbox && truncate -s 4194304 inbox')
 cmd=f'cd {D} && export U39_LIB=$PWD HOME=$PWD TMPDIR=$PWD LD_LIBRARY_PATH=$PWD && exec timeout -k 5 210 ./librouter.so $PWD/libuml-4k.so mem=512M ncpus=2 seccomp=on stub_exe=$PWD/libumlstub-4k.so initrd=$PWD/check.gz ubd0=$PWD/data.img ubd1r=$PWD/system.sq ubd2r=$PWD/nginx.tar ubd4r=$PWD/inbox hostfs=$PWD/empty con=null con0=fd:0,fd:1 ssl=null rdinit=/u39check panic=1 loglevel=8'+(' u39_new=1' if rnd==1 else '')
 if custom:cmd+=' ubd3r=$PWD/project.img'+(' ubd5r=$PWD/images.tar' if rnd==1 and not online else '')
 if online and rnd==1:cmd=cmd.replace('export U39_LIB','export U39_ONLINE=1 U39_LIB').replace('5 210','5 360')+' u39_online=1'+(' ubd6r=$PWD/proxy.img' if proxy else '')
 start=time.monotonic();p=s.Popen(['adb','-d','shell','-T',cmd],stdin=s.PIPE,stdout=s.PIPE,stderr=s.STDOUT);log=[]
 for line in p.stdout:
  l=line.decode(errors='replace').strip();log.append(l)
  if any(x in l for x in ['U39:','error','failed','busy','recovery','Power down','not found','denied','panic','invalid','mount:']):print(round(time.monotonic()-start,1),l[:180],flush=True)
  if l.endswith('U39:READY'):
   op=f'echo {mark} >/persist/projects/check; echo U39:WRITE' if rnd==1 else f'test "$(cat /persist/projects/check)" = {mark} && echo U39:PERSIST'
   sh(f"cd {D} && printf '%s' '1:{op}:1' | dd of=inbox bs=4096 seek=1 conv=notrunc")
  if l.startswith('U39:ERROR-compose') or (l.startswith('U39:EXIT=') and l!='U39:EXIT=0'):
   sh(f'cd {D} && printf 1:poweroff:1 | dd of=inbox bs=4096 seek=1 conv=notrunc')
  if l=='U39:EXIT=0':
   try:
    page=sh('for attempt in $(seq 1 12); do curl --noproxy "*" -fs --max-time 2 http://127.0.0.1:39488/ && exit 0; sleep 1; done; exit 1')
    if first is None:first=page
    assert first==page and ('U39 Compose OK' if custom else 'Welcome to nginx') in page
    print('HTTP page verified')
   finally:sh(f'cd {D} && printf 2:poweroff:2 | dd of=inbox bs=4096 seek=2 conv=notrunc')
 (P/'runtime'/f'{"online" if online else "cycle"}{rnd}.log').write_text('\n'.join(log),encoding='utf8');print('exit',p.wait());assert 'U39:CLEAN' in log and ('U39:OUT:U39:WRITE' if rnd==1 else 'U39:OUT:U39:PERSIST') in log and first and (not custom or rnd!=1 or ('U39:PULL' if online else 'U39:LOADED') in log) and not any('recovery complete' in l for l in log)
sh(f'rm -rf {D}');print('PASS')
