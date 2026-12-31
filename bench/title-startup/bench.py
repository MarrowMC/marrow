import json, sys, run
JARS={"before":"before.jar","after":"after.jar"}
rounds=int(sys.argv[1]); first=int(sys.argv[2])
with open("raw.jsonl","a") as out:
    if first==0:
        for v,j in JARS.items():
            run.gate(); print("prime",v,run.run(j,f"gd/warm-{v}"),flush=True)
    for i in range(first,first+rounds):
        for mode in ("warm","cold"):
            for v in (("before","after") if i%2==0 else ("after","before")):
                w=run.gate(); r=run.run(JARS[v],f"gd/{mode}-{v}",cold=mode=="cold")
                r=dict(round=i,mode=mode,variant=v,waited_s=w,**r)
                out.write(json.dumps(r)+"\n"); out.flush(); print(r,flush=True)
