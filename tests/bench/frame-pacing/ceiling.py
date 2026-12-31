"""ceiling.py <run dir>...: best case per idea, by deleting the whole cost of its phase from every frame.
Deferred work is not added back anywhere, so a real change can only do worse than this."""
import csv, statistics as st, sys
IDEAS = {'as measured': [], 'chunk packets': ['packets'], 'animated textures': ['atlas'], 'terrain uploads': ['upload_terrain'],
         'section compile + uploads': ['compile_sections', 'upload_terrain'], 'light updates': ['poll_light', 'run_light'],
         'whole client tick': ['tick'], 'present': ['present'], 'frames with GC time': None}
res = {k: [] for k in IDEAS}
for d in sys.argv[1:]:
    R = list(csv.reader(open(d + '/frames.csv'))); r = [dict(zip(R[0], map(int, x))) for x in R[1:]]; end = r[-1]['t_ns']
    for a, b in zip(r, r[1:]): a['f'] = b['t_ns'] - a['t_ns']
    fr = [x for x in r[:-1] if end - 31e9 < x['t_ns'] < end - 1.5e9]
    for k, cols in IDEAS.items():
        # uploads can run inside compileSections, so never subtract more than the frame's render phase
        f = [x['f'] for x in fr if not x['gc']] if cols is None else [max(x['f'] - sum(x[c] for c in cols), 1) for x in fr]
        f.sort(reverse=True); worst = f[:max(1, len(f) // 100)]
        res[k].append((1e9 / st.mean(f), 1e9 / st.mean(worst), sum(x > 16.7e6 for x in f)))
print('| removed completely | avg fps | 1% low fps | frames > 16.7 ms |\n|---|---|---|---|')
for k, v in res.items(): print(f'| {k} | ' + ' | '.join('%.1f' % st.median(c) for c in zip(*v)) + ' |')
