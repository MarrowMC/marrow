"""One flight trial: python trial.py <label> <agent.jar> [-Dextra=...]"""
import os, shutil, subprocess, sys, time, json
S = os.environ['BENCH_ROOT']; G = os.environ['MC_GAMES']; HOST = os.environ['HOST_BUILD']; CP = os.environ['MARROW_MC264_CP']
label, agent, extra = sys.argv[1], sys.argv[2], sys.argv[3:]
NOWIN = 0x08000000
def games():
    o = subprocess.run(['tasklist', '/fo', 'csv', '/nh', '/fi', 'imagename eq javaw.exe'], capture_output=True, text=True, creationflags=NOWIN).stdout
    return [l for l in o.splitlines() if 'javaw' in l]
t0 = time.time()
def cpu_load():
    o = subprocess.run(['powershell', '-NoProfile', '-c', '(Get-Counter "\\Processor(_Total)\\% Processor Time" -SampleInterval 2).CounterSamples.CookedValue'], capture_output=True, text=True, creationflags=NOWIN).stdout
    return float(o.strip().replace(',', '.'))
while games():
    if time.time() - t0 > 3000: sys.exit('another game kept running')
    time.sleep(0.5)
gd = f'{S}/run/{label}'; shutil.rmtree(gd, ignore_errors=True); os.makedirs(gd + '/saves')
shutil.copytree(f'{S}/world/flight', gd + '/saves/flight', ignore=shutil.ignore_patterns('session.lock'))
RD = 12
open(gd + '/options.txt', 'w').write('\n'.join([
    'enableVsync:false', 'maxFps:' + os.environ.get('MAX_FPS', '260'), 'fullscreen:false', f'renderDistance:{RD}', 'simulationDistance:8', 'guiScale:2',
    'pauseOnLostFocus:false', 'inactivityFpsLimit:"minimized"', 'soundCategory_master:0.0', 'soundCategory_music:0.0', 'tutorialStep:none', 'narrator:0',
    'onboardAccessibility:false', 'skipMultiplayerWarning:true', 'joinedFirstServer:true']) + '\n')
nat = gd + '/natives'; os.makedirs(nat)
args = ['-Xms4G', '-Xmx4G', '-XX:+UseG1GC', f'-Djava.library.path={nat}', '--enable-native-access=ALL-UNNAMED',
  f'-javaagent:{S}/trace/trace.jar={gd}/frames.csv', f'-javaagent:{HOST}/bench-probe.jar',
  '-Dbench.probe.world=flight', '-Dbench.probe.flight=8.5,160,8.5,-90,20;998.5,160,8.5,-90,20', '-Dbench.probe.durationMs=30000',
  '-Dbench.probe.warmup=200', '-Dbench.probe.settleMs=3000', '-Dbench.probe.waitChunks=true', '-Dbench.probe.minChunks=auto',
  '-Dbench.probe.requireChunksSettled=true', f'-Dbench.probe.rd={RD}', '-Dbench.probe.time=6000', '-Dbench.probe.weather=clear',
  '-Dbench.probe.spectator=true', '-Dbench.probe.width=1920', '-Dbench.probe.height=1080', f'-Dbench.probe.out={gd}/trial.json',
  f'-Dbench.probe.verifyPng={gd}/verify.png', '-Dbench.probe.quit=true',
  f'-javaagent:{agent}', f'-Dmarrow.gamedir={gd}', '-Dmarrow.agent=false', '-Dmarrow.mc=26.4.1', '-Dmarrow.perf.idle=false',
  '-Dmarrow.headless=true', f'-Dmarrow.dll={S}/rel/win/lib/marrow.dll', *extra,
  '-cp', CP, 'net.minecraft.client.main.Main', '--username', 'MarrowBench', '--version', '26.4.1', '--gameDir', gd,
  '--assetsDir', G + '/assets', '--assetIndex', json.load(open(G + '/versions/26.4.1/26.4.1.json'))['assetIndex']['id'],
  '--uuid', '00000000000030008000000000000001', '--accessToken', '0', '--userType', 'msa', '--versionType', 'release',
  '--width', '1920', '--height', '1080', '--quickPlaySingleplayer', 'flight']
open(gd + '/java.args', 'w').write('\n'.join('"' + a.replace('\\', '/') + '"' for a in args))
env = dict(os.environ, ALSOFT_DRIVERS='null')
cpu = round(cpu_load())
p = subprocess.Popen([os.environ['MARROW_JDK25_HOME'] + '/bin/javaw.exe', f'@{gd}/java.args'], cwd=gd, env=env,
    stdout=open(gd + '/out.log', 'w'), stderr=subprocess.STDOUT, creationflags=NOWIN)
try: rc = p.wait(200)
except subprocess.TimeoutExpired: p.kill(); rc = 'timeout'
shutil.rmtree(gd + '/saves')
print(label, 'rc', rc, 'cpu_load_at_start', cpu, 'waited', round(time.time() - t0), 'other games now', len(games()))
if os.path.exists(gd + '/trial.json'):
    j = json.load(open(gd + '/trial.json')); print({k: j.get(k) for k in ('avg_fps','p1_low_fps','p99_ms','p999_ms','max_ms','spikes_gt_16_7ms','spikes_gt_33_3ms','chunks_crossed','loaded_chunks','frames')})
