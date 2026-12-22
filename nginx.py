import requests as r,subprocess as s,re,hashlib,tarfile,io,json,concurrent.futures as f,pathlib
x=s.check_output(['adb','-d','shell','dumpsys connectivity']).decode(errors='ignore');a=re.search(r'HttpProxy: \[([\w.-]+)\] (\d+)',x);p={'https':'http://'+a[1]+':'+a[2]} if a else {}
repo='library/nginx';base='https://registry-1.docker.io/v2/'+repo+'/'
def main():
 tok=r.get('https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/nginx:pull',proxies=p,timeout=15).json()['token']
 def fetch(d,kind='blobs'):
  for retry in range(3):
   try:
    q=r.get(base+kind+'/'+d,headers={'Authorization':'Bearer '+tok,'Accept':'application/vnd.oci.image.manifest.v1+json' if kind=='manifests' else '*/*'},proxies=p,timeout=32);q.raise_for_status();assert 'sha256:'+hashlib.sha256(q.content).hexdigest()==d;return q.content
   except Exception as e:print(type(e).__name__)
  raise RuntimeError(kind)
 dg='sha256:a8fb18930226142341addf4d27fec1a9960d21391d1240e3ece1a2b694624ec8';m=fetch(dg,'manifests');j=json.loads(m);ds=[i['digest'] for i in [j['config']]+j['layers']];print('layers',len(ds)-1)
 with f.ThreadPoolExecutor(5) as ex: blobs=dict(zip(ds,ex.map(fetch,ds)))
 assert json.loads(blobs[ds[0]])['architecture']=='arm64';blobs[dg]=m
 def path(d):return 'blobs/sha256/'+d.split(':')[1]
 with tarfile.open('nginx-arm64.tar','w') as tar:
  def add(n,b):
   i=tarfile.TarInfo(n);i.size=len(b);tar.addfile(i,io.BytesIO(b))
  for d,b in blobs.items():add(path(d),b)
  add('oci-layout',b'{"imageLayoutVersion":"1.0.0"}');add('index.json',json.dumps({'schemaVersion':2,'manifests':[{'mediaType':j['mediaType'],'digest':dg,'size':len(m),'annotations':{'org.opencontainers.image.ref.name':'alpine','io.containerd.image.name':'docker.io/library/nginx:alpine'}}]}).encode());add('manifest.json',json.dumps([{'Config':path(ds[0]),'RepoTags':['nginx:alpine'],'Layers':[path(d) for d in ds[1:]]}]).encode())
 print('verified',pathlib.Path('nginx-arm64.tar').stat().st_size)
try:main()
except Exception as e:print(type(e).__name__);exit(1)
