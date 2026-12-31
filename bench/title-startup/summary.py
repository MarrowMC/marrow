import json,statistics as st
R=[json.loads(l) for l in open("raw.jsonl")]
for m in("warm","cold"):
    print(m)
    for k in("mc_ctor","overlay","screen_set","usable","menu_visible","cpu_ms","heap_mb","machine_load_pct","overlap_s"):
        o=[]
        for v in("before","after"):
            x=[r[k] for r in R if r["mode"]==m and r["variant"]==v and r["exit"]==0]
            if not x: continue
            o.append(f"{st.median(x):>8.0f} [{min(x)}-{max(x)}] n={len(x)}")
        by={(r["round"],r["variant"]):r[k] for r in R if r["mode"]==m and r["exit"]==0}
        d=[by[i,"after"]-by[i,"before"] for i in range(99) if (i,"before") in by and (i,"after") in by]
        print(f"  {k:17}"," | ".join(o)," paired median",st.median(d) if d else None, "wins",sum(q<0 for q in d))
print([r for r in R if r["exit"]!=0])
