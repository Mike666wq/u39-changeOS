"""Run in a second PC terminal alongside verify.py fullnet. No writes on Android."""
import subprocess,statistics,time,pathlib
if subprocess.check_output(['adb','-d','shell','getprop ro.hardware']).strip()!=b'mt8788':raise SystemExit('Unexpected device')
cmd='''for i in $(seq 1 90); do
 if pidof router >/dev/null && curl --noproxy '*' --max-time 2 -fs http://127.0.0.1:39488/ | grep -q 'Welcome to nginx'; then
  for j in $(seq 1 10); do curl --noproxy '*' --max-time 3 -s -o /dev/null -w '%{http_code} %{time_total}\\n' http://127.0.0.1:39488/ || exit 1; done
  exit 0
 fi
 sleep 1
done; exit 1'''
raw=subprocess.check_output(['adb','-d','shell',cmd],timeout=175)
rows=[l.split() for l in raw.decode().splitlines() if l.strip()]
if len(rows)!=10 or any(r[0]!='200' for r in rows):raise SystemExit('FAIL')
ms=[float(r[1])*1000 for r in rows]
pathlib.Path(__file__).with_name('android-http-'+str(time.time_ns())+'.log').write_bytes(raw)
print('Android loopback PASS',len(ms),'median/min/max ms',statistics.median(ms),min(ms),max(ms))
