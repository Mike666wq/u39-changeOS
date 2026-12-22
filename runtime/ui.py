import re,sys,subprocess,time,xml.etree.ElementTree as ET
pkg='local.u39.containers'
def adb(cmd):return subprocess.check_output(['adb','-d','shell',cmd],timeout=18).decode('utf8','replace')
def widgets():
 s=adb('uiautomator dump /data/local/tmp/u39-check-12902.xml >/dev/null && cat /data/local/tmp/u39-check-12902.xml; rm -f /data/local/tmp/u39-check-12902.xml')
 tree=ET.fromstring(s[s.index('<?xml'):]);items=[n for n in tree.iter('node') if n.get('package')==pkg]
 if not items:sys.exit('not foreground')
 return items
for text in sys.argv[1:]:
 for i in range(4):
  rows=widgets();d={n.get('text'):n for n in rows if n.get('class')=='android.widget.Button'}
  print([k[:25] for k in d],flush=True)
  if text=='status':
   print([n.get('text')[:54] for n in rows if n.get('text','').startswith('> ')]);print('docker output',any('nginx:alpine' in n.get('text','') for n in rows));break
  if text in d:
   n=d[text];assert n.get('enabled')=='true';a,b,c,e=map(int,re.findall(r'\d+',n.get('bounds')));assert e-b>35
   assert pkg in adb('dumpsys window | grep mCurrentFocus');adb(f'input tap {(a+c)//2} {(b+e)//2}');print('tapped',text,flush=True);time.sleep(.8);break
  a,b,c,e=map(int,re.findall(r'\d+',rows[0].get('bounds')));up=text in ('启动','正常关机');y1,y2=int(.83*e),int(.16*e)
  if up:y1,y2=y2,y1
  assert pkg in adb('dumpsys window | grep mCurrentFocus');adb(f'input swipe {c//3} {y1} {c//3} {y2} 430');time.sleep(.6)
 else:sys.exit('button missing')
