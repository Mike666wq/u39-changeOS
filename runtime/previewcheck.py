import sys,io,base64,subprocess,time,re
from PIL import Image
sys.argv=sys.argv[:1]
import ui
p='/data/user/0/local.u39.containers/cache/page-preview.png'
def tap(t):
 rows=ui.widgets();n=next((n for n in rows if n.get('text')==t),None)
 if t=='开启' and not n and any('临时允许截图' in n.get('text','') for n in rows):return
 assert n is not None,t
 a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')));assert ui.pkg in ui.adb('dumpsys window | grep mCurrentFocus');ui.adb(f'input tap {(a+c)//2} {(b+d)//2}');time.sleep(.55)
def flags():return ui.adb('dumpsys window windows | grep -A6 "Window #.*local.u39.containers/" | grep "fl=" | head -1')
assert 'SECURE' in flags()
try:
 for t in ['设置','允许截图和录屏','开启','运行','截取本页']:tap(t)
 assert 'SECURE' not in flags()
 raw=ui.adb(f'phh-su -c "base64 {p}"');img=Image.open(io.BytesIO(base64.b64decode(raw)));print(img.size,img.getpixel((5,5)));img.thumbnail((850,500));img.save('u39-check05.png')
finally:
 if ui.pkg in ui.adb('dumpsys window | grep mCurrentFocus'):
  ui.adb('input keyevent KEYCODE_HOME; sleep 1; am start -n local.u39.containers/.MainActivity');time.sleep(1)
  print(flags());assert 'SECURE' in flags();assert 'deleted' in ui.adb(f'phh-su -c "test ! -f {p} && echo deleted"');print('preview deleted')
