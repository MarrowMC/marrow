import ctypes, ctypes.wintypes as w, json, os, pathlib, psutil, shutil, subprocess, sys, time
R=pathlib.Path(__file__).parent; G=pathlib.Path(os.environ["LOCALAPPDATA"])/"marrow/games"
JB=G/"java/java-runtime-epsilon-25.0.5.1-1/bin"
k=ctypes.WinDLL("kernel32"); k.CreateFileW.restype=w.HANDLE
def evict():
    # opening a file unbuffered drops its pages from the system file cache
    for d in (G/"libraries",G/"versions/26.4.1",G/"assets/objects",G/"natives/26.4.1",JB.parent):
        for r,_,fs in os.walk(d):
            for f in fs:
                h=k.CreateFileW(os.path.join(r,f),0x80000000,7,None,3,0x20000000,None)
                if h!=w.HANDLE(-1).value: k.CloseHandle(w.HANDLE(h))
OPTS="tutorialStep:none\nnarrator:0\nsoundCategory_master:0.0\nonboardAccessibility:false\nskipMultiplayerWarning:true\n"
def load(sec=2):
    def t():
        i,ke,u=w.FILETIME(),w.FILETIME(),w.FILETIME(); k.GetSystemTimes(ctypes.byref(i),ctypes.byref(ke),ctypes.byref(u))
        f=lambda x:(x.dwHighDateTime<<32)+x.dwLowDateTime
        return f(i),f(ke)+f(u)
    a=t(); time.sleep(sec); b=t(); return round(100*(1-(b[0]-a[0])/(b[1]-a[1])))
def other_client(own=0):
    for p in psutil.process_iter(["pid","name"]):
        if p.info["name"] in ("java.exe","javaw.exe") and p.pid!=own:
            try: c=p.cmdline()
            except psutil.Error: continue
            if "net.minecraft.client.main.Main" in c or (len(c)>1 and c[1].startswith("@") and "javac" not in c[1]): return p.pid
    return 0
def gate(maxwait=3400):
    t0=time.time()
    while time.time()-t0<maxwait:
        if not other_client(): return round(time.time()-t0)
        time.sleep(.3)
    raise SystemExit("another game client was always running")
def run(jar, gd, cold=False, linger=300, extra=(), dll=None, shots=""):
    gd=pathlib.Path(gd).resolve(); jar=pathlib.Path(jar).resolve()
    if cold and gd.exists(): shutil.rmtree(gd)
    gd.mkdir(parents=True,exist_ok=True)
    if not (gd/"options.txt").exists(): (gd/"options.txt").write_text(OPTS)
    if cold: evict()
    out=gd/"probe.json"; out.unlink(missing_ok=True)
    nat=G/"natives/26.4.1"
    dll=dll or R/"marrow.dll"
    cmd=[str(JB/"java.exe"),"-XX:ErgoHeapSizeLimit=4G","-XX:MaxRAMPercentage=25","-XX:+UseCompactObjectHeaders","-XX:+AlwaysPreTouch","-XX:+UseStringDeduplication","-XX:+UseZGC","-Xmx6144M","-XX:StackShadowPages=32","--enable-native-access=ALL-UNNAMED","--add-exports","java.base/jdk.internal.misc=ALL-UNNAMED",
     f"-Djava.library.path={nat}/java",f"-Djna.tmpdir={nat}/jna",f"-Dorg.lwjgl.system.SharedLibraryExtractPath={nat}/lwjgl",f"-Dio.netty.native.workdir={nat}/netty","-Dminecraft.launcher.brand=marrow-launcher","-Dminecraft.launcher.version=0.1",
     "-cp",(R/"cp.txt").read_text(),"-Xss8m",f"-javaagent:{jar}",f"-Dmarrow.dll={dll}","-Dmarrow.mc=26.4.1",f"-Dmarrow.gamedir={gd}","-Dmarrow.headless=true",f"-javaagent:{R/'probe.jar'}={out}|{linger}{"|"+shots if shots else ""}",*extra,
     "net.minecraft.client.main.Main","--username","BenchPlayer","--version","26.4.1","--gameDir",str(gd),"--assetsDir",str(G/"assets"),"--assetIndex","36","--uuid","0"*31+"1","--accessToken","0","--versionType","release","--width","1920","--height","1080"]
    env=dict(os.environ,ALSOFT_DRIVERS="null")
    with open(gd/"stdout.log","w") as f:
        p=subprocess.Popen(cmd,cwd=gd,env=env,stdout=f,stderr=subprocess.STDOUT,creationflags=0x08000000)
        end=time.time()+120; hit=0; ld=[]; rc="timeout"
        while time.time()<end:
            ld.append(load(1)); hit+=bool(other_client(p.pid))
            if p.poll() is not None: rc=p.returncode; break
        else: p.kill(); p.wait()
    r=json.loads(out.read_text()) if out.exists() else {}
    r["exit"]=rc; r["machine_load_pct"]=round(sum(ld)/len(ld)); r["overlap_s"]=hit; return r
if __name__=="__main__":
    print(run(sys.argv[1],sys.argv[2],"cold" in sys.argv,extra=[a for a in sys.argv[3:] if a.startswith("-") and a!="-extra"]))
