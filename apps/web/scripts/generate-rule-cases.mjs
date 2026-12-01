// Writes the "generated" section of the geometric and numeric rule files in
// testdata/client-rules/: seeded random inputs inside each rule's domain, with the expected value
// the web implementation computes. They catch rounding and boundary differences between the
// platforms that no hand-written case reaches. Run by hand after a deliberate rule change, never
// in CI: `npm run gen:rule-cases`. The same seed always writes the same cases.
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { rules } from '../tests/clientRuleAdapters.mjs';
import { foldEdit } from '../src/ui/editRouteOps.ts';

const dir = new URL('../../../testdata/client-rules/', import.meta.url);
const COUNT = 200;

/** mulberry32: a small, fast PRNG that is the same everywhere, unlike Math.random. */
function prng(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** Random helpers over one generator. */
function draw(random) {
  const int = (lo, hi) => lo + Math.floor(random() * (hi - lo + 1));
  const pick = (items) => items[int(0, items.length - 1)];
  const chance = (p) => random() < p;
  const round6 = (v) => Math.round(v * 1e6) / 1e6;
  /** A track as the server sends it: [lon, lat, t], t in epoch ms, rising, coordinates to 1e-6°. */
  const track = (min, max) => {
    const points = [];
    let lon = 13 + random();
    let lat = 52 + random();
    let t = 1788249600000 + int(0, 86400) * 1000;
    for (let i = int(min, max); i > 0; i--) {
      points.push([round6(lon), round6(lat), t]);
      lon += (random() - 0.5) * 4e-4;
      lat += (random() - 0.5) * 4e-4;
      t += int(1, 30) * 1000;
    }
    return points;
  };
  /** Where `points`' stretches start: 0, and now and then another point. */
  const stretches = (points) => [0, ...points.map((_, i) => i).filter((i) => i > 0 && chance(0.15))];
  /** Ops over `points`' timestamps, as a session commits them. */
  const ops = (points, max, splits = true) => {
    const times = points.map((p) => p[2]);
    const span = () => {
      const i = int(0, times.length - 1);
      const j = int(i, times.length - 1);
      return [times[i], times[j]];
    };
    const out = [];
    let split = false;
    for (let n = int(0, max); n > 0; n--) {
      const kind = pick(['chop', 'bridge', 'break', 'drop', 'drop', 'move', 'move', 'add', 'reset', 'split']);
      if (kind === 'chop') out.push({ kind, keep: span() });
      else if (kind === 'bridge') out.push({ kind, remove: span() });
      else if (kind === 'break') {
        const [a, b] = span();
        if (a < b) out.push({ kind, ends: [a, b] });
      } else if (kind === 'add') {
        const i = int(0, times.length - 2);
        if (i >= 0 && times[i + 1] - times[i] >= 2) {
          out.push({ kind, t: times[i] + int(1, times[i + 1] - times[i] - 1), at: [round6(13 + random()), round6(52 + random())] });
        }
      } else if (kind === 'drop') out.push({ kind, t: pick(times) });
      else if (kind === 'move') out.push({ kind, t: pick(times), to: [round6(13 + random()), round6(52 + random())] });
      else if (kind === 'reset') out.push({ kind });
      else if (splits && !split) {
        split = true;
        out.push({ kind, t: pick(times) });
      }
    }
    return out;
  };
  /** Ascending, distinct track-days, starting near 2026-09-01. */
  const days = (min, max) => {
    const out = [];
    let day = Date.UTC(2026, 8, int(1, 28));
    for (let n = int(min, max); n > 0; n--) {
      out.push(new Date(day).toISOString().slice(0, 10));
      day += int(1, 6) * 86400000;
    }
    return out;
  };
  /** A date range near `list` (2026-09-01 when empty), from ≤ to. */
  const range = (list) => {
    const first = Date.parse(list[0] ?? '2026-09-01');
    const last = Date.parse(list.at(-1) ?? '2026-09-01');
    const at = () => new Date(first + int(-10, Math.round((last - first) / 86400000) + 10) * 86400000).toISOString().slice(0, 10);
    const [a, b] = [at(), at()].sort();
    return { from: a, to: b };
  };
  /** Photo-track points: { lon, lat, t }, t in epoch seconds, never falling; some legs stand still. */
  const timed = (min, max) => {
    const out = [];
    let lon = 10 + random() * 0.1;
    let lat = 50 + random() * 0.1;
    let t = 1780000000 + int(0, 86400);
    for (let n = int(min, max); n > 0; n--) {
      out.push({ lon: round6(lon), lat: round6(lat), t });
      if (!chance(0.2)) {
        lon += (random() - 0.5) * 0.02;
        lat += (random() - 0.5) * 0.02;
      }
      t += int(0, 600);
    }
    return out;
  };
  /** Screen points with ids p0.., some outside a width × height frame. */
  const screen = (max, width = 300, height = 300) =>
    Array.from({ length: int(0, max) }, (_, i) => ({ id: `p${i}`, x: int(-60, width + 60), y: int(-60, height + 60) }));
  return { int, pick, chance, random, round6, track, stretches, ops, days, range, timed, screen };
}

/** Input generators by rule, each inside the domain its implementations accept. */
const inputs = {
  editRouteFold: (d) => {
    const points = d.track(2, 12);
    return { base: d.chance(0.4) ? foldEdit(null, d.ops(points, 4, false)) : null, ops: d.ops(points, 8) };
  },
  editRouteApply: (d) => {
    const points = d.track(0, 15);
    return { points, edit: points.length ? foldEdit(null, d.ops(points, 6, false)) : {} };
  },
  editRouteStretches: (d) => {
    const points = d.track(0, 15);
    return { points, stretches: d.stretches(points), edit: points.length ? foldEdit(null, d.ops(points, 6, false)) : {} };
  },
  editRouteChop: (d) => knobs(d),
  editRouteBridge: (d) => knobs(d),
  editRouteBreak: (d) => {
    const k = knobs(d);
    return { ...k, stretches: d.stretches(k.visible) };
  },
  editRouteStep: (d) => {
    const visible = d.track(1, 12);
    const last = visible.length - 1;
    const smooth = d.chance(0.5);
    const min = d.chance(0.3) ? d.int(0, last) : 0;
    const max = d.chance(0.3) ? d.int(min, last) : last;
    const pos = smooth ? d.round6(min + d.random() * (max - min)) : d.int(min, max);
    return { visible, stretches: d.stretches(visible), smooth, pos, dir: d.pick([-1, 1]), min, max };
  },
  editRouteNearest: (d) => {
    const visible = d.track(1, 12);
    const near = d.pick(visible);
    return { visible, stretches: d.stretches(visible), smooth: d.chance(0.5), lon: d.round6(near[0] + (d.random() - 0.5) * 6e-4), lat: d.round6(near[1] + (d.random() - 0.5) * 6e-4) };
  },
  editRouteTapKnob: (d) => {
    const lo = d.int(0, 10);
    const hi = d.int(lo, 12);
    return { lo, hi, index: d.int(0, 14) };
  },
  editRouteTool: (d) => {
    const k = knobs(d);
    const last = k.visible.length - 1;
    const tool = d.pick(['chop', 'bridge', 'break', 'split', 'add', 'move', 'delete']);
    const near = d.pick(k.visible);
    const off = () => [d.round6(near[0] + (d.random() - 0.5) * 6e-4), d.round6(near[1] + (d.random() - 0.5) * 6e-4)];
    return {
      ...k,
      tool,
      stretches: d.stretches(k.visible),
      at: tool === 'add' ? d.round6(d.random() * last) : d.int(0, last),
      place: tool === 'add' && d.chance(0.5) ? off() : null,
      moveTo: tool === 'move' && d.chance(0.7) ? off() : null,
      splitAt: d.chance(0.15) ? d.pick(k.visible)[2] : null,
    };
  },
  editRouteSplitPoint: (d) => ({ ops: d.ops(d.track(2, 12), 8) }),
  editRouteMove: (d) => ({ t: 1788249600000 + d.int(0, 1e9), lon: (d.random() - 0.5) * 360, lat: (d.random() - 0.5) * 170 }),
  editRouteDistances: (d) => {
    const points = d.track(0, 20);
    return { points, stretches: d.stretches(points) };
  },
  photoClusters: (d) => ({ points: d.screen(15), radius: d.pick([18, 32, d.int(5, 60)]) }),
  photoMarkerLayout: (d) => {
    const width = d.int(80, 400);
    const height = d.int(80, 400);
    const points = d.screen(12, width, height);
    const id = () => (points.length && d.chance(0.4) ? d.pick(points).id : null);
    return { points, zoom: d.round6(d.random() * 16), activeId: id(), loneId: id(), width, height, scale: d.pick([1, 1.5, 2, 3]) };
  },
  photoRoutePoint: (d) => ({ points: d.timed(1, 10), fraction: d.chance(0.1) ? d.pick([0, 1]) : d.random() }),
  photoRouteFraction: (d) => {
    const points = d.timed(1, 10);
    return { points, t: d.int(points[0].t - 200, points.at(-1).t + 200) };
  },
  photoRouteStart: (d) => {
    const points = d.timed(1, 8);
    const t = () => ({ t: d.int(points[0].t - 100, points.at(-1).t + 100) });
    const ids = ['a', 'b', 'c', 'd', 'e'].slice(0, d.int(0, 5));
    const anchors = {};
    const placed = {};
    ids.forEach((id, i) => {
      anchors[id] = i > 0 && d.chance(0.5) ? { waiting: ids[d.int(0, i - 1)] } : d.chance(0.5) ? t() : null;
      placed[id] = d.chance(0.6) ? d.random() : null;
    });
    const anchor = ids.length && d.chance(0.6) ? { waiting: d.pick(ids) } : d.chance(0.5) ? t() : null;
    return { points, anchor, placed, anchors };
  },
};

function knobs(d) {
  const visible = d.track(1, 15);
  const lo = d.int(0, visible.length - 1);
  return { visible, lo, hi: d.int(lo, visible.length - 1) };
}

/** A stable seed per rule, so adding a rule leaves the others' cases as they were. */
const seedOf = (rule) => [...rule].reduce((h, c) => Math.imul(h ^ c.charCodeAt(0), 16777619) >>> 0, 2166136261);

for (const name of readdirSync(dir).filter((n) => n.endsWith('.json'))) {
  const url = new URL(name, dir);
  const text = readFileSync(url, 'utf8');
  const { rule } = JSON.parse(text);
  const make = inputs[rule];
  // A rule only the apps have keeps the cases the web wrote before it left (README).
  if (!make || !rules[rule]) continue;
  const d = draw(prng(seedOf(rule)));
  const lines = [];
  for (let i = 1; i <= COUNT; i++) {
    const input = make(d);
    const expected = JSON.parse(JSON.stringify(rules[rule](input) ?? null));
    lines.push(`    ${JSON.stringify({ name: `generated ${i}`, input, expected })}`);
  }
  // The hand-written part stays byte for byte; only the generated section is rewritten.
  const cut = text.indexOf(',\n  "generated": [');
  const head = cut >= 0 ? text.slice(0, cut) : text.slice(0, text.lastIndexOf('}')).trimEnd();
  writeFileSync(url, `${head},\n  "generated": [\n${lines.join(',\n')}\n  ]\n}\n`);
  console.log(`${name}: ${COUNT} cases`);
}
