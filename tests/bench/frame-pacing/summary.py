"""summary.py <run dir>...: medians and ranges per arm from the probe JSON and the frame trace."""
import csv, json, re, statistics as st, sys
from collections import defaultdict
def pct(v, p): v = sorted(v); return v[min(len(v) - 1, int(p * len(v)))]
arms = defaultdict(lambda: defaultdict(list))
for d in sys.argv[1:]:
    arm = re.sub(r'\d+$', '', re.split(r'[\\/]', d)[-1]); m = arms[arm]
    j = json.load(open(d + '/trial.json'))
    m['avg fps'].append(j['avg_fps']); m['1% low fps'].append(j['p1_low_fps']); m['p99 ms'].append(j['p99_ms'])
    m['frames > 16.7 ms'].append(j['spikes_gt_16_7ms']); m['frames > 33.3 ms'].append(j['spikes_gt_33_3ms'])
    R = list(csv.reader(open(d + '/frames.csv'))); r = [dict(zip(R[0], map(int, x))) for x in R[1:]]; end = r[-1]['t_ns']
    for a, b in zip(r, r[1:]): a['frame'] = b['t_ns'] - a['t_ns']
    fr = [x for x in r[:-1] if end - 31e9 < x['t_ns'] < end - 1.5e9]
    ch = [x for x in fr if x['chunks']]; plain = st.median(x['frame'] for x in fr if not x['chunks'] and not x['ticks'])
    m['chunks/frame max'].append(max(x['chunks'] for x in ch)); m['frames with chunks'].append(len(ch))
    m['chunk frame mean ms'].append(st.mean(x['frame'] for x in ch) / 1e6); m['chunk frame p95 ms'].append(pct([x['frame'] for x in ch], .95) / 1e6)
    m['packet work p95 ms'].append(pct([x['packets'] for x in ch], .95) / 1e6); m['packet work p99 ms'].append(pct([x['packets'] for x in ch], .99) / 1e6)
    m['packet work max ms'].append(max(x['packets'] for x in ch) / 1e6); m['plain frame median ms'].append(plain / 1e6)
    m['chunks applied'].append(sum(x['chunks'] for x in fr))
names = list(arms); print('| metric | ' + ' | '.join(f'{a} (n={len(arms[a]["avg fps"])})' for a in names) + ' |\n|---|' + '---|' * len(names))
for k in arms[names[0]]: print(f'| {k} | ' + ' | '.join('%.2f (%.2f to %.2f)' % (st.median(arms[a][k]), min(arms[a][k]), max(arms[a][k])) for a in names) + ' |')
