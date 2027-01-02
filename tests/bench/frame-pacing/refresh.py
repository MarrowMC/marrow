"""refresh.py <hz> <run dir>...: replay recorded frame times against a fixed-rate display.
For each run: refreshes per second that had no new frame, median and range over 40 display phases."""
import bisect, csv, statistics as st, sys
hz = float(sys.argv[1]); p = 1e9 / hz
for d in sys.argv[2:]:
    R = list(csv.reader(open(d + '/frames.csv'))); t = [int(x[0]) for x in R[1:]]; a, b = t[-1] - 31e9, t[-1] - 1.5e9
    out = []
    for ph in range(40):
        g = a + p * ph / 40; n = int((b - g) / p); c = [bisect.bisect_right(t, g + p * k) for k in range(n)]
        out.append(sum(x == y for x, y in zip(c, c[1:])) / ((b - a) / 1e9))
    print(d.split('/')[-1], 'repeated refreshes per s: median %.2f, range %.2f to %.2f' % (st.median(out), min(out), max(out)))
