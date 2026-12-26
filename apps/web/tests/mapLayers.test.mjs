// Covers docs/SPEC.md FR-4.2 and FR-4.3: the layers document every client applies.
import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like bbox.test.mjs: Node strips the types from the imported .ts module itself.
import { CHEVRON_FONT } from '../scripts/chevronFont.mjs';
import { bindVars, boundLayer, buildLayers, groupOf, tilePath, viewFor } from '../src/map/mapLayers.ts';

const doc = buildLayers({ flavor: 'light', dark: false, tileVersion: 'abcd1234.7', lang: 'en' });
const MODES = ['normal', 'fog'];
const coverage = groupOf(doc, 'coverage');

// Every (layer, property) a view sets, as `kind:layer:property`.
const keys = (view) =>
  ['layout', 'paint'].flatMap((kind) => Object.entries(view[kind]).flatMap(([id, props]) => Object.keys(props).map((p) => `${kind}:${id}:${p}`))).sort();

test('every view sets the same properties, so switching never has to undo one', () => {
  const first = keys(doc.views.plain.normal);
  for (const base of ['plain', 'satellite']) for (const mode of MODES) assert.deepEqual(keys(doc.views[base][mode]), first);
});

test('each mode shows only its own layers', () => {
  const visible = (mode) =>
    Object.entries(viewFor(doc, mode, false).layout)
      .filter(([, props]) => props.visibility === 'visible')
      .map(([id]) => id)
      .sort();
  assert.deepEqual(visible('normal'), ['plans-casing', 'plans-ends', 'plans-focused', 'plans-focused-casing', 'plans-line', 'route-bands-arrows', 'route-bands-line', 'tracks-arrows', 'tracks-casing', 'tracks-focused', 'tracks-hover', 'tracks-line']);
  assert.deepEqual(visible('fog'), [
    'city-fog-border', 'city-fog-fill', 'city-fog-picked', 'country-fog-border', 'country-fog-fill', 'country-fog-picked',
    'county-fog-border', 'county-fog-fill', 'county-fog-picked', 'fog-edge', 'fog-veil', 'region-fog-border', 'region-fog-fill',
    'region-fog-picked',
  ]);
});

test("a picked outline's border draws only for the outline the apps bind, none by default", () => {
  const picked = doc.groups.flatMap((g) => g.layers).filter((l) => l.id.endsWith('-fog-picked'));
  assert.equal(picked.length, 4);
  for (const layer of picked) {
    assert.deepEqual(layer.filter, ['==', ['get', 'id'], ['var', 'fogPlace']]);
    assert.deepEqual(layer.metadata['holdmytrack:vars'], { filter: ['fogPlace'] });
  }
  assert.equal(doc.vars.fogPlace, null);
  for (const level of doc.levels.filter((l) => l.level !== 'exact')) assert.ok(level.layers.some((id) => id.endsWith('-fog-picked')));
});

test('fog is darker than the map it covers, and a cream mist over imagery', () => {
  const veil = (d, satellite) => viewFor(d, 'fog', satellite).paint['fog-veil'];
  const border = (d, satellite) => viewFor(d, 'fog', satellite).paint['city-fog-border']['line-color'][3];
  const dark = buildLayers({ flavor: 'dark', dark: true, tileVersion: '', lang: 'en' });
  assert.deepEqual([veil(doc, false)['fill-color'], veil(doc, false)['fill-opacity']], ['#202b25', 0.82]);
  assert.deepEqual([veil(dark, false)['fill-color'], veil(dark, false)['fill-opacity']], ['#000000', 0.7]);
  for (const d of [doc, dark]) assert.deepEqual([veil(d, true)['fill-color'], veil(d, true)['fill-opacity']], ['#f7f4ec', 0.82]);
  // Unvisited borders are drawn on the veil, so they take its opposite.
  assert.deepEqual([border(doc, false), border(dark, false), border(dark, true)], ['#f7f4ec', '#f7f4ec', '#202b25']);
});

test("a visited place's outline and hover tint stand out from the basemap, and a hovered unvisited one opens up", () => {
  const paint = (d, satellite) => viewFor(d, 'fog', satellite).paint;
  const dark = buildLayers({ flavor: 'dark', dark: true, tileVersion: '', lang: 'en' });
  const black = buildLayers({ flavor: 'black', dark: true, tileVersion: '', lang: 'en' });
  // A visited outline and tint are drawn on cleared ground: dark ink on the light map, cream on a dark one or imagery.
  for (const [d, satellite, ink] of [[doc, false, '#202b25'], [dark, false, '#f7f4ec'], [black, false, '#f7f4ec'], [dark, true, '#f7f4ec']]) {
    const p = paint(d, satellite);
    assert.equal(p['city-fog-border']['line-color'][2], ink);
    assert.equal(p['city-fog-picked']['line-color'][2], ink);
    assert.equal(p['city-fog-fill']['fill-color'][2], ink);
  }
  // Under the pointer an unvisited place's veil thins by at least half of what it hides.
  for (const d of [doc, dark]) {
    const [, , , unvisited] = paint(d, false)['city-fog-fill']['fill-opacity'];
    const [, , hovered, still] = unvisited;
    assert.ok(still - hovered > 0.139 && hovered <= still * 0.85, `${hovered} of ${still}`);
  }
  assert.ok(paint(dark, false)['city-fog-fill']['fill-opacity'][3][2] <= 0.3, 'black thins to a third or less');
  // A hovered or picked outline in cream on the dark map is held below full strength.
  assert.deepEqual([paint(doc, false)['city-fog-picked']['line-opacity'], paint(dark, false)['city-fog-picked']['line-opacity']], [0.95, 0.7]);
  assert.equal(paint(dark, false)['city-fog-border']['line-opacity'][2], 0.7);
});

test('a layer is added looking as the plain Normal view leaves it', () => {
  const veil = coverage.layers.find((l) => l.id === 'fog-veil');
  assert.equal(veil.layout.visibility, 'none');
  assert.equal(veil.paint['fill-color'], '#202b25');
  assert.equal(coverage.layers[0].id, 'fog-veil');
});

test('every layer draws from a source its group carries, at the tile version', () => {
  for (const group of doc.groups) {
    for (const layer of group.layers) if (layer.source) assert.ok(group.sources[layer.source], layer.id);
  }
  assert.equal(coverage.sources['fog-vector'].tiles, '/tiles/v1/fog-vector/{z}/{x}/{y}.mvt?cv=abcd1234.7');
  assert.equal(tilePath('spots', ''), '/tiles/v1/spots/{z}/{x}/{y}.mvt');
});

test('groups go beneath the labels or on top', () => {
  for (const group of doc.groups) assert.ok(['beneath-labels', 'top'].includes(group.placement), group.id);
});

test('each level hands over to the next, and the last to exact coverage', () => {
  const fills = ['country-fog-fill', 'region-fog-fill', 'county-fog-fill', 'city-fog-fill', 'fog-veil'].map((id) => coverage.layers.find((l) => l.id === id));
  assert.equal(fills[0].minzoom, 0);
  for (let i = 1; i < fills.length; i++) assert.equal(fills[i - 1].maxzoom, fills[i].minzoom, fills[i].id);
  assert.deepEqual(doc.levels.map((l) => l.level), ['country', 'region', 'county', 'city', 'exact']);
  for (const level of doc.levels) {
    for (const id of level.layers) {
      const layer = coverage.layers.find((l) => l.id === id);
      assert.equal(layer.minzoom ?? 0, level.from ?? 0, id);
      assert.equal(layer.maxzoom, level.below, id);
    }
  }
});

test('vars bind with let, the client value over the default, arrays as literals', () => {
  const filter = ['in', ['get', 'id'], ['var', 'hidden']];
  assert.deepEqual(bindVars(filter, ['hidden'], { hidden: ['a'] }, { hidden: [] }), ['let', 'hidden', ['literal', ['a']], filter]);
  assert.deepEqual(bindVars(filter, ['hidden'], {}, { hidden: [] }), ['let', 'hidden', ['literal', []], filter]);
  assert.deepEqual(bindVars(['==', ['var', 't'], 1], ['t'], {}, { t: -1 }), ['let', 't', -1, ['==', ['var', 't'], 1]]);
  assert.equal(bindVars(filter, [], {}, {}), filter);
  const layer = { id: 'x', type: 'line', source: 's', filter, metadata: { 'holdmytrack:vars': { filter: ['hidden'] } } };
  assert.deepEqual(boundLayer(layer, { hidden: ['b'] }, {}).filter, ['let', 'hidden', ['literal', ['b']], filter]);
});

test('the pace bands color each run by its band, shown in Normal only', () => {
  const bands = groupOf(doc, 'route-bands');
  assert.deepEqual(bands.sources, { 'route-bands': { type: 'geojson' } });
  const line = bands.layers.find((l) => l.id === 'route-bands-line');
  assert.deepEqual(line.paint['line-color'].slice(0, 4), ['match', ['get', 'band'], 0, '#2b6cb0']);
  assert.deepEqual(Object.keys(bands.legend), ['band-0', 'band-1', 'band-2', 'band-3', 'band-4']);
  assert.equal(viewFor(doc, 'normal', false).layout['route-bands-line'].visibility, 'visible');
  assert.equal(viewFor(doc, 'fog', false).layout['route-bands-line'].visibility, 'none');
  assert.ok(doc.groups.indexOf(bands) > doc.groups.indexOf(groupOf(doc, 'bike-paths')));
});

test('the bike paths lift the basemap trails, each kind behind its Layers menu switch', () => {
  const bike = groupOf(doc, 'bike-paths');
  assert.deepEqual(bike.lifts, ['paths_trail', 'paths_track', 'paths_bridges_trail', 'paths_bridges_track']);
  assert.deepEqual(
    bike.layers.map((l) => [l.id, l.metadata['holdmytrack:toggle']]),
    [
      ['bike-paths-mtb', 'mtbTrails'],
      ['bike-paths-shared', 'sharedPaths'],
      ['bike-paths-cycleway', 'bikePaths'],
    ],
  );
  for (const layer of bike.layers) assert.equal(layer.layout.visibility, 'none');
  assert.equal(bike.sources['bike-paths'].minzoom, 9);
  assert.ok(doc.groups.indexOf(bike) > doc.groups.indexOf(coverage), 'over Fog');
});

test('the legend gives every path its color, and a dash where the map dashes it', () => {
  const { legend } = groupOf(doc, 'bike-paths');
  assert.deepEqual(Object.keys(legend).sort(), ['bikePaths', 'mtbTrails', 'sharedPaths', 'tracks', 'trails']);
  assert.deepEqual(legend.bikePaths, { color: '#0b5a85' });
  assert.deepEqual(legend.trails.dash, [2, 1]);
  const white = groupOf(buildLayers({ flavor: 'white', dark: false, tileVersion: '', lang: 'en' }), 'bike-paths');
  assert.deepEqual(white.legend.sharedPaths.dash, [2, 1]);
  assert.deepEqual(white.layers.find((l) => l.id === 'bike-paths-shared').paint['line-dasharray'], ['literal', [2, 1]]);
});

test('the tracks draw the focused ids from vars the client binds, never a hidden one, and the hovered one from a source of its own', () => {
  const tracks = groupOf(doc, 'tracks');
  assert.deepEqual(tracks.layers.map((l) => l.id), ['tracks-outline', 'tracks-casing', 'tracks-line', 'tracks-focused', 'tracks-hover', 'tracks-arrows']);
  assert.deepEqual([doc.vars.hidden, doc.vars.focused], [[], []]);
  // A filter change re-parses every tile of its source, so the hover, which changes per row, isn't one.
  const hover = tracks.layers.find((l) => l.id === 'tracks-hover');
  assert.equal(hover.source, 'track-hover');
  assert.equal(hover.filter, undefined);
  assert.deepEqual(tracks.sources['track-hover'], { type: 'geojson' });
  // Past the web list's cap only listed tracks draw (docs/SPEC.md FR-5.11); unbound, every track does.
  assert.deepEqual([doc.vars.capped, doc.vars.listed], [false, []]);
  const focused = tracks.layers.find((l) => l.id === 'tracks-focused');
  assert.deepEqual(focused.metadata['holdmytrack:vars'], { filter: ['focused', 'hidden', 'capped', 'listed'] });
  const bound = boundLayer(focused, { focused: ['a'], hidden: ['a'] }, doc.vars).filter;
  assert.deepEqual(bound.slice(0, 5), ['let', 'focused', ['literal', ['a']], 'hidden', ['literal', ['a']]]);
  assert.equal(tracks.layers.find((l) => l.id === 'tracks-line').metadata['holdmytrack:role'], 'track');
  assert.equal(tracks.sources.tracks.tiles, '/tiles/v1/tracks/{z}/{x}/{y}.mvt?cv=abcd1234.7');
  assert.ok(doc.groups.indexOf(tracks) < doc.groups.indexOf(groupOf(doc, 'route-bands')), 'under the bands');
  for (const id of ['tracks-casing', 'tracks-line', 'tracks-arrows']) {
    assert.equal(viewFor(doc, 'normal', false).layout[id].visibility, 'visible');
    assert.equal(viewFor(doc, 'fog', false).layout[id].visibility, 'none');
  }
});

test('the focused halo is the opposite of the map under it', () => {
  const casing = (d, satellite) => viewFor(d, 'normal', satellite).paint['tracks-casing']['line-color'];
  const dark = buildLayers({ flavor: 'black', dark: true, tileVersion: '', lang: 'en' });
  assert.deepEqual([casing(doc, false), casing(doc, true), casing(dark, false)], ['#202b25', '#14140e', '#a39e93']);
  assert.equal(groupOf(dark, 'tracks').layers.find((l) => l.id === 'tracks-casing').paint['line-color'], '#a39e93');
});

test('over imagery, every track is bright with a dark outline, and off it nothing changes', () => {
  const dark = buildLayers({ flavor: 'black', dark: true, tileVersion: '', lang: 'en' });
  const tracks = groupOf(doc, 'tracks');
  assert.equal(tracks.layers[0].id, 'tracks-outline');
  assert.equal(tracks.layers[0].layout.visibility, 'none', 'off until a view says otherwise');
  assert.deepEqual(tracks.layers[0].filter, tracks.layers.find((l) => l.id === 'tracks-line').filter);
  for (const d of [doc, dark]) {
    const over = viewFor(d, 'normal', true);
    const plain = viewFor(d, 'normal', false);
    assert.equal(over.layout['tracks-outline'].visibility, 'visible');
    assert.equal(plain.layout['tracks-outline'].visibility, 'none');
    assert.equal(viewFor(d, 'fog', true).layout['tracks-outline'].visibility, 'none');
    for (const id of ['tracks-line', 'tracks-focused']) {
      assert.equal(over.paint[id]['line-color'], '#ffc533');
      assert.equal(plain.paint[id]['line-color'], '#b07e2e');
    }
    assert.deepEqual([over.paint['tracks-hover']['line-color'], plain.paint['tracks-hover']['line-color']], ['#ffe08a', '#93691f']);
    assert.deepEqual([over.paint['tracks-line']['line-opacity'], plain.paint['tracks-line']['line-opacity']], [1, 0.9]);
    assert.deepEqual([over.paint['tracks-arrows']['text-color'], plain.paint['tracks-arrows']['text-color']], ['#14140e', '#ffffff']);
  }
});

test('over imagery, the pace bands are brighter on a dark outline, and off it nothing changes', () => {
  const dark = buildLayers({ flavor: 'black', dark: true, tileVersion: '', lang: 'en' });
  const green = (view) => view.paint['route-bands-line']['line-color'].at(5);
  assert.equal(groupOf(doc, 'route-bands').layers[0].layout.visibility, 'none', 'off until a view says otherwise');
  assert.deepEqual(groupOf(doc, 'route-bands').layers[0].filter, ['has', 'route']);
  for (const d of [doc, dark]) {
    const over = viewFor(d, 'normal', true);
    const plain = viewFor(d, 'normal', false);
    assert.deepEqual([green(over), green(plain)], ['#3df08a', '#38a169']);
    assert.deepEqual([over.layout['route-bands-outline'].visibility, plain.layout['route-bands-outline'].visibility], ['visible', 'none']);
    assert.equal(viewFor(d, 'fog', true).layout['route-bands-outline'].visibility, 'none');
    assert.deepEqual([over.paint['route-bands-arrows']['text-color'], plain.paint['route-bands-arrows']['text-color']], ['#14140e', '#ffffff']);
  }
});

test('arrows ride the route line over the bands, never a band run, as translucent text skipping tight bends, pointing along the line', () => {
  const bands = groupOf(doc, 'route-bands');
  assert.deepEqual(bands.layers.map((l) => l.id), ['route-bands-outline', 'route-bands-line', 'route-bands-arrows']);
  const [, line, arrows] = bands.layers;
  assert.deepEqual([line.filter, arrows.filter], [['has', 'band'], ['has', 'route']]);
  assert.equal(arrows.layout['symbol-placement'], 'line');
  assert.equal(arrows.layout['text-field'], '\uE000\uE000\uE000');
  assert.deepEqual(arrows.layout['text-font'], ['literal', [CHEVRON_FONT]]);
  assert.equal(arrows.layout['text-size'], line.paint['line-width']);
  assert.equal(arrows.layout['text-keep-upright'], false);
  assert.ok(arrows.layout['text-max-angle'] < 45, 'tighter than the default');
  assert.ok(arrows.paint['text-opacity'] > 0 && arrows.paint['text-opacity'] < 1);
  assert.equal(viewFor(doc, 'fog', false).layout['route-bands-arrows'].visibility, 'none');
});

test('the spots go on top, behind one switch, their badges named with the colors to draw them in', () => {
  const spots = groupOf(doc, 'spots');
  assert.equal(spots.placement, 'top');
  assert.equal(doc.groups.at(-3), spots, 'under only the searched place and the live recording');
  assert.deepEqual(spots.layers.map((l) => l.id), ['spots-area-fill', 'spots-area-line', 'spots-circle-line', 'spots-in-area-icons', 'spots-icons']);
  for (const layer of spots.layers) assert.equal(layer.metadata['holdmytrack:toggle'], 'spots');
  assert.deepEqual(spots.sources['spots-in-area'], { type: 'geojson' });
  const icons = spots.layers.find((l) => l.id === 'spots-icons');
  assert.deepEqual(icons.metadata['holdmytrack:images']['spot-dog_park-captured'], { category: 'dog_park', fill: '#b07e2e', ring: '#7d5820', ink: '#ffffff' });
  assert.equal(Object.keys(icons.metadata['holdmytrack:images']).length, 12);
  assert.deepEqual(icons.metadata['holdmytrack:vars']['icon-image'], ['captured']);
  assert.equal(doc.vars.captureTarget, -1);
  // Fog mutes labels, never the badges: every mode draws them alike, softened only on the dark map.
  const dark = buildLayers({ flavor: 'dark', dark: true, tileVersion: '', lang: 'en' });
  for (const [d, base, opacity] of [[doc, 'plain', 1], [doc, 'satellite', 1], [dark, 'plain', 0.85], [dark, 'satellite', 1]]) {
    for (const mode of MODES) for (const id of ['spots-icons', 'spots-in-area-icons']) assert.deepEqual(d.views[base][mode].paint[id], { 'icon-opacity': opacity }, `${base} ${mode} ${id}`);
  }
});


test('every bold track carries the pace bands\' arrows, pointing along it, and never a hidden one', () => {
  const arrows = groupOf(doc, 'tracks').layers.find((l) => l.id === 'tracks-arrows');
  const bandArrows = groupOf(doc, 'route-bands').layers.find((l) => l.id === 'route-bands-arrows');
  assert.equal(arrows.layout['text-field'], bandArrows.layout['text-field']);
  const focused = groupOf(doc, 'tracks').layers.find((l) => l.id === 'tracks-focused');
  assert.equal(arrows.layout['text-size'], focused.paint['line-width']);
  assert.deepEqual(arrows.metadata['holdmytrack:vars'], { filter: ['focused', 'hidden', 'capped', 'listed'] });
  const tracksFocused = groupOf(doc, 'tracks').layers.find((l) => l.id === 'tracks-focused');
  assert.deepEqual(arrows.filter, tracksFocused.filter);
});
test("over satellite imagery the places' borders are drawn stronger, still under the hovered one", () => {
  const border = (satellite) => viewFor(doc, 'fog', satellite).paint['county-fog-border'];
  const resting = (expr) => expr[3];
  assert.ok(resting(border(true)['line-opacity']) > resting(border(false)['line-opacity']));
  assert.ok(resting(border(true)['line-width']) > resting(border(false)['line-width']));
  assert.ok(border(true)['line-opacity'][2] > resting(border(true)['line-opacity']));
});

test("an app's recording goes over everything, the same in every mode, its line and position from one source", () => {
  const live = groupOf(doc, 'live');
  assert.equal(live.placement, 'top');
  assert.equal(doc.groups.at(-1), live);
  assert.deepEqual(live.sources, { 'live-recording': { type: 'geojson' } });
  assert.deepEqual(live.layers.map((l) => [l.id, l.metadata?.['holdmytrack:role']]), [['live-recording-casing', 'live-casing'], ['live-recording-line', 'live'], ['live-recording-position', undefined]]);
  const [casing, line] = live.layers;
  assert.ok(casing.paint['line-width'] > line.paint['line-width'], 'the casing shows on each side');
  for (const base of ['plain', 'satellite']) for (const mode of MODES) for (const l of live.layers) assert.equal(doc.views[base][mode].layout[l.id], undefined, `${base} ${mode} ${l.id}`);
});

test('plans go dashed over the tracks, the focused one wider with its ends, from one source the client fills', () => {
  const plans = groupOf(doc, 'plans');
  assert.deepEqual(plans.sources, { plans: { type: 'geojson' } });
  assert.equal(plans.placement, 'beneath-labels');
  assert.ok(doc.groups.indexOf(plans) > doc.groups.indexOf(groupOf(doc, 'route-bands')));
  assert.equal(doc.vars.focusedPlan, null);
  const layer = (id) => plans.layers.find((l) => l.id === id);
  assert.ok(layer('plans-focused').paint['line-width'] > layer('plans-line').paint['line-width']);
  for (const id of ['plans-line', 'plans-focused']) assert.equal(layer(id).paint['line-dasharray'][0], 'literal');
  for (const id of ['plans-focused-casing', 'plans-focused', 'plans-ends']) assert.deepEqual(layer(id).metadata['holdmytrack:vars'], { filter: ['focusedPlan'] });
  // Dark dashes on the light map, light ones over imagery.
  assert.deepEqual([false, true].map((satellite) => viewFor(doc, 'normal', satellite).paint['plans-line']['line-color']), ['#202b25', '#ffffff']);
  for (const l of plans.layers) assert.equal(viewFor(doc, 'fog', false).layout[l.id].visibility, 'none');
});

test('a picked place is pinned over every label, in colors the client draws its pin in', () => {
  assert.equal(doc.groups.at(-2).id, 'searched-place', 'under only the live recording');
  const [pin] = doc.groups.at(-2).layers;
  assert.equal(pin.layout['icon-anchor'], 'bottom');
  assert.deepEqual(pin.metadata['holdmytrack:pin'], { fill: '#b07e2e', ring: '#ffffff' });
  assert.equal(pin.metadata['holdmytrack:images'], undefined, 'the apps read those as Spots badges');
});
