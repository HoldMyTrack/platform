/**
 * End-to-end flows over the map's state rules: an upload reaching an empty account, Dates
 * narrowing the list and keeping the selection, a Trip opened and closed by Back, a route edit's
 * reprocess, a delete, the list following the map from zoom 4, the Dates menu, the editing panel
 * outliving its track's row, the header's menus closing, place search, a drawing saved, a plan drawn, changed and deleted, a route mended and split, a crowded one edited by its slider, the list kept under the phone's editing sheet, the tour's offer and header link, and the bell.
 * Each run signs up a fresh account, uploads the sample files, and deletes the account at the end.
 *
 *   npm run verify:map
 *
 * Needs the API and the worker running: uploads are parsed by a job.
 */
import { spawn } from 'node:child_process';
import { after, afterEach, before, beforeEach, describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { signUpAndIn } from './signUp.mjs';

const PORT = 5181;
const BASE = `http://localhost:${PORT}`;
const API_BASE = process.env.VITE_API_BASE_URL ?? 'http://localhost:8080';
const EMAIL = `flows-${Date.now()}-${process.pid}@holdmytrack.local`;
const PASSWORD = 'flows-test-password';
// Served from services/server/internal/web/static/testing, dated 1, 5 and 6 Oct 2026.
const SAMPLES = ['west-side.gpx', 'evening-loop.tcx', 'mill-creek-falls.fit'];

let server;
let browser;
let context;
let page;

const rows = () => page.locator('li[data-track-id]');
const checkedBoxes = () => page.locator('li[data-track-id] input.tracks-panel__checkbox:checked');
const hiddenRows = () => page.locator('li.tracks-panel__row--hidden');
const row = (id) => page.locator(`li[data-track-id="${id}"]`);

/** Opens a section of Draw's or Edit's panel (`PanelSection.tsx`), unless it is open. */
async function openSection(panel, id) {
  const toggle = panel.getByTestId(id);
  if ((await toggle.getAttribute('aria-expanded')) !== 'true') await toggle.click();
}

async function waitForServer(url, timeoutMs = 60_000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    try {
      if ((await fetch(url)).ok) return;
    } catch {
      // not up yet
    }
    if (Date.now() > deadline) throw new Error(`dev server never became ready at ${url}`);
    await new Promise((r) => setTimeout(r, 250));
  }
}

async function call(method, path, data) {
  const res = await context.request.fetch(`${API_BASE}/v2${path}`, { method, data });
  if (!res.ok()) throw new Error(`${method} ${path}: ${res.status()} ${await res.text()}`);
  return res.status() === 204 ? null : res.json();
}

/** The account's tracks, newest first, once none is pending. */
async function settledTracks(expected, timeoutMs = 90_000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const { tracks } = await call('GET', '/tracks');
    if (tracks.length === expected && tracks.every((a) => !a.pending)) return tracks;
    if (Date.now() > deadline) throw new Error(`expected ${expected} settled tracks, have ${JSON.stringify(tracks.map((a) => [a.id, a.pending]))}`);
    await new Promise((r) => setTimeout(r, 500));
  }
}

/** The map framed on every track, and the list following it (docs/SPEC.md FR-5.11). A camera
 *  move from here counts as the user's. */
async function viewAll() {
  const { tracks } = await call('GET', '/tracks');
  const boxes = tracks.map((a) => a.bbox).filter(Boolean);
  const box = [Math.min(...boxes.map((b) => b[0])), Math.min(...boxes.map((b) => b[1])), Math.max(...boxes.map((b) => b[2])), Math.max(...boxes.map((b) => b[3]))];
  await page.evaluate((b) => window.__holdmytrack.fitBounds([[b[0], b[1]], [b[2], b[3]]], { padding: 80, animate: false }), box);
  await page.waitForFunction((n) => document.querySelectorAll('li[data-track-id]').length === n, tracks.length, { timeout: 30_000 });
}

/** The Dates flight's request: only it asks without an area. */
const flightRequest = (url) => url.pathname.endsWith('/v2/tracks/area') && !url.searchParams.has('bbox');

/** Holds the answers to `matching` requests on `p` until `answer()`. */
async function holdAnswers(p, matching) {
  let answer;
  const held = new Promise((resolve) => (answer = resolve));
  let asked;
  const asking = new Promise((resolve) => (asked = resolve));
  const hold = async (route) => {
    asked();
    await held;
    // The app may have dropped the request by now.
    await route.continue().catch(() => {});
  };
  await p.route(matching, hold);
  return {
    asking,
    answer,
    release: async () => {
      answer();
      await p.unroute(matching, hold);
    },
  };
}

/** `promise`, or an error saying `what` once `ms` have passed. */
function within(promise, ms, what) {
  let timer;
  const late = new Promise((_, reject) => (timer = setTimeout(() => reject(new Error(what)), ms)));
  return Promise.race([promise, late]).finally(() => clearTimeout(timer));
}

/** `text`, or what takes its place 5 seconds into a lookup: a page drawing its map without a GPU can freeze for longer. */
const orSlow = (text) => new RegExp(`${text}|This can take 20 seconds`);

/** Holds every write to a track until `now()`, then refuses it. */
async function holdSaves() {
  let now;
  const held = new Promise((resolve) => (now = resolve));
  const refuse = async (route) => {
    if (route.request().method() === 'GET') return route.fallback();
    await held;
    return route.fulfill({ status: 500, json: { error: 'internal', message: 'Not now' } });
  };
  await page.route('**/v2/tracks/*', refuse);
  return { now, done: () => page.unroute('**/v2/tracks/*', refuse) };
}

/** The area list's request, which names the view it's for. */
const listRequest = (url) => url.pathname.endsWith('/v2/tracks/area') && url.searchParams.has('bbox');

const mapCenter = (p) => p.evaluate(() => window.__holdmytrack.getCenter().toArray());

/** Drags the map by hand and returns the center it settles on. */
async function dragMap(p) {
  const canvas = await p.locator('.maplibregl-canvas').boundingBox();
  const [x, y] = [canvas.x + canvas.width / 2, canvas.y + canvas.height / 2];
  const start = await mapCenter(p);
  await p.mouse.move(x, y);
  await p.mouse.down();
  await p.mouse.move(x + 120, y + 60, { steps: 5 });
  await p.mouse.up();
  await p.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
  const moved = await mapCenter(p);
  assert.notDeepEqual(moved, start);
  return moved;
}

/** Zooms the map by one wheel tick, off its middle so the center moves, and returns the center it settles on. */
async function scrollMap(p) {
  const canvas = await p.locator('.maplibregl-canvas').boundingBox();
  const start = await mapCenter(p);
  await p.mouse.move(canvas.x + canvas.width / 2 + 60, canvas.y + canvas.height / 2 + 30);
  await p.mouse.wheel(0, -100);
  return settledAway(p, start);
}

/** The center the map settles on once it has left `start`. */
async function settledAway(p, start) {
  await p.waitForFunction(
    ([lng, lat]) => {
      const map = window.__holdmytrack;
      const c = map.getCenter();
      return !map.isMoving() && (c.lng !== lng || c.lat !== lat);
    },
    start,
    { timeout: 10_000 },
  );
  return mapCenter(p);
}

/** Find my location, somewhere no sample track is. */
async function findLocation(p) {
  await context.grantPermissions(['geolocation']);
  await context.setGeolocation({ longitude: -80.5, latitude: 40.5 });
  const start = await mapCenter(p);
  await p.locator('.maplibregl-ctrl-geolocate').click();
  return settledAway(p, start);
}

/** Waits for the map to settle on the track's `bbox`, close up. */
const settledOn = (p, bbox) =>
  p.waitForFunction(
    (b) => {
      const map = window.__holdmytrack;
      const { lng, lat } = map.getCenter();
      return !map.isMoving() && map.getZoom() > 8 && lng > b[0] && lng < b[2] && lat > b[1] && lat < b[3];
    },
    bbox,
    { timeout: 15_000 },
  );

/** Focuses the oldest listed track by its row. */
async function focusRow(p) {
  const start = await mapCenter(p);
  await p.locator('li[data-track-id] .tracks-panel__text').last().click();
  return settledAway(p, start);
}

before(async () => {
  // Vite allows one dev server per project; this suite's must start whatever else runs here,
  // the other suite's or `npm run dev`.
  server = spawn('npx', ['vite', '--port', String(PORT), '--strictPort', '--bypass-lock'], {
    cwd: new URL('..', import.meta.url).pathname,
    stdio: 'ignore',
  });
  await waitForServer(BASE);
  browser = await chromium.launch({ args: process.env.PW_CHROMIUM_ARGS?.split(/\s+/) ?? [] });
  context = await browser.newContext({ viewport: { width: 1280, height: 800 }, deviceScaleFactor: 1 });
  await signUpAndIn(context.request, API_BASE, EMAIL, PASSWORD);
  // A fresh account opens on the first-run setup until it has a Country (FR-1.7).
  await call('PATCH', '/account/settings', { display_name: '', country: 'US', timezone: 'America/New_York' });
  page = await context.newPage();
  // Zoom 6 over the samples' region: from zoom 4 the list follows the map (docs/SPEC.md FR-5.11).
  await page.goto(`${BASE}/#map=6.00/41.45/-81.70&theme=light`);
  await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 }).catch(async (err) => {
    await page.screenshot({ path: new URL('./screenshots/flows-before.png', import.meta.url).pathname });
    console.error('URL', page.url());
    throw err;
  });
});

after(async () => {
  try {
    await call('DELETE', '/account', { email: EMAIL });
  } catch (err) {
    console.error('could not delete the flows account', err);
  }
  await browser?.close();
  server?.kill('SIGTERM');
});

describe('map flows', () => {
  let ids;

  // A failed flow leaves a screenshot, which CI uploads, and no drawing: Draw would bring it back in
  // the flows after it, and they would fail too.
  afterEach(async (t) => {
    if (t.passed) return;
    const name = t.name.replace(/[^a-z0-9]+/gi, '-').slice(0, 60);
    await page.screenshot({ path: new URL(`./screenshots/flows-failed-${name}.png`, import.meta.url).pathname }).catch((err) => console.error('no screenshot of the failure', err));
    // Off the map first, or Draw still open would store the drawing again.
    await page.goto(`${BASE}/help`);
    await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('hmt_draw_draft:')).forEach((k) => localStorage.removeItem(k)));
    await page.goto(`${BASE}/#map=12.00/41.45/-81.70&theme=light`);
    await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
  });

  it('1. an empty account picks up its first upload in the area in view', async () => {
    assert.equal(await rows().count(), 0);
    for (const name of SAMPLES) {
      const sample = await context.request.get(`${API_BASE}/static/testing/${name}`);
      assert.ok(sample.ok(), `sample ${name}: ${sample.status()}`);
      const upload = await context.request.post(`${API_BASE}/v2/tracks/upload`, {
        multipart: { file: { name, mimeType: 'application/octet-stream', buffer: await sample.body() } },
      });
      assert.ok(upload.ok(), `upload ${name}: ${upload.status()} ${await upload.text()}`);
    }
    const tracks = await settledTracks(SAMPLES.length);
    ids = Object.fromEntries(tracks.map((a) => [a.started_at.slice(0, 10), a.id]));
    // What the header's Upload menu sends once its imports are done.
    await page.evaluate(() => window.dispatchEvent(new Event('hmt:imports-changed')));
    await rows().nth(SAMPLES.length - 1).waitFor({ timeout: 30_000 });
    assert.equal(await rows().count(), SAMPLES.length);
  });

  it('2. Dates narrow the list, keeping the checked group and the hidden tracks on what stays', async () => {
    const boxes = page.locator('li[data-track-id] input.tracks-panel__checkbox');
    // Newest first: 6 and 5 Oct.
    await boxes.nth(0).check();
    await boxes.nth(1).check();
    await page.locator('.tracks-panel__visibility').click();
    assert.equal(await checkedBoxes().count(), 2);
    assert.equal(await hiddenRows().count(), 2);
    await page.getByTestId('dates-filter').click();
    await page.getByTestId('dates-after').fill('2026-10-05');
    await page.getByTestId('dates-after').press('Enter');
    await page.waitForFunction(() => document.querySelectorAll('li[data-track-id]').length === 2, undefined, { timeout: 30_000 });
    assert.equal(await row(ids['2026-10-01']).count(), 0);
    assert.equal(await checkedBoxes().count(), 2);
    assert.equal(await hiddenRows().count(), 2);
    await page.keyboard.press('Escape');
    await page.getByTestId('dates-filter-clear').click();
    assert.equal((await page.getByTestId('dates-filter').textContent()).trim(), 'Dates');
  });

  it('3. the Trips tab opens the newest Trip in the URL, and Back returns to the area', async () => {
    await call('POST', '/trips', { name: 'Flows trip', track_ids: [ids['2026-10-01'], ids['2026-10-06']] });
    // The flight onto the Trip starts in an effect after its list renders, so a still camera seen
    // with the rows may be one that hasn't set off yet: watch for the move itself. Only the app's
    // own flights (bbox.ts APP_FLIGHT) count, not a resize or another move.
    await page.evaluate(() => {
      const map = window.__holdmytrack;
      const flight = { state: 'waiting', since: Date.now() };
      const start = (e) => {
        if (e.appFlight === true && flight.state === 'waiting') flight.state = 'moving';
      };
      const end = (e) => {
        if (e.appFlight === true && flight.state === 'moving') flight.state = 'done';
      };
      flight.stop = () => {
        map.off('movestart', start);
        map.off('moveend', end);
      };
      map.on('movestart', start);
      map.on('moveend', end);
      window.__tripFlight = flight;
    });
    try {
      await page.getByRole('tab', { name: 'Trips' }).click();
      await page.waitForURL(/[?&]trip=/, { timeout: 30_000 });
      await page.waitForFunction(() => document.querySelectorAll('li[data-track-id]').length === 2, undefined, { timeout: 30_000 });
      await row(ids['2026-10-01']).waitFor({ timeout: 30_000 });
      assert.equal(await row(ids['2026-10-05']).count(), 0);
      // The grace period for a flight that never sets off starts once the rows are in.
      await page.evaluate(() => (window.__tripFlight.since = Date.now()));
      // Back reads the area under the camera, so the camera has to finish framing the Trip first:
      // the flight done, or none set off a few seconds after the rows, the camera already framing it.
      await page.waitForFunction(
        () => {
          const flight = window.__tripFlight;
          if (window.__holdmytrack.isMoving()) return false;
          return flight.state === 'done' || (flight.state === 'waiting' && Date.now() - flight.since > 3000);
        },
        undefined,
        { timeout: 30_000 },
      );
      await page.goBack();
      await page.waitForURL((url) => !url.searchParams.has('trip'), { timeout: 30_000 });
      assert.equal(await page.getByRole('tab', { name: 'Tracks' }).getAttribute('aria-selected'), 'true');
      // The area is wherever the Trip left the camera, which frames both of its tracks.
      await row(ids['2026-10-01']).waitFor({ timeout: 30_000 });
      await row(ids['2026-10-06']).waitFor({ timeout: 30_000 });
    } finally {
      await page.evaluate(() => {
        window.__tripFlight?.stop();
        delete window.__tripFlight;
      });
      // The Trips tab's first-time card floats over the list's top rows until put away, so it goes
      // even when this flow fails, or every flow after it fails too. A failure here is reported
      // without hiding the flow's own.
      try {
        const card = page.getByTestId('tour-card');
        if (await card.count()) await card.locator('.tour-card__close').click({ timeout: 10_000 });
      } catch (err) {
        console.error('flow 3: the Trips tour card could not be put away:', err);
      }
    }
  });

  it('4. an applied track edit goes Pending, and the poll picks up the shorter track', async () => {
    const id = ids['2026-10-05'];
    await viewAll();
    // Flow 1's three uploads pop up first: read together with the edit, they would push it out.
    const count = page.locator('.bell-menu__count');
    await page.evaluate(() => window.dispatchEvent(new Event('hmt:notifications-changed')));
    await count.waitFor();
    const listed = await count.textContent();
    const before = (await call('GET', '/tracks')).tracks.find((a) => a.id === id).distance_meters;
    const metaBefore = await row(id).locator('.tracks-panel__meta').textContent();
    await row(id).locator('.tracks-panel__text').click();
    await page.locator('.tracks-panel__edit').click();
    await openSection(page, 'edit-section-route');
    await page.getByTestId('edit-route-tool-chop').click();
    const startKnob = page.getByLabel('Start of range');
    await startKnob.waitFor({ timeout: 30_000 });
    // With the whole track between the knobs it says why it waits.
    assert.equal(await page.getByTestId('edit-route-reason').textContent(), 'Narrow the section to keep a part of it.');
    const max = Number(await startKnob.getAttribute('max'));
    await startKnob.fill(String(Math.round(max / 2)));
    await page.getByTestId('edit-route-apply').click();
    const saved = page.locator('.toast', { hasText: 'Route edit saved' }).waitFor({ timeout: 60_000 });
    await page.getByTestId('edit-save').click();
    await page.getByTestId('edit-panel').waitFor({ state: 'detached', timeout: 30_000 });
    // The row comes back from Pending on its own, with the shorter distance.
    await page.waitForFunction(
      (rowId) => {
        const el = document.querySelector(`li[data-track-id="${rowId}"]`);
        return el !== null && !el.classList.contains('tracks-panel__row--pending');
      },
      id,
      { timeout: 60_000 },
    );
    const [after] = (await settledTracks(SAMPLES.length)).filter((a) => a.id === id);
    assert.ok(after.distance_meters < before, `distance ${after.distance_meters} not below ${before}`);
    await page.waitForFunction(
      ({ rowId, text }) => document.querySelector(`li[data-track-id="${rowId}"] .tracks-panel__meta`)?.textContent !== text,
      { rowId: id, text: metaBefore },
      { timeout: 30_000 },
    );
    await saved;
    assert.equal(await count.textContent(), listed, 'a saved edit is not counted');
  });

  it("a focused or checked track that goes Pending can't be edited until it is back", async () => {
    const id = ids['2026-10-05'];
    const edit = page.locator('.tracks-panel__edit');
    let pending = true;
    const list = (url) => listRequest(url);
    const answers = async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      return route.fulfill({ response, json: { ...body, tracks: body.tracks.map((a) => (a.id === id ? { ...a, pending } : a)) } });
    };
    const poll = (route) => route.fulfill({ json: { pending: pending ? [id] : [] } });
    const goesPending = async () => {
      pending = true;
      await scrollMap(page);
      await page.locator(`li[data-track-id="${id}"].tracks-panel__row--pending`).waitFor({ timeout: 20_000 });
    };
    const comesBack = async () => {
      pending = false;
      await page.locator(`li[data-track-id="${id}"]:not(.tracks-panel__row--pending)`).waitFor({ timeout: 30_000 });
      assert.equal(await edit.isDisabled(), false);
    };
    await viewAll();
    await page.locator('.tracks-panel__edit:not([disabled])').waitFor();
    await page.route(list, answers);
    await page.route('**/v2/tracks/pending*', poll);
    try {
      await goesPending();
      assert.equal(await edit.isDisabled(), true);
      assert.equal(await edit.getAttribute('title'), 'This track is still being processed');
      await comesBack();
      for (const key of ['2026-10-05', '2026-10-06']) await row(ids[key]).locator('.tracks-panel__checkbox').check();
      await goesPending();
      assert.equal(await edit.isDisabled(), true);
      assert.equal(await edit.getAttribute('title'), 'Some of these tracks are still being processed');
      await comesBack();
      for (const key of ['2026-10-05', '2026-10-06']) await row(ids[key]).locator('.tracks-panel__checkbox').uncheck();
    } finally {
      await page.unroute(list, answers);
      await page.unroute('**/v2/tracks/pending*', poll);
    }
  });

  it('a saved Private location says how many tracks it went over, and the row opens the Privacy tab', async () => {
    const [track] = (await call('GET', '/tracks')).tracks.filter((t) => t.bbox);
    const location = await call('POST', '/private-locations', { name: 'Flow home', lon: track.bbox[0], lat: track.bbox[1], radius_m: 2000 });
    const toast = page.locator('.toast', { hasText: 'Private location “Flow home”' });
    await toast.waitFor({ timeout: 60_000 });
    assert.match(await toast.locator('.notice__main').textContent(), /: \d+ tracks? checked$/);
    assert.equal(await toast.locator('a').getAttribute('href'), '/?private-locations');
    await toast.locator('.toast__close').click();
    await call('DELETE', `/private-locations/${location.id}`);
    const gone = page.locator('.toast', { hasText: 'Private location deleted' });
    await gone.waitFor({ timeout: 60_000 });
    await gone.locator('.toast__close').click();
    await settledTracks(SAMPLES.length);
  });

  it('5. a deleted track leaves the list, the map and the selection', async () => {
    const id = ids['2026-10-06'];
    await row(id).locator('input.tracks-panel__checkbox').check();
    await page.locator('.tracks-panel__delete').click();
    await page.locator('.confirm-dialog__confirm').click();
    await row(id).waitFor({ state: 'detached', timeout: 30_000 });
    assert.equal(await checkedBoxes().count(), 0);
    const { tracks } = await call('GET', '/tracks');
    assert.equal(tracks.some((a) => a.id === id), false);
  });

  it('6. the list follows the map from zoom 4, and further out asks to zoom in', async () => {
    await viewAll();
    // Zoom 6 over open ocean: the list follows on its own.
    await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [0, 0], zoom: 6 }));
    await page.waitForFunction(() => document.querySelectorAll('li[data-track-id]').length === 0, undefined, { timeout: 30_000 });
    // No track is drawn below zoom 4, so there's nothing to list.
    await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [-81.7, 41.45], zoom: 3 }));
    await page.getByText('Zoom in to see your tracks.').waitFor({ timeout: 10_000 });
    assert.equal(await rows().count(), 0);
  });

  it('7. the Dates menu offers the first track as a hint, and ✕ clears it without moving the camera', async () => {
    await viewAll();
    await page.getByTestId('dates-filter').click();
    assert.match(await page.locator('.tracks-panel__date-hint').first().textContent(), /Oct 1, 2026/);
    await page.getByTestId('dates-before').fill('2026-10-01');
    await page.getByTestId('dates-before').press('Enter');
    await page.waitForFunction(() => document.querySelectorAll('li[data-track-id]').length === 1, undefined, { timeout: 30_000 });
    assert.match(await page.getByTestId('dates-filter').textContent(), /Until Oct 1/);
    await page.keyboard.press('Escape');
    // Setting Dates flew the camera onto the match; clearing them must leave it where it landed.
    await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
    const center = await page.evaluate(() => window.__holdmytrack.getCenter().toArray());
    await page.getByTestId('dates-filter-clear').click();
    assert.equal((await page.getByTestId('dates-filter').textContent()).trim(), 'Dates');
    assert.deepEqual(await page.evaluate(() => window.__holdmytrack.getCenter().toArray()), center);
  });

  // A lone wheel tick's move comes without its DOM event (bbox.ts's onPersonMove).
  const personMoves = [
    ['one wheel tick', scrollMap],
    ['a drag', dragMap],
    ['Find my location', findLocation],
    ['focusing a row', focusRow],
  ];
  for (const [how, move] of personMoves) {
    it(`a late Dates answer leaves the map where the person moved it by ${how}`, async () => {
      await viewAll();
      const flight = await holdAnswers(page, flightRequest);
      try {
        // Both tracks match, so the flight would frame the two and no single one.
        await page.getByTestId('dates-filter').click();
        await page.getByTestId('dates-after').fill('2026-10-01');
        await page.getByTestId('dates-after').press('Enter');
        await flight.asking;
        await page.keyboard.press('Escape');
        const moved = await move(page);
        flight.answer();
        // Longer than the flight takes to start and land.
        await page.waitForTimeout(1500);
        assert.deepEqual(await mapCenter(page), moved);
      } finally {
        await flight.release();
        // Left set, the next flow's Dates would change nothing and ask nothing.
        await page.getByTestId('dates-filter-clear').click();
      }
      await viewAll();
    });
  }

  it('focusing a row the new Dates leave out does not stop their flight', async () => {
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === ids['2026-10-01']);
    await viewAll();
    const flight = await holdAnswers(page, flightRequest);
    const list = await holdAnswers(page, listRequest);
    try {
      await page.getByTestId('dates-filter').click();
      await page.getByTestId('dates-before').fill('2026-10-01');
      await page.getByTestId('dates-before').press('Enter');
      await flight.asking;
      await page.keyboard.press('Escape');
      // The list for the new Dates is on its way, so the old rows are still there to click.
      const start = await mapCenter(page);
      await row(ids['2026-10-05']).locator('.tracks-panel__text').click();
      await settledAway(page, start);
      flight.answer();
      await settledOn(page, bbox);
    } finally {
      await flight.release();
      await list.release();
      await page.getByTestId('dates-filter-clear').click();
    }
    await viewAll();
  });

  it('a wheel at the zoom limit, or a resize after it, does not stop the Dates flight', async () => {
    const id = ids['2026-10-01'];
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === id);
    const zoom = () => page.evaluate(() => window.__holdmytrack.getZoom());
    const canvas = await page.locator('.maplibregl-canvas').boundingBox();
    const scrollOut = async () => {
      await page.mouse.move(canvas.x + canvas.width / 2, canvas.y + canvas.height / 2);
      await page.mouse.wheel(0, 300);
      await page.waitForTimeout(700);
    };
    // The globe holds minZoom at the equator; elsewhere its limit drifts as the map scrolls out.
    await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [0, 0], zoom: window.__holdmytrack.getMinZoom() }));
    const limit = await zoom();
    const flight = await holdAnswers(page, flightRequest);
    const size = page.viewportSize();
    try {
      await page.getByTestId('dates-filter').click();
      await page.getByTestId('dates-before').fill('2026-10-01');
      await page.getByTestId('dates-before').press('Enter');
      await flight.asking;
      await page.keyboard.press('Escape');
      await scrollOut();
      assert.ok(Math.abs((await zoom()) - limit) < 1e-6, 'the map was at its limit');
      await page.setViewportSize({ width: size.width - 100, height: size.height });
      await page.waitForTimeout(500);
      flight.answer();
      await settledOn(page, bbox);
    } finally {
      await flight.release();
      await page.setViewportSize(size);
      await page.getByTestId('dates-filter-clear').click();
    }
    await viewAll();
  });

  it('Dates set while Find my location is still looking win over it', async () => {
    const id = ids['2026-10-01'];
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === id);
    await context.grantPermissions(['geolocation']);
    const flight = await holdAnswers(page, flightRequest);
    try {
      await page.evaluate(() => {
        Object.defineProperty(navigator.geolocation, 'getCurrentPosition', {
          configurable: true,
          value: (found) => (window.__answerLocation = () => found({ coords: { longitude: -80.5, latitude: 40.5, accuracy: 50 }, timestamp: Date.now() })),
        });
      });
      await page.locator('.maplibregl-ctrl-geolocate').click();
      await page.getByTestId('dates-filter').click();
      await page.getByTestId('dates-before').fill('2026-10-01');
      await page.getByTestId('dates-before').press('Enter');
      await flight.asking;
      await page.keyboard.press('Escape');
      const start = await mapCenter(page);
      await page.evaluate(() => window.__answerLocation());
      await settledAway(page, start);
      flight.answer();
      await settledOn(page, bbox);
    } finally {
      await page.evaluate(() => delete navigator.geolocation.getCurrentPosition);
      await flight.release();
      await page.getByTestId('dates-filter-clear').click();
    }
    await viewAll();
  });

  it('a Library link gives up its focus once the person has set other Dates and focused a track', async () => {
    const [linked, picked] = [ids['2026-10-01'], ids['2026-10-05']];
    const pressed = (id) => tab.locator(`li[data-track-id="${id}"] [aria-pressed="true"]`);
    const tab = await context.newPage();
    const list = await holdAnswers(tab, listRequest);
    try {
      await tab.goto(`${BASE}/?track=${linked}&day=2026-10-01#map=5.00/41.45/-81.70`);
      await list.asking;
      await tab.getByTestId('dates-filter').click();
      await tab.getByTestId('dates-after').fill('2026-10-05');
      await tab.getByTestId('dates-after').press('Enter');
      await tab.keyboard.press('Escape');
      list.answer();
      await tab.locator(`li[data-track-id="${picked}"] .tracks-panel__text`).click();
      await pressed(picked).waitFor({ timeout: 10_000 });
      await tab.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
      await tab.getByTestId('dates-filter-clear').click();
      await tab.evaluate(() => window.__holdmytrack.jumpTo({ center: [-81.7, 41.45], zoom: 5 }));
      await tab.locator(`li[data-track-id="${linked}"]`).waitFor({ timeout: 15_000 });
      await tab.waitForTimeout(500);
      assert.equal(await pressed(picked).count(), 1);
      assert.equal(await pressed(linked).count(), 0);
    } finally {
      await list.release();
      await tab.close();
    }
  });

  it('a Library link to a Private track reaches it though the map was moved after a flight to the rest of its day', async () => {
    const id = ids['2026-10-01'];
    const other = ids['2026-10-05'];
    const tracks = (await call('GET', '/tracks')).tracks.filter((t) => t.id === id || t.id === other);
    const { bbox } = tracks.find((t) => t.id === id);
    const tab = await context.newPage();
    const list = await holdAnswers(tab, listRequest);
    try {
      // The day as the flight sees it: the link's track Private, which it leaves out, and another one.
      await tab.route(flightRequest, async (route) => {
        const response = await route.fetch();
        await route.fulfill({ response, json: { ...(await response.json()), tracks: tracks.map((t) => (t.id === id ? { ...t, private: true } : t)) } });
      });
      await tab.goto(`${BASE}/?track=${id}&day=2026-10-01#map=5.00/41.45/-81.70`);
      await tab.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await settledOn(tab, tracks.find((t) => t.id === other).bbox);
      await dragMap(tab);
      list.answer();
      await tab.evaluate(() => window.__holdmytrack.jumpTo({ center: [-81.7, 41.45], zoom: 5 }));
      await settledOn(tab, bbox);
    } finally {
      await list.release();
      await tab.close();
    }
  });

  it('a Library link reaches its track though Dates were set before the map loaded', async () => {
    const id = ids['2026-10-01'];
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === id);
    const tab = await context.newPage();
    const basemap = await holdAnswers(tab, (url) => url.pathname.endsWith('.pmtiles'));
    try {
      // No flight lands, so only the focus can take the map to the track.
      await tab.route(flightRequest, (route) => route.abort());
      await tab.goto(`${BASE}/?track=${id}&day=2026-10-01#map=5.00/41.45/-81.70`);
      await basemap.asking;
      await tab.getByTestId('dates-filter').click();
      await tab.getByTestId('dates-after').fill('2026-10-01');
      await tab.getByTestId('dates-after').press('Enter');
      await tab.getByTestId('dates-filter-clear').waitFor();
      await tab.keyboard.press('Escape');
      basemap.answer();
      await tab.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await settledOn(tab, bbox);
    } finally {
      await basemap.release();
      await tab.close();
    }
  });

  it('a Library link reaches its track though Dates are cleared before the answer', async () => {
    const id = ids['2026-10-01'];
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === id);
    const tab = await context.newPage();
    const flight = await holdAnswers(tab, flightRequest);
    const list = await holdAnswers(tab, listRequest);
    try {
      // Opened on a view the track is in, so the list has it without the flight.
      await tab.goto(`${BASE}/?track=${id}&day=2026-10-01#map=5.00/41.45/-81.70`);
      await flight.asking;
      await tab.getByTestId('dates-filter-clear').click();
      list.answer();
      await settledOn(tab, bbox);
      await tab.locator(`li[data-track-id="${id}"] [aria-pressed="true"]`).waitFor({ timeout: 20_000 });
    } finally {
      await list.release();
      await flight.release();
      await tab.close();
    }
  });

  it('a Library link reaches its track though the person moved the map before the answer', async () => {
    const id = ids['2026-10-01'];
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === id);
    const tab = await context.newPage();
    const flight = await holdAnswers(tab, flightRequest);
    try {
      // No camera in the link, so the map waits on the world.
      await tab.goto(`${BASE}/?track=${id}&day=2026-10-01`);
      await tab.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await flight.asking;
      await scrollMap(tab);
      await dragMap(tab);
      flight.answer();
      await tab.locator(`li[data-track-id="${id}"] [aria-pressed="true"]`).waitFor({ timeout: 30_000 });
      await tab.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
      const [lon, lat] = await mapCenter(tab);
      assert.ok(lon > bbox[0] && lon < bbox[2] && lat > bbox[1] && lat < bbox[3], `center ${lon},${lat}`);
    } finally {
      await flight.release();
      await tab.close();
    }
  });

  it("a map moved after a Library link's flight stays there, and the track is focused once listed", async () => {
    const id = ids['2026-10-01'];
    const { bbox } = (await call('GET', '/tracks')).tracks.find((t) => t.id === id);
    const tab = await context.newPage();
    const list = await holdAnswers(tab, listRequest);
    try {
      await tab.goto(`${BASE}/?track=${id}&day=2026-10-01`);
      await tab.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await tab.waitForFunction(
        (b) => {
          const map = window.__holdmytrack;
          const { lng, lat } = map.getCenter();
          return !map.isMoving() && lng > b[0] && lng < b[2] && lat > b[1] && lat < b[3];
        },
        bbox,
        { timeout: 30_000 },
      );
      const moved = await dragMap(tab);
      list.answer();
      await tab.locator(`li[data-track-id="${id}"] [aria-pressed="true"]`).waitFor({ timeout: 30_000 });
      // Longer than a flight takes to start and land.
      await tab.waitForTimeout(1500);
      assert.deepEqual(await mapCenter(tab), moved);
    } finally {
      await list.release();
      await tab.close();
    }
  });

  it('8. the editing panel outlives its row in the list, and its track edit is still followed until it lands', async () => {
    const id = ids['2026-10-01'];
    await viewAll();
    const before = (await call('GET', '/tracks')).tracks.find((a) => a.id === id).distance_meters;
    await row(id).locator('.tracks-panel__text').click();
    await page.locator('.tracks-panel__edit').click();
    const name = page.getByTestId('edit-panel').getByLabel('Name');
    await name.fill('Kept through a move');
    await openSection(page, 'edit-section-route');
    await page.getByTestId('edit-route-tool-chop').click();
    const startKnob = page.getByLabel('Start of range');
    await startKnob.waitFor({ timeout: 30_000 });
    await startKnob.fill(String(Math.round(Number(await startKnob.getAttribute('max')) / 2)));
    await page.getByTestId('edit-route-apply').click();
    // Open ocean: the list follows the map there and holds no track.
    await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
    await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [0, 0], zoom: 6 }));
    await page.waitForFunction(() => document.querySelectorAll('li[data-track-id]').length === 0, undefined, { timeout: 30_000 });
    assert.equal(await name.inputValue(), 'Kept through a move');
    // The Pending checks, and the days read again once an edit counts as landed.
    const requests = [];
    const record = (request) => {
      const kind = ['/v2/tracks/pending', '/v2/tracks/histogram'].find((path) => request.url().includes(path));
      if (kind) requests.push(kind);
    };
    page.on('request', record);
    await page.getByTestId('edit-save').click();
    await page.getByTestId('edit-panel').waitFor({ state: 'detached', timeout: 30_000 });
    const [after] = (await settledTracks(SAMPLES.length - 1)).filter((a) => a.id === id);
    assert.equal(after.name, 'Kept through a move');
    assert.ok(after.distance_meters < before, `distance ${after.distance_meters} not below ${before}`);
    // The check stops by itself: two of its 2-second intervals pass with no request.
    const deadline = Date.now() + 30_000;
    for (let seen = -1; seen !== requests.length; ) {
      assert.ok(Date.now() < deadline, 'the Pending check never stopped');
      seen = requests.length;
      await page.waitForTimeout(4500);
    }
    page.off('request', record);
    // No list shows the row, so the check alone says the edit has landed: the map reads its data
    // again after the last one, not when the first list came back without the row.
    const lastCheck = requests.lastIndexOf('/v2/tracks/pending');
    assert.ok(lastCheck >= 0, 'the Pending check never ran');
    assert.ok(requests.lastIndexOf('/v2/tracks/histogram') > lastCheck, `nothing was read again after the edit landed: ${requests.join(' ')}`);
    await viewAll();
    assert.equal(await row(id).evaluate((el) => el.classList.contains('tracks-panel__row--pending')), false);
  });

  it("9. the header's menus close on another menu, a click on the map and Escape", async () => {
    await page.goto(`${BASE}/#map=3.00/40.00/-82.00&theme=light`);
    await page.waitForFunction(() => Boolean(window.__holdmytrack));
    const open = () => page.evaluate(() => [...document.querySelectorAll('.page-header details[open]')].map((d) => d.className));
    await page.locator('.user-menu > summary').click();
    assert.deepEqual(await open(), ['header-menu user-menu']);
    await page.locator('.info-menu > summary').click();
    assert.deepEqual(await open(), ['header-menu info-menu']);
    await page.locator('.maplibregl-canvas').click({ position: { x: 400, y: 400 } });
    assert.deepEqual(await open(), []);
    await page.locator('.user-menu > summary').click();
    await page.keyboard.press('Escape');
    assert.deepEqual(await open(), []);
  });

  it("10. an account with tracks is offered the tour once; the header's link starts it in place, and it puts the mode back", async () => {
    // Loaded with tracks from the start, the map offers the tour.
    await page.reload();
    await page.getByTestId('tour-offer').waitFor({ timeout: 60_000 });
    await page.getByTestId('tour-offer-later').click();
    await page.getByTestId('tour-tip').waitFor();
    const activeMode = () => page.getByTestId('map-mode-toggle').locator('[aria-pressed="true"]').textContent();
    // No reload: the marker set on this page survives the click.
    await page.evaluate(() => (window.__tourMarker = true));
    await page.locator('[data-tour-start]').click();
    await page.getByTestId('tour').waitFor();
    assert.equal(await page.evaluate(() => window.__tourMarker), true);
    const step = () => page.getByTestId('tour').getAttribute('data-step');
    const nextTo = async (id) => {
      while ((await step()) !== id) await page.getByTestId('tour-next').click();
    };
    // Plans opens its tab; Draw and Private locations are pointed at, with Tracks back.
    await nextTo('plans');
    assert.equal(await page.getByTestId('tracks-panel-tab-plans').getAttribute('aria-selected'), 'true', 'Plans open');
    await nextTo('draw');
    await nextTo('private');
    assert.equal(await page.getByTestId('private-locations').count(), 0, 'Privacy stays closed');
    // Layers and Places each open their own menu.
    await nextTo('layers');
    assert.ok(await page.getByTestId('map-overlays').locator('.overlays-menu__panel').isVisible(), 'Layers open');
    await nextTo('places');
    assert.ok(await page.getByTestId('map-places').locator('.overlays-menu__panel').isVisible(), 'Places open');
    assert.equal(await page.getByTestId('map-overlays').locator('.overlays-menu__panel').count(), 0, 'Layers closed');
    await nextTo('fog');
    // Fog's button names the level in view too: Fog · State. Its level menu is open.
    assert.match(await activeMode(), /^Fog\b/);
    assert.ok(await page.getByTestId('map-mode-toggle').locator('.overlays-menu__panel').isVisible(), 'Fog levels open');
    // A click on the page doesn't close the Upload menu the step points at.
    await nextTo('add');
    // The click lands on the tour's blocker, as a user's does.
    await page.mouse.click(10, 400);
    // The tour reopens it on the menu's `toggle` event, which fires after the click closes it.
    await page.waitForFunction(() => document.querySelector('.page-header details.upload-menu')?.open === true, undefined, { timeout: 2000 }).catch(() => {});
    assert.equal(await page.locator('.page-header details.upload-menu').evaluate((menu) => menu.open), true, 'Upload stays open');
    await page.getByTestId('tour-back').click();
    await page.keyboard.press('Escape');
    await page.getByTestId('tour').waitFor({ state: 'detached' });
    assert.equal(await activeMode(), 'Normal');
    // Declined once, never offered again; from another page the link opens the map on the tour.
    await page.goto(`${BASE}/profile`);
    await page.locator('[data-tour-start]').click();
    await page.getByTestId('tour').waitFor({ timeout: 60_000 });
    assert.equal(new URL(page.url()).searchParams.has('tour'), false);
    await page.reload();
    await page.waitForFunction(() => Boolean(window.__holdmytrack));
    await page.waitForTimeout(2000);
    assert.equal(await page.getByTestId('tour').count(), 0);
    assert.equal(await page.getByTestId('tour-offer').count(), 0);
  });

  it('11. Info floats over the map, follows the target, gives way to Edit, and closes with Escape or the toolbar', async () => {
    await page.goto(`${BASE}/#map=6.00/41.45/-81.70&theme=light`);
    await page.waitForFunction(() => Boolean(window.__holdmytrack));
    await viewAll();
    const info = page.getByTestId('track-info');
    const firstValue = () => info.locator('.track-info__line dd').nth(1).textContent();
    await row(ids['2026-10-01']).locator('.tracks-panel__text').click();
    await page.locator('.tracks-panel__info').click();
    await info.locator('.track-info__line').first().waitFor({ timeout: 30_000 });
    // No modal: the rows and the map stay in use, and Info follows the toolbar's target.
    assert.equal(await page.locator('dialog[open]').count(), 0);
    await page.screenshot({ path: new URL('./screenshots/flows-track-info.png', import.meta.url).pathname });
    const before = await firstValue();
    await row(ids['2026-10-05']).locator('.tracks-panel__text').click();
    await page.waitForFunction((was) => document.querySelectorAll('[data-testid="track-info"] .track-info__line dd')[1]?.textContent !== was, before, { timeout: 30_000 });
    // Editing takes the map's corner, and Info doesn't come back when it closes.
    await page.locator('.tracks-panel__edit').click();
    await page.getByTestId('edit-panel').waitFor({ timeout: 30_000 });
    assert.equal(await info.count(), 0);
    await page.getByTestId('edit-panel').getByRole('button', { name: 'Close without saving' }).click();
    await page.getByTestId('edit-panel').waitFor({ state: 'detached' });
    assert.equal(await info.count(), 0);
    await page.locator('.tracks-panel__info').click();
    await info.waitFor();
    await page.keyboard.press('Escape');
    await info.waitFor({ state: 'detached' });
    // Without a target the toolbar goes, and Info with it.
    await page.locator('.tracks-panel__info').click();
    await info.waitFor();
    await page.locator('.maplibregl-canvas').click({ position: { x: 100, y: 650 } });
    await info.waitFor({ state: 'detached', timeout: 10_000 });
  });

  it('place search asks on Enter only, and a picked place moves the map with the list following', async () => {
    // Stubbed: the suite never sends a search to Nominatim.
    const asked = [];
    await page.route('**/v2/places/search?**', async (route) => {
      const url = new URL(route.request().url());
      asked.push({ q: url.searchParams.get('q'), bbox: url.searchParams.get('bbox') });
      if (url.searchParams.get('q') === 'Ohio') {
        const place = { name: 'Ohio', detail: 'United States', lat: 40.4, lon: -82.7, bbox: [-84.8, 38.4, -80.5, 42.3] };
        await route.fulfill({ json: { places: Array(10).fill(place), source: 'outlines' } });
        return;
      }
      const outlines = url.searchParams.get('q') === 'Italy';
      await route.fulfill({
        json: outlines
          ? { places: [{ name: 'Italy', detail: '', lat: 42.5, lon: 12.5, bbox: [6.6, 35.5, 18.5, 47.1] }], source: 'outlines' }
          : {
              places: [
                { name: 'Colosseo', detail: 'Piazza del Colosseo, Rome, Lazio, Italy', lat: 41.8902, lon: 12.4922, bbox: [12.4905, 41.8893, 12.4938, 41.8911] },
                { name: 'Colosseo', detail: 'Metro line B, Rome, Lazio, Italy', lat: 41.8915, lon: 12.4893, bbox: [12.4893, 41.8915, 12.4893, 41.8915] },
              ],
              source: 'nominatim',
            },
      });
    });
    try {
      const input = page.getByTestId('place-search-input');
      await input.fill('Colosseum');
      await page.waitForTimeout(500);
      assert.equal(asked.length, 0, 'typing alone sends nothing');
      await input.press('Enter');
      const places = page.getByTestId('place-search-place');
      await places.nth(1).waitFor();
      assert.equal(asked.length, 1);
      assert.equal(asked[0].q, 'Colosseum');
      assert.equal(asked[0].bbox.split(',').length, 4);
      assert.match(await page.getByTestId('place-search-source').innerText(), /Nominatim/);
      // The same search over the same view shows that answer again, however often Enter repeats.
      await input.press('Enter');
      await input.press('Enter');
      await places.nth(1).waitFor();
      assert.equal(asked.length, 1);

      // Picked from the keyboard: the box takes the focus back from the result it closed.
      await places.nth(0).focus();
      await page.keyboard.press('Enter');
      assert.equal(await page.evaluate(() => document.activeElement?.getAttribute('data-testid')), 'place-search-input');
      await page.getByTestId('place-search-results').waitFor({ state: 'detached' });
      await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
      const center = await page.evaluate(() => window.__holdmytrack.getCenter().toArray());
      // The picked place is pinned (searchedPlaceGroup.ts).
      const pin = () => page.evaluate(async () => (await window.__holdmytrack.getSource('searched-place').getData()).features.map((f) => f.geometry.coordinates));
      assert.deepEqual(await pin(), [[12.4922, 41.8902]]);
      assert.ok(Math.abs(center[0] - 12.492) < 0.01 && Math.abs(center[1] - 41.89) < 0.01, `center ${center}`);
      // The list follows the move, as it does a pan: Rome holds none of the samples.
      await page.waitForFunction(() => document.querySelectorAll('li[data-track-id]').length === 0, undefined, { timeout: 30_000 });

      // A click in the box, which kept the focus, shows the last answer again; Escape closes it.
      await input.click();
      await places.nth(0).waitFor();
      await page.keyboard.press('Escape');
      await page.getByTestId('place-search-results').waitFor({ state: 'detached' });
      assert.equal(await input.inputValue(), 'Colosseum');
      // An answer shows only under the text it asked for, and the pin stays only while the box says
      // the search it was picked from: typing over the selected text takes it away at once.
      assert.equal((await pin()).length, 1);
      await input.selectText();
      await page.keyboard.type('Colosseum Rome');
      assert.deepEqual(await pin(), []);
      await page.waitForTimeout(200);
      assert.equal(await page.getByTestId('place-search-place').count(), 0);
      // Back to that text, Enter asks again: the map has moved to the pick since.
      await input.fill('Colosseum');
      await input.press('Enter');
      await places.nth(0).waitFor();
      assert.equal(asked.length, 2);
      await page.keyboard.press('Escape');

      // Sent as the server reads it: a pasted tab is a space.
      await input.fill(' Italy\t');
      await input.press('Enter');
      await page.getByTestId('place-search-source').filter({ hasText: 'Only countries, regions and cities' }).waitFor();
      assert.equal(asked.at(-1).q, 'Italy');
      // Both answers are OpenStreetMap data, so both carry its credit.
      assert.match(await page.getByTestId('place-search-source').innerText(), /OpenStreetMap contributors/);
      // An answer from the outlines is asked again: Nominatim may answer now.
      const before = asked.length;
      await input.press('Enter');
      await page.getByTestId('place-search-source').filter({ hasText: 'Only countries, regions and cities' }).waitFor();
      await page.waitForTimeout(300);
      assert.equal(asked.length, before + 1);
      // The credit shows whole under a list too long for the card.
      await input.fill('Ohio');
      await input.press('Enter');
      await places.nth(9).waitFor();
      const [card, credit] = await Promise.all(['place-search-results', 'place-search-source'].map((id) => page.getByTestId(id).boundingBox()));
      assert.ok(credit.y + credit.height <= card.y + card.height, `credit ends at ${credit.y + credit.height}, the card at ${card.y + card.height}`);
      await input.fill('Italy');
      await input.press('Enter');
      await page.getByTestId('place-search-source').waitFor();
      await page.waitForTimeout(300);
      // A held Enter asks once, however many times it repeats.
      const held = asked.length;
      await input.focus();
      for (let i = 0; i < 4; i++) {
        await page.keyboard.down('Enter');
        await page.waitForTimeout(100);
      }
      await page.keyboard.up('Enter');
      await page.waitForTimeout(300);
      assert.equal(asked.length, held + 1);
      await page.getByTestId('place-search-clear').click();
      assert.equal(await input.inputValue(), '');
      // The box keeps the focus for the next search.
      assert.equal(await page.evaluate(() => document.activeElement?.getAttribute('data-testid')), 'place-search-input');
      assert.equal(await page.getByTestId('place-search-results').count(), 0);

      // Editing takes the controls' place and empties the box, and the pin goes with it.
      await input.fill('Colosseum');
      await input.press('Enter');
      await places.nth(0).click();
      await page.waitForFunction(async () => (await window.__holdmytrack.getSource('searched-place').getData()).features.length === 1, undefined, { timeout: 5_000 });
      await viewAll();
      await row(ids['2026-10-01']).locator('.tracks-panel__text').click();
      await page.locator('.tracks-panel__edit').click();
      await page.getByTestId('edit-panel').waitFor({ timeout: 30_000 });
      assert.deepEqual(await pin(), []);
      await page.getByTestId('edit-panel').getByRole('button', { name: 'Close without saving' }).click();
      await page.getByTestId('edit-panel').waitFor({ state: 'detached' });
      assert.equal(await input.inputValue(), '');
      assert.deepEqual(await pin(), []);
    } finally {
      await page.unroute('**/v2/places/search?**');
    }
    await viewAll();
  });

  it('12. the bell has one notification per pick, pops it up, and keeps a failure marked until it is read', async () => {
    const gpx = (lat) => Buffer.from(`<gpx><trk><trkseg>${[0, 1, 2].map((i) => `<trkpt lat="${lat + i / 1000}" lon="-81.7"><time>2026-10-0${i + 1}T10:00:00Z</time></trkpt>`).join('')}</trkseg></trk></gpx>`);
    const file = (name, buffer) => ({ name, mimeType: 'application/gpx+xml', buffer });
    await page.goto(`${BASE}/help`);
    const bell = page.locator('[data-bell-menu]');
    const toast = page.locator('.toast');
    const choose = (files) => page.locator('.upload-menu__input').setInputFiles(files);
    // The bell's first read, which no pop-up may come from.
    await page.waitForFunction(() => sessionStorage.getItem('hmt.notificationsSince') !== null);
    assert.equal(await toast.count(), 0);
    // What the uploads of flow 1 left: read, so the counts below are this flow's.
    await call('POST', '/notifications/read', {});

    const lone = gpx(41.2);
    await choose([file('lone.gpx', lone)]);
    await toast.filter({ hasText: 'lone.gpx added' }).waitFor({ timeout: 30_000 });
    assert.equal(await toast.count(), 1);
    await toast.waitFor({ state: 'detached', timeout: 15_000 });

    await choose([file('new.gpx', gpx(41.3)), file('again.gpx', lone), file('broken.gpx', Buffer.from('<gpx'))]);
    await toast.filter({ hasText: '1 track added, 1 already uploaded, 1 failed' }).waitFor({ timeout: 30_000 });
    assert.equal(await page.locator('.upload-menu__note').count(), 0, 'the Upload menu says nothing the bell does');
    assert.equal(await bell.locator('.bell-menu__count').textContent(), '2');

    // The pop-up opens the list on its files, which is reading it.
    await toast.locator('.notice__main').click();
    const rows = bell.locator('.notice');
    await rows.first().locator('.notice__item--failed').waitFor();
    assert.match(await rows.first().locator('.notice__item--failed').textContent(), /^broken\.gpx/);
    assert.ok(await rows.first().locator('.notice__item--duplicate a').getAttribute('href'));
    await bell.locator('.bell-menu__count').waitFor({ state: 'hidden' });
    assert.equal(await bell.locator('.notice--unread').count(), 1, 'opening the list leaves the other one unread');

    // A failure closed unread keeps the bell marked, on the next page too, where nothing pops up again.
    await page.keyboard.press('Escape');
    await choose([file('bad.gpx', Buffer.from('<gpx'))]);
    await toast.filter({ hasText: "bad.gpx couldn't be added" }).waitFor({ timeout: 30_000 });
    await toast.locator('.toast__close').click();
    await bell.locator('summary').click();
    await bell.locator('.bell-menu__alert').waitFor();
    await page.goto(`${BASE}/about`);
    await bell.locator('.bell-menu__alert').waitFor();
    assert.equal(await toast.count(), 0);
    await bell.locator('summary').click();
    await bell.locator('.bell-menu__read-all').click();
    await bell.locator('.bell-menu__alert').waitFor({ state: 'hidden' });
    assert.equal(await bell.locator('.notice--unread').count(), 0);
    // A file on its own is named by its row, so what it expands to is the reason alone.
    const bad = bell.locator('.notice', { hasText: "bad.gpx couldn't be added" });
    await bad.locator('.notice__main').click();
    await bad.locator('.notice__reason').waitFor();
    assert.doesNotMatch(await bad.locator('.notice__details').textContent(), /bad\.gpx/);

    await bell.locator('.notice', { hasText: 'lone.gpx' }).locator('a.notice__main').click();
    await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
    assert.equal(new URL(page.url()).pathname, '/');
  });

  it('13. a pick whose last file is turned away is announced at once, and a slow one says it is still sending', async () => {
    await page.clock.install();
    await page.goto(`${BASE}/help`);
    await page.waitForFunction(() => sessionStorage.getItem('hmt.notificationsSince') !== null);
    const told = [];
    page.on('request', (r) => {
      if (r.url().endsWith('/v2/uploads/batch')) told.push(r.postDataJSON().done);
    });
    let uploads = 0;
    let turnAway;
    const held = new Promise((resolve) => { turnAway = resolve; });
    await page.route('**/v2/tracks/upload', async (route) => {
      uploads += 1;
      if (uploads === 1) return route.continue();
      await held;
      return route.fulfill({ status: 429, json: { error: 'rate_limited', message: 'Too many files this hour.' } });
    });
    const track = '<gpx><trk><trkseg><trkpt lat="41.5" lon="-81.7"><time>2026-10-01T10:00:00Z</time></trkpt><trkpt lat="41.501" lon="-81.7"><time>2026-10-01T10:05:00Z</time></trkpt></trkseg></trk></gpx>';
    await page.locator('.upload-menu__input').setInputFiles(['first.gpx', 'second.gpx'].map((name) => ({ name, mimeType: 'application/gpx+xml', buffer: Buffer.from(track) })));
    while (uploads < 2) await page.waitForTimeout(100);
    const stillSending = page.waitForRequest('**/v2/uploads/batch', { timeout: 5000 });
    await page.clock.runFor(61_000);
    await stillSending;
    assert.deepEqual(told, [false], 'still sending');
    assert.equal(await page.locator('.toast').count(), 0);
    turnAway();
    await page.locator('.upload-menu__note', { hasText: 'Too many files this hour.' }).waitFor();
    // Sooner than the bell's idle poll, 20 seconds apart.
    await page.locator('.toast', { hasText: 'first.gpx added' }).waitFor({ timeout: 5000 });
    assert.deepEqual(told, [false, true]);
    await page.unroute('**/v2/tracks/upload');
  });

  it('a data download says when it is ready, and downloads, or opens Settings on it when it is several files', async () => {
    // The server names only one that is a single file, as this account's is.
    const several = async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      for (const n of body.notifications ?? []) if (n.kind === 'data_download') delete n.target.id;
      return route.fulfill({ response, json: body });
    };
    const list = /\/v2\/notifications(\?|$)/;
    await page.route(list, several);
    await page.goto(`${BASE}/settings`);
    await page.waitForFunction(() => sessionStorage.getItem('hmt.notificationsSince') !== null);
    const section = page.locator('#download-data');
    // Not its button: a page form is taken only from APP_BASE_URL, which isn't this server's port.
    const asked = await context.request.post(`${API_BASE}/v2/account/export`);
    assert.equal(asked.status(), 202, await asked.text());
    const toast = page.locator('.toast', { hasText: 'Your data is ready to download until' });
    await toast.waitFor({ timeout: 90_000 });
    // The page is still as it was served, before the download.
    assert.equal(await section.locator('.settings__export-parts').count(), 0);
    await toast.locator('a').click();
    await section.locator('.settings__export-parts a').first().waitFor();
    await page.waitForFunction(() => {
      const { top } = document.querySelector('#download-data').getBoundingClientRect();
      return window.scrollY > 0 && top >= 0 && top < window.innerHeight;
    });

    // From the page a refused save leaves at /settings, it is loaded, not sent again.
    const refused = async (route) => {
      if (route.request().method() !== 'POST') return route.fallback();
      return route.fulfill({ response: await context.request.get(`${BASE}/settings`) });
    };
    await page.route('**/settings', refused);
    await page.evaluate(() => {
      const form = document.createElement('form');
      form.method = 'post';
      form.action = '/settings';
      document.body.append(form);
      form.submit();
    });
    await page.waitForURL(`${BASE}/settings`);
    const methods = [];
    const note = (r) => { if (r.isNavigationRequest()) methods.push(r.method()); };
    page.on('request', note);
    await page.locator('.bell-menu__trigger').click();
    await page.locator('.bell-menu__list a', { hasText: 'Your data is ready to download until' }).click();
    await page.waitForURL(/settings\?at=\d+#download-data$/);
    await section.locator('.settings__export-parts a').first().waitFor();
    // From where it led, it loads the page again: what it says may have changed since.
    const at = page.url();
    await page.locator('.bell-menu__trigger').click();
    await page.locator('.bell-menu__list a', { hasText: 'Your data is ready to download until' }).click();
    await page.waitForURL((url) => url.href !== at && url.hash === '#download-data');
    await section.locator('.settings__export-parts a').first().waitFor();
    page.off('request', note);
    await page.unroute('**/settings', refused);
    assert.deepEqual(methods, ['GET', 'GET']);

    // One file comes by the click itself, and the page stays where it is.
    await page.unroute(list, several);
    await page.goto(`${BASE}/help`);
    await page.locator('.bell-menu__trigger').click();
    const coming = page.waitForEvent('download');
    await page.locator('.bell-menu__list a', { hasText: 'Your data is ready to download until' }).click();
    const download = await coming;
    assert.match(download.suggestedFilename(), /\.zip$/);
    assert.equal(await download.failure(), null);
    assert.equal(page.url(), `${BASE}/help`);
    // One refused, as when it expired meanwhile, opens Settings, which says what became of it.
    const gone = (route) => route.fulfill({ status: 404, json: { error: 'not_found', message: 'not found' } });
    await page.route('**/v2/account/exports/**', gone);
    await page.locator('.bell-menu__list a', { hasText: 'Your data is ready to download until' }).click();
    await page.waitForURL(/settings\?at=\d+#download-data$/);
    await page.unroute('**/v2/account/exports/**', gone);
  });

  it('a Trip copy someone sends opens the inbox, and answering it there marks it read', async () => {
    const other = await browser.newContext();
    const email = `flows-sender-${Date.now()}-${process.pid}@holdmytrack.local`;
    const asSender = async (method, path, data) => {
      const res = await other.request.fetch(`${API_BASE}/v2${path}`, { method, data });
      assert.ok(res.ok(), `${method} ${path}: ${res.status()} ${await res.text()}`);
      return res.status() === 204 ? null : res.json();
    };
    await signUpAndIn(other.request, API_BASE, email, PASSWORD);
    try {
      await asSender('PATCH', '/account/settings', { display_name: 'Dad', country: 'US', timezone: 'America/New_York' });
      const trip = await asSender('POST', '/trips', { name: 'Alps', track_ids: [] });
      await page.goto(`${BASE}/help`);
      await page.waitForFunction(() => sessionStorage.getItem('hmt.notificationsSince') !== null);
      await asSender('POST', `/trips/${trip.id}/send`, { email: EMAIL });
      const toast = page.locator('.toast', { hasText: 'Dad sent you a copy of “Alps”' });
      await toast.waitFor({ timeout: 30_000 });
      // On a phone the panel is a sheet, which the link opens too.
      await page.setViewportSize({ width: 390, height: 800 });
      await toast.locator('a').click();
      const waiting = page.locator('[data-testid="trips-inbox"]');
      await waiting.waitFor({ timeout: 30_000 });
      await waiting.locator('button', { hasText: 'Decline' }).click({ trial: true, timeout: 5000 });
      assert.equal(await page.locator('.tracks-panel--sheet-expanded').count(), 1);
      // Only on arrival: a reload is of the map, not of the link.
      assert.equal(new URL(page.url()).searchParams.get('tab'), null);
      await page.reload();
      await page.locator('.tracks-panel').waitFor({ timeout: 30_000 });
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      assert.equal(await page.locator('.tracks-panel--sheet-expanded').count(), 0);
      // The tour closes it over the map's controls, and leaves it as it was.
      await page.goto(`${BASE}/?tab=trips&tour`);
      const tourStep = () => page.locator('[data-testid="tour"]').getAttribute('data-step', { timeout: 60_000 });
      const goTo = async (button, step) => {
        await page.locator(`[data-testid="tour-${button}"]`).click();
        await page.locator(`[data-testid="tour"][data-step="${step}"]`).waitFor({ timeout: 5000 });
        // A step whose subject is out of sight is passed over after a moment.
        await page.waitForTimeout(800);
        assert.equal(await tourStep(), step);
      };
      await goTo('next', 'tracks');
      // Drawn open, not only marked so: the tab row alone is about 50px.
      const sheetHeight = () => page.locator('.tracks-panel').evaluate((e) => e.getBoundingClientRect().height);
      assert.ok((await sheetHeight()) > 400, `the panel is ${await sheetHeight()}px high`);
      await goTo('next', 'range');
      assert.ok((await sheetHeight()) > 400);
      await goTo('next', 'trips');
      await page.screenshot({ path: new URL('./screenshots/flows-tour-trips.png', import.meta.url).pathname });
      await goTo('back', 'range');
      await goTo('next', 'trips');
      await goTo('next', 'plans');
      // No Draw on a phone.
      await goTo('next', 'private');
      await goTo('next', 'layers');
      await page.locator('[data-testid="map-overlays"] .overlays-menu__panel').waitFor();
      // It closes with a transition, which a slow machine draws late.
      await page.waitForFunction(() => document.querySelector('.tracks-panel').getBoundingClientRect().height < 100, undefined, { timeout: 10_000 });
      await page.locator('[data-testid="tour-skip"]').click();
      await page.locator('.tracks-panel--sheet-expanded').waitFor();
      await waiting.waitFor({ timeout: 30_000 });
      await page.setViewportSize({ width: 1280, height: 800 });
      // It went with the click that opened it; sent again, it is unread until answered.
      await asSender('POST', `/trips/${trip.id}/send`, { email: EMAIL });
      await page.evaluate(() => window.dispatchEvent(new Event('hmt:notifications-changed')));
      await page.locator('.toast', { hasText: 'Dad sent you a copy of “Alps”' }).waitFor();
      const before = await call('GET', '/notifications');
      assert.equal(before.notifications[0].read, false);
      await waiting.locator('button', { hasText: 'Decline' }).click();
      await waiting.waitFor({ state: 'detached' });
      await page.locator('.bell-menu__trigger').click();
      // Sooner than the bell's idle poll, 20 seconds apart.
      await page.locator('.bell-menu__list', { hasText: 'You declined a Trip copy' }).waitFor({ timeout: 5000 });
      const after = await call('GET', '/notifications');
      assert.equal(after.notifications[0].read, true);
    } finally {
      await page.setViewportSize({ width: 1280, height: 800 });
      await asSender('DELETE', '/account', { email });
      await other.close();
    }
  });

  it('Draw follows paths, keeps a draft over a reload and saves a track', async () => {
    // Stubbed: the path server is optional in the dev stack. Each path ends a little north of the points.
    const asked = [];
    let refuse = false;
    let held = Promise.resolve();
    await page.route('**/v2/path-legs', async (route) => {
      const { from, to, kind } = route.request().postDataJSON();
      asked.push(kind);
      await held;
      if (refuse) return route.fulfill({ json: { result: 'unavailable', path: [] } });
      const path = [[from.lon, from.lat + 0.0001], [(from.lon + to.lon) / 2, from.lat + 0.01], [to.lon, to.lat + 0.0001]];
      return route.fulfill({ json: { result: 'found', path } });
    });
    const panel = page.locator('.draw-panel');
    const stats = panel.locator('.draw-panel__stats');
    const save = panel.locator('.draw-panel__actions button');
    const canvas = await page.locator('.maplibregl-canvas').boundingBox();
    const click = (x, y) => page.mouse.click(canvas.x + canvas.width / 2 + x, canvas.y + canvas.height / 2 + y);
    const before = (await call('GET', '/tracks')).tracks.length;
    try {
      // The map afresh: a Trip an earlier flow left open would list its own tracks alone.
      await page.goto(`${BASE}/#map=12.00/41.45/-81.70&theme=light`);
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await page.locator('[data-draw-start]').click();
      await panel.waitFor();
      assert.equal(await page.locator('.tracks-panel').count(), 0, 'in place of the Tracks panel');

      await click(0, 0);
      await click(120, 40);
      await click(220, -40);
      await page.waitForFunction(() => /3 points$/.test(document.querySelector('.draw-panel__stats').textContent));
      await panel.getByText('To save, pick a date.').waitFor();
      await page.waitForFunction(() => !document.querySelector('.draw-waiting__leg'));
      assert.deepEqual(asked, ['trails', 'trails']);
      await panel.getByRole('radio', { name: 'Roads' }).click();

      // A leg that can't be looked up is straight until Try again.
      refuse = true;
      await click(260, 60);
      await panel.getByText("Paths can't be looked up right now").waitFor();
      assert.match(await stats.textContent(), /4 points · 1 straight leg/);
      const popUp = page.locator('.toast', { hasText: "Paths can't be looked up right now" });
      await popUp.waitFor();
      await popUp.waitFor({ state: 'detached', timeout: 15_000 });
      refuse = false;
      assert.equal(asked.at(-1), 'roads');
      await panel.getByRole('button', { name: 'Try again' }).click();
      await page.waitForFunction(() => {
        const panel = document.querySelector('.draw-panel');
        return /4 points$/.test(panel.querySelector('.draw-panel__stats').textContent) && !document.querySelector('.draw-waiting__leg');
      });

      // A slow lookup shows on the map and in the panel, and points can still be added.
      const status = panel.getByTestId('path-status');
      assert.equal(await status.textContent(), '');
      const height = (await status.boundingBox()).height;
      let answer;
      held = new Promise((resolve) => (answer = resolve));
      await click(60, 130);
      await status.getByText(orSlow('Finding a path…')).waitFor();
      assert.ok(await panel.getByText('To save, pick a date.').isVisible(), 'what is missing stays said');
      await click(-140, 90);
      // The slow wait's text may be the first leg's, so it doesn't show that the second is there.
      await page.locator('.draw-waiting--shown .draw-waiting__leg').nth(1).waitFor({ state: 'attached' });
      await status.getByText(orSlow('Finding paths: 2 left')).waitFor();
      assert.equal((await status.boundingBox()).height, height, 'the tools stay where they are');
      assert.equal(await page.locator('.draw-waiting--shown .draw-waiting__leg').count(), 2);
      const running = () => page.locator('.draw-waiting__line').first().evaluate((el) => getComputedStyle(el).animationName);
      assert.equal(await running(), 'draw-waiting-run');
      await page.emulateMedia({ reducedMotion: 'reduce' });
      assert.equal(await running(), 'none');
      await page.emulateMedia({ reducedMotion: null });
      for (const colorScheme of ['dark', 'light']) {
        await page.emulateMedia({ colorScheme });
        await page.waitForTimeout(500);
        await page.screenshot({ path: new URL(`./screenshots/flows-draw-finding-${colorScheme}.png`, import.meta.url).pathname });
      }
      await page.emulateMedia({ colorScheme: null });
      await status.getByText('This can take 20 seconds').waitFor({ timeout: 10_000 });
      assert.equal((await status.boundingBox()).height, height, 'on one line');
      answer();
      await page.waitForFunction(() => !document.querySelector('.draw-waiting__leg') && document.querySelector('[data-testid="path-status"]').textContent === '');
      for (let i = 0; i < 2; i++) await panel.getByRole('button', { name: 'Undo' }).click();

      // A short confirmation is no wider than it needs to be.
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      const dialog = page.getByTestId('confirm-dialog');
      assert.ok((await dialog.boundingBox()).width < 360, `${(await dialog.boundingBox()).width} px wide`);
      await page.screenshot({ path: new URL('./screenshots/flows-draw-discard.png', import.meta.url).pathname });
      await dialog.getByRole('button', { name: 'Cancel' }).click();

      // The tools are open, and what Save is missing leads to its field.
      assert.equal(await panel.getByLabel('Date').isVisible(), false);
      await panel.getByRole('button', { name: 'To save, pick a date.' }).click();
      assert.equal(await panel.getByLabel('Date').evaluate((el) => el === document.activeElement), true);
      assert.equal(await panel.getByRole('radio', { name: 'Trails' }).isVisible(), false, 'one section at a time');
      await panel.getByLabel('Date').fill('2009-05-03');
      // The map takes a click with the tools closed too, and Undo is there to take it back.
      const five = page.locator('.draw-panel__stats', { hasText: '5 points' });
      await click(-60, 120);
      await five.waitFor();
      await panel.getByRole('button', { name: 'Undo' }).click();
      await five.waitFor({ state: 'detached' });
      await openSection(panel, 'draw-section-route');
      assert.match(await panel.getByTestId('draw-section-track').textContent(), /Walk · May 3, 2009/);
      const drawn = await stats.textContent();
      const legsAsked = asked.length;
      page.once('dialog', (dialog) => dialog.accept());
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await page.locator('[data-draw-start]').click();
      await panel.getByText('Your unsaved drawing is back.').waitFor();
      assert.equal(await stats.textContent(), drawn);
      assert.equal(asked.length, legsAsked, 'the draft holds its paths');
      // Cleared, it is no longer the drawing that came back.
      await panel.getByRole('button', { name: 'Clear' }).click();
      await panel.getByRole('button', { name: 'Undo' }).click();
      await page.waitForFunction((t) => document.querySelector('.draw-panel__stats').textContent === t, drawn);
      assert.equal(await panel.getByText('Your unsaved drawing is back.').count(), 0);
      await panel.getByRole('radio', { name: 'Roads' }).click();
      // The circle is as far as the kind of path picked goes.
      const across = () => page.evaluate(() => {
        const { features } = window.__holdmytrack.getSource('draw').serialize().data;
        const lats = features.find((f) => f.properties.role === 'reach').geometry.coordinates.map((c) => c[1]);
        return (Math.max(...lats) - Math.min(...lats)) * 111.2;
      });
      assert.ok(Math.abs((await across()) - 400) < 5, `roads: ${await across()} km`);
      await panel.getByRole('radio', { name: 'Trails' }).click();
      assert.ok(Math.abs((await across()) - 60) < 1, `trails: ${await across()} km`);
      // The circle says what it is at any zoom, on the circle's northwest, and as it moves.
      const label = page.locator('.draw-reach-label text').first();
      for (let zoom = 8.4; zoom < 10.4; zoom += 0.13) {
        const shown = await page.evaluate((z) => {
          const map = window.__holdmytrack;
          map.jumpTo({ center: [-81.95, 41.64], zoom: z });
          const canvas = map.getCanvas().getBoundingClientRect();
          const box = document.querySelector('.draw-reach-label text').getBoundingClientRect();
          return { wide: box.width, inside: box.left < canvas.right && box.right > canvas.left && box.top < canvas.bottom && box.bottom > canvas.top };
        }, zoom);
        assert.ok(shown.wide > 40 && shown.inside, `at zoom ${zoom.toFixed(2)}: ${JSON.stringify(shown)}`);
      }
      await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [-81.95, 41.64], zoom: 9.38 }));
      for (const colorScheme of ['dark', 'light']) {
        await page.emulateMedia({ colorScheme });
        await page.waitForTimeout(500);
        await page.screenshot({ path: new URL(`./screenshots/flows-draw-reach-${colorScheme}.png`, import.meta.url).pathname });
      }
      await page.emulateMedia({ colorScheme: null });
      // Zoomed out it is whole until it wouldn't fit, then gone.
      const lengths = await page.evaluate(() => {
        const text = document.querySelector('.draw-reach-label text');
        return Array.from({ length: 25 }, (_, i) => {
          window.__holdmytrack.jumpTo({ center: [-81.95, 41.64], zoom: 9 - i * 0.125 });
          return text.style.display === 'none' ? 0 : Math.round(text.getComputedTextLength());
        });
      });
      const gone = lengths.indexOf(0);
      assert.ok(gone > 0 && lengths.every((l, i) => (i < gone ? Math.abs(l - lengths[0]) <= 1 : l === 0)), String(lengths));
      await panel.getByRole('radio', { name: 'Straight' }).click();
      await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [-81.7, 41.45], zoom: 12 }));

      // A point's tool acts at once, and Undo takes it back.
      const points = (n) => page.locator('.draw-panel__stats', { hasText: new RegExp(`(?<!\\d)${n} points?`) }).waitFor();
      const undo = panel.getByRole('button', { name: 'Undo' });
      const joins = panel.getByRole('radiogroup', { name: 'How the next point is joined' });
      assert.deepEqual(await joins.getByRole('radio').allTextContents(), ['Trails', 'Bike paths', 'Roads', 'Straight']);
      assert.equal(await joins.getByRole('radio', { checked: true }).textContent(), 'Straight');
      await panel.getByRole('button', { name: 'Delete point' }).click();
      assert.equal(await joins.getByRole('radio', { checked: true }).count(), 0, 'a point tool in hand presses no join');
      await joins.getByRole('radio', { name: 'Bike paths' }).click();
      assert.equal(await panel.getByRole('button', { name: 'Delete point' }).getAttribute('aria-pressed'), 'false', 'picking a join goes back to drawing');
      await panel.getByRole('button', { name: 'Delete point' }).click();
      await click(330, -140); // off every point
      await points(4);
      const last = await page.evaluate(() => {
        const map = window.__holdmytrack.map ?? window.__holdmytrack;
        const { features } = map.getSource('draw').serialize().data;
        return map.project(features.filter((f) => f.properties.role === 'point').at(-1).geometry.coordinates);
      });
      await page.mouse.click(canvas.x + last.x, canvas.y + last.y);
      await points(3);
      await undo.click();
      await points(4);
      await panel.getByRole('button', { name: 'Move point' }).click();
      const unmoved = await stats.textContent();
      await page.mouse.move(canvas.x + last.x, canvas.y + last.y);
      await page.mouse.down();
      await page.mouse.move(canvas.x + last.x + 30, canvas.y + last.y + 50, { steps: 4 });
      await page.mouse.up();
      await page.waitForFunction((t) => document.querySelector('.draw-panel__stats').textContent !== t, unmoved);
      await undo.click();
      // An undo during a drag ends it: the point it held may have another number then.
      await panel.getByRole('button', { name: 'Reverse', exact: true }).click();
      await page.mouse.move(canvas.x + last.x, canvas.y + last.y);
      await page.mouse.down();
      await page.mouse.move(canvas.x + last.x + 30, canvas.y + last.y + 50, { steps: 4 });
      await page.keyboard.press('Control+z');
      await page.waitForTimeout(100);
      await page.mouse.move(canvas.x + last.x + 60, canvas.y + last.y + 50, { steps: 4 });
      await page.mouse.up();
      await page.waitForTimeout(200);
      assert.equal(await stats.textContent(), unmoved);
      assert.equal(await undo.isDisabled(), true);
      // The shortcut works with the focus left on a checkbox.
      await panel.getByRole('button', { name: 'Reverse', exact: true }).click();
      const showTracks = panel.getByLabel('Show my tracks');
      await showTracks.click();
      await showTracks.click();
      assert.equal(await panel.getByRole('button', { name: 'Undo' }).isEnabled(), true);
      await page.keyboard.press('Control+z');
      await page.waitForFunction(() => [...document.querySelectorAll('.draw-steps__step')].find((b) => b.textContent === 'Undo').disabled);

      await save.click();
      await panel.getByText('Saved. It').waitFor({ timeout: 30_000 });
      assert.match(await stats.textContent(), /0 points/);
      assert.equal(await panel.getByLabel('Date').inputValue(), '2009-05-03');
      const tracks = await settledTracks(before + 1);
      const saved = tracks.find((a) => a.started_at.startsWith('2009-05-03'));
      assert.equal(saved.track_type, 'walk');

      // With nothing drawn, closing asks nothing.
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      await panel.waitFor({ state: 'detached' });
      await row(saved.id).waitFor({ timeout: 30_000 });
      // A day is all anyone gave it.
      assert.equal(saved.date_only, true);
      const line = await row(saved.id).textContent();
      assert.match(line, /May 3, 2009/);
      assert.doesNotMatch(line, /\d:\d\d/);
      await call('DELETE', `/tracks/${saved.id}`);
    } finally {
      await page.unroute('**/v2/path-legs');
    }
  });

  it('a plan is drawn, listed over the tracks, changed, downloaded and deleted, and is never a track', async () => {
    const panel = page.locator('.draw-panel');
    const save = panel.locator('.draw-panel__actions button');
    const plans = page.locator('li[data-plan-id]');
    const onMap = () => page.evaluate(() => window.__holdmytrack.getSource('plans').serialize().data.features.filter((f) => !f.properties.end).length);
    const mapHas = (n) => page.waitForFunction((n) => window.__holdmytrack.getSource('plans')?.serialize().data.features?.filter((f) => !f.properties.end).length === n, n);
    const shot = (name) => page.screenshot({ path: new URL(`./screenshots/flows-plans-${name}.png`, import.meta.url).pathname });
    const before = (await call('GET', '/tracks')).tracks.length;
    await page.goto(`${BASE}/#map=12.00/41.45/-81.70&theme=light`);
    await page.reload();
    await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
    const canvas = await page.locator('.maplibregl-canvas').boundingBox();
    const click = (x, y) => page.mouse.click(canvas.x + canvas.width / 2 + x, canvas.y + canvas.height / 2 + y);

    await page.getByTestId('tracks-panel-tab-plans').click();
    await page.getByText('No plans yet.').waitFor();
    await page.getByRole('button', { name: 'Draw a plan' }).click();
    await panel.getByRole('heading', { name: 'Draw a plan' }).waitFor();
    await openSection(panel, 'draw-section-track');
    assert.equal(await panel.getByRole('radio', { name: 'A route to take' }).getAttribute('aria-checked'), 'true');
    assert.equal(await panel.getByLabel('Date').count(), 0);
    // The other choice brings the date, and keeps what is drawn.
    await openSection(panel, 'draw-section-route');
    await panel.getByRole('radio', { name: 'Straight' }).click();
    await click(-120, 0);
    await click(0, 60);
    await openSection(panel, 'draw-section-track');
    await panel.getByRole('radio', { name: 'A journey I made' }).click();
    await panel.getByLabel('Date').waitFor();
    await panel.getByRole('radio', { name: 'A route to take' }).click();
    await click(120, -40);
    await panel.locator('.draw-panel__stats', { hasText: '3 points' }).waitFor();
    await panel.getByText('To save, name the plan.').waitFor();
    assert.equal(await save.isDisabled(), true);
    await panel.getByLabel('Name').fill('River loop');
    await shot('draw');
    await save.click();

    // Saved, it is on the Plans tab, focused, and on the map; no track came of it.
    await panel.waitFor({ state: 'detached' });
    await plans.getByText('River loop').waitFor();
    assert.equal(await page.getByTestId('tracks-panel-tab-plans').getAttribute('aria-selected'), 'true');
    assert.equal(await plans.locator('button[aria-pressed="true"]').count(), 1);
    await mapHas(1);
    assert.match(await page.getByTestId('plans-summary').textContent(), /^1 plan · /);
    for (const colorScheme of ['dark', 'light']) {
      await page.emulateMedia({ colorScheme });
      await page.goto(`${page.url().replace(/&theme=\w+/, '')}`);
      await page.waitForTimeout(700);
      await mapHas(1); // the theme swap drops the source's content
      await shot(colorScheme);
    }
    await page.emulateMedia({ colorScheme: null });
    assert.equal((await call('GET', '/tracks')).tracks.length, before);

    // A click off it clears the focus, and one on its line brings it back.
    const middle = () => page.evaluate(() => {
      const map = window.__holdmytrack;
      const [a, b] = map.getSource('plans').serialize().data.features[0].geometry.coordinates[0].map((p) => map.project(p));
      return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    });
    await page.getByTestId('plans-list').click({ position: { x: 100, y: 400 } });
    await page.waitForFunction(() => !document.querySelector('li[data-plan-id] button[aria-pressed="true"]'));
    const at = await middle();
    await page.mouse.click(canvas.x + at.x, canvas.y + at.y);
    await plans.locator('button[aria-pressed="true"]').waitFor();
    await page.waitForFunction(() => !window.__holdmytrack.isMoving());

    // The other tabs draw no plans.
    await page.getByTestId('tracks-panel-tab-tracks').click();
    await mapHas(0);
    await page.getByTestId('tracks-panel-tab-plans').click();
    await mapHas(1);
    await plans.getByText('River loop').click();

    // Open in… links to both maps apps: to the start from anywhere, and along the route, asked to travel as the type does though no track is that type.
    await call('PATCH', `/plans/${(await call('GET', '/plans'))[0].id}`, { track_type: 'cycling' });
    await page.getByTestId('tracks-panel-tab-tracks').click();
    const described = page.waitForResponse('**/v2/plans');
    await page.getByTestId('tracks-panel-tab-plans').click();
    await described;
    await plans.getByRole('button', { name: 'Open River loop in…' }).click();
    const menu = page.getByTestId('plan-open-menu');
    await menu.locator('a[href*="travelmode=bicycling"][target="_blank"]', { hasText: 'Google Maps' }).waitFor();
    await menu.locator('a[href^="https://maps.apple.com/"][href$="&mode=cycling"]', { hasText: 'from your start to your end' }).waitFor();
    const toStart = menu.getByRole('group', { name: 'Directions to the start' });
    await toStart.locator('a[href^="https://www.google.com/maps/dir/?api=1&destination="][target="_blank"]', { hasText: 'Google Maps' }).waitFor();
    await toStart.locator('a[href^="https://maps.apple.com/directions?destination="][target="_blank"]', { hasText: 'Apple Maps' }).waitFor();
    await shot('open-in');
    await page.keyboard.press('Escape');
    await menu.waitFor({ state: 'detached' });

    // Opened and left as it was, it closes without asking; changed, it asks.
    await plans.getByRole('button', { name: 'Edit' }).click();
    await panel.getByRole('heading', { name: 'Edit plan' }).waitFor();
    await openSection(panel, 'draw-section-track');
    assert.equal(await panel.getByRole('radio', { name: 'A route to take' }).count(), 0);
    await panel.locator('.draw-panel__stats', { hasText: '3 points' }).waitFor();
    await panel.getByRole('button', { name: 'Close without saving' }).click();
    await panel.waitFor({ state: 'detached' });
    await plans.getByRole('button', { name: 'Edit' }).click();
    await openSection(panel, 'draw-section-track');
    await panel.getByLabel('Name').fill('Long river loop');
    await panel.getByRole('button', { name: 'Reverse', exact: true }).click();
    await panel.getByRole('button', { name: 'Close without saving' }).click();
    await page.getByTestId('confirm-dialog').getByText('Discard your changes?').waitFor();
    await page.getByTestId('confirm-dialog').getByRole('button', { name: 'Cancel' }).click();

    // A change not saved comes back after a reload, still that plan's.
    page.once('dialog', (dialog) => dialog.accept());
    await page.reload();
    await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
    await page.getByTestId('tracks-panel-tab-plans').click();
    await plans.getByText('River loop').click();
    await plans.getByRole('button', { name: 'Edit' }).click();
    await panel.getByText('Your unsaved drawing is back.').waitFor();
    await panel.getByRole('heading', { name: 'Edit plan' }).waitFor();
    assert.equal(await panel.getByLabel('Name').inputValue(), 'Long river loop');
    // Another draft of it left behind goes once the plan is saved, or it would undo the save later.
    const drafts = () => page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('hmt_draw_draft:')));
    await page.waitForFunction(() => Object.keys(localStorage).some((k) => k.startsWith('hmt_draw_draft:')));
    await page.evaluate(([key]) => localStorage.setItem(`${key}x`, localStorage.getItem(key)), await drafts());
    await save.click();
    await page.waitForFunction(() => !Object.keys(localStorage).some((k) => k.startsWith('hmt_draw_draft:')));
    await plans.getByText('Long river loop').waitFor();
    assert.equal(await plans.count(), 1);
    assert.equal((await call('GET', '/plans')).length, 1);

    // An unsaved change stays out of Draw a plan, holds its points to the least snap however far out
    // the map was, and is dropped once the plan has been saved elsewhere.
    const reload = async () => {
      page.once('dialog', (dialog) => dialog.accept());
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await page.getByTestId('tracks-panel-tab-plans').click();
      await plans.getByText('Long river loop').click();
      await page.waitForFunction(() => !window.__holdmytrack.isMoving());
    };
    const closeDraw = async () => {
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      await panel.waitFor({ state: 'detached' });
    };
    await page.evaluate(() => {
      sessionStorage.setItem('hmt_draw_tab', 'last');
      window.__holdmytrack.jumpTo({ zoom: 6 });
    });
    await plans.getByRole('button', { name: 'Edit' }).click();
    await panel.getByRole('heading', { name: 'Edit plan' }).waitFor();
    await page.waitForTimeout(300);
    assert.equal(await page.evaluate(() => sessionStorage.getItem('hmt_draw_tab')), 'last', "a plan only looked at isn't the tab's last drawing");
    await openSection(panel, 'draw-section-track');
    await panel.getByLabel('Name').fill('Left unsaved');
    await page.waitForFunction(() => Object.keys(localStorage).some((k) => k.startsWith('hmt_draw_draft:')));
    const snaps = await page.evaluate(() => JSON.parse(localStorage.getItem(Object.keys(localStorage).find((k) => k.startsWith('hmt_draw_draft:')))).snaps);
    assert.deepEqual(snaps.map(([, meters]) => meters), [250, 250, 250]);
    await reload();
    await page.getByRole('button', { name: 'Draw a plan' }).click();
    await panel.getByRole('heading', { name: 'Draw a plan' }).waitFor();
    await page.waitForTimeout(300);
    assert.equal(await panel.getByLabel('Name').inputValue(), '');
    await closeDraw();
    const [{ id: changed }] = await call('GET', '/plans');
    await call('PATCH', `/plans/${changed}`, { track_type: 'hiking' });
    await plans.getByRole('button', { name: 'Edit' }).click();
    await page.getByText('Your older unsaved change to this plan was dropped').waitFor();
    assert.equal(await panel.getByLabel('Name').inputValue(), 'Long river loop');
    assert.deepEqual(await drafts(), []);
    await closeDraw();

    // Saved elsewhere while open, it isn't saved over unasked: Replace it does.
    const elsewhere = async (id, type) => call('PATCH', `/plans/${id}`, { track_type: type });
    const elsewhereNote = panel.getByText('This plan was saved somewhere else since you opened it.');
    await plans.getByRole('button', { name: 'Edit' }).click();
    await openSection(panel, 'draw-section-track');
    await panel.getByLabel('Name').fill('Longer river loop');
    await elsewhere(changed, 'running');
    await save.click();
    await elsewhereNote.waitFor();
    assert.equal((await call('GET', '/plans'))[0].name, 'Long river loop');
    await shot('changed');
    await panel.getByRole('button', { name: 'Replace it' }).click();
    await panel.waitFor({ state: 'detached' });
    assert.deepEqual((await call('GET', '/plans')).map((p) => [p.id, p.name, p.track_type]), [[changed, 'Longer river loop', 'hiking']]);

    // Nor is an old change the header's Draw brings back, which can become a plan of its own.
    await plans.getByRole('button', { name: 'Edit' }).click();
    await openSection(panel, 'draw-section-track');
    await panel.getByLabel('Name').fill('Long river loop');
    await page.waitForFunction(() => Object.keys(localStorage).some((k) => k.startsWith('hmt_draw_draft:')));
    page.once('dialog', (dialog) => dialog.accept());
    await page.reload();
    await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
    await elsewhere(changed, 'running');
    await page.locator('[data-draw-start]').click();
    await panel.getByText('Your unsaved drawing is back.').waitFor();
    await save.click();
    await elsewhereNote.waitFor();
    await panel.getByRole('button', { name: 'Save as a new plan' }).click();
    await panel.waitFor({ state: 'detached' });
    await plans.getByText('Longer river loop').waitFor();
    assert.deepEqual((await call('GET', '/plans')).map((p) => p.name), ['Long river loop', 'Longer river loop']);
    await call('DELETE', `/plans/${changed}`);
    await page.getByTestId('tracks-panel-tab-tracks').click();
    await page.getByTestId('tracks-panel-tab-plans').click();
    await mapHas(1);

    // Flying to a plan reloads the tracks' list for where it is, unlike focusing a track.
    await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [12, 42], zoom: 9 }));
    await page.waitForTimeout(1500);
    const area = page.waitForRequest('**/v2/tracks/area*');
    await plans.getByText('Long river loop').click();
    await area;
    await page.waitForFunction(() => !window.__holdmytrack.isMoving());

    // A plan read for Edit after its tab was left opens nothing.
    const one = /\/v2\/plans\/[^/]+$/;
    let release;
    const held = new Promise((resolve) => (release = resolve));
    const asked = page.waitForRequest(one);
    await page.route(one, async (route) => {
      await held;
      await route.continue();
    });
    await plans.getByRole('button', { name: 'Edit' }).click();
    await asked;
    await page.getByTestId('tracks-panel-tab-tracks').click();
    const answered = page.waitForResponse(one);
    release();
    await answered;
    await page.waitForTimeout(300);
    assert.equal(await panel.count(), 0);
    await page.unroute(one);
    await page.getByTestId('tracks-panel-tab-plans').click();

    // Deleted elsewhere while open, it is saved as a new plan in the old one's place.
    const [{ id: old }] = await call('GET', '/plans');
    await plans.getByRole('button', { name: 'Edit' }).click();
    await panel.getByRole('heading', { name: 'Edit plan' }).waitFor();
    await call('DELETE', `/plans/${old}`);
    await save.click();
    await page.waitForFunction((id) => document.querySelectorAll('li[data-plan-id]').length === 1 && !document.querySelector(`li[data-plan-id="${id}"]`), old);
    await mapHas(1);

    // Its line clicked, the row of a plan far down the list comes into view.
    for (let i = 0; i < 14; i++) await call('POST', '/plans', { external_id: `far-${i}`, name: `Far ${i}`, track_type: 'walk', points: [{ lat: 10 + i, lon: 10 }, { lat: 10.1 + i, lon: 10 }], legs: [{ mode: 'freehand' }] });
    await page.getByTestId('tracks-panel-tab-tracks').click();
    await page.getByTestId('tracks-panel-tab-plans').click();
    await mapHas(15);
    const line = await page.evaluate(() => {
      const map = window.__holdmytrack;
      const own = map.getSource('plans').serialize().data.features.filter((f) => !f.properties.end).at(-1);
      const [a, b] = own.geometry.coordinates[0].map((p) => map.project(p));
      return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    });
    // Still focused from the save: a click off it first.
    await page.mouse.click(canvas.x + 60, canvas.y + canvas.height - 150);
    await page.waitForFunction(() => !document.querySelector('li.tracks-panel__row--current[data-plan-id]'));
    await page.getByTestId('plans-list').evaluate((list) => list.scrollTo({ top: 0, behavior: 'instant' }));
    await page.mouse.click(canvas.x + line.x, canvas.y + line.y);
    await page.waitForFunction(() => {
      const list = document.querySelector('[data-testid="plans-list"]').getBoundingClientRect();
      const row = document.querySelector('li.tracks-panel__row--current[data-plan-id]')?.getBoundingClientRect();
      return row && row.top >= list.top && row.bottom <= list.bottom;
    });

    // Edit on a plan that isn't focused, with only its end in view, focuses it and shows it all.
    await plans.getByText('Far 3', { exact: true }).click();
    await page.waitForFunction(() => !window.__holdmytrack.isMoving());
    await page.evaluate(() => window.__holdmytrack.jumpTo({ center: [10, 15.1], zoom: 14 }));
    await plans.getByRole('button', { name: 'Edit Far 5' }).click();
    await panel.getByRole('heading', { name: 'Edit plan' }).waitFor();
    await page.waitForFunction(() => {
      const map = window.__holdmytrack;
      return !map.isMoving() && map.getBounds().getSouth() < 15 && map.getBounds().getNorth() > 15.1;
    });
    await panel.getByRole('button', { name: 'Close' }).click();
    await panel.waitFor({ state: 'detached' });
    await page.locator('li.tracks-panel__row--current[data-plan-id]').getByText('Far 5', { exact: true }).waitFor();
    for (const p of await call('GET', '/plans')) if (p.name.startsWith('Far ')) await call('DELETE', `/plans/${p.id}`);
    await page.getByTestId('tracks-panel-tab-tracks').click();
    await page.getByTestId('tracks-panel-tab-plans').click();
    await mapHas(1);

    // The file is in Open in… too, which closes on it.
    await plans.getByRole('button', { name: 'Open Long river loop in…' }).click();
    const [file] = await Promise.all([page.waitForEvent('download'), menu.getByRole('button', { name: 'Download GPX' }).click()]);
    await menu.waitFor({ state: 'detached' });
    assert.equal(file.suggestedFilename(), 'Long river loop.gpx');

    await plans.getByRole('button', { name: 'Delete' }).click();
    await page.getByTestId('confirm-dialog').getByRole('button', { name: 'Delete' }).click();
    await page.getByText('No plans yet.').waitFor();
    assert.equal(await onMap(), 0);
    assert.deepEqual(await call('GET', '/plans'), []);
    await page.getByTestId('tracks-panel-tab-tracks').click();
  });

  it("a saved track's route is mended along paths and split between two points, with Draw's tools", async () => {
    // Two points four kilometers apart, so there is no recorded one to split at.
    const gpx = `<gpx><trk><trkseg>${[-81.72, -81.67].map((lon, i) => `<trkpt lat="41.45" lon="${lon}"><time>2026-09-01T10:${i}0:00Z</time></trkpt>`).join('')}</trkseg></trk></gpx>`;
    const before = (await call('GET', '/tracks')).tracks.map((a) => a.id);
    const added = async () => (await call('GET', '/tracks')).tracks.filter((a) => !before.includes(a.id));
    const asked = [];
    const answer = {};
    const held = Object.fromEntries(['trails', 'bike'].map((kind) => [kind, new Promise((resolve) => (answer[kind] = resolve))]));
    let sawBike;
    const bikeAsked = new Promise((resolve) => (sawBike = resolve));
    await page.route('**/v2/path-legs', async (route) => {
      const { from, to, kind } = route.request().postDataJSON();
      asked.push(kind);
      if (kind === 'bike') sawBike();
      await held[kind];
      const path = [[from.lon, from.lat], [(from.lon + to.lon) / 2, from.lat + 0.01], [to.lon, to.lat]];
      return route.fulfill({ json: { result: 'found', path } });
    });
    const panel = page.getByTestId('edit-panel');
    const points = (n) => panel.locator('.draw-panel__stats', { hasText: new RegExp(`(?<!\\d)${n} points`) }).waitFor({ timeout: 10_000 });
    const tool = (name) => panel.getByTestId(`edit-route-tool-${name}`).click();
    const apply = panel.getByTestId('edit-route-apply');
    const at = async (lon, lat) => {
      const canvas = await page.locator('.maplibregl-canvas').boundingBox();
      const on = await page.evaluate((c) => window.__holdmytrack.project(c), [lon, lat]);
      return [canvas.x + on.x, canvas.y + on.y];
    };
    try {
      const upload = await context.request.post(`${API_BASE}/v2/tracks/upload`, { multipart: { file: { name: 'leg.gpx', mimeType: 'application/gpx+xml', buffer: Buffer.from(gpx) } } });
      assert.ok(upload.ok(), await upload.text());
      await settledTracks(before.length + 1);
      const [{ id }] = await added();
      await page.goto(`${BASE}/#map=12.00/41.45/-81.70&theme=light`);
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await row(id).locator('.tracks-panel__text').click();
      await page.locator('.tracks-panel__edit').click();
      await openSection(panel, 'edit-section-route');
      await tool('chop');
      await points(2);
      assert.equal(await page.locator('.tracks-panel').isVisible(), false, "in the Tracks panel's place");
      await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });

      // A point's tools act at once.
      await tool('add');
      await page.mouse.click(...(await at(-81.7, 41.45)));
      await points(3);
      await tool('move');
      const readout = panel.getByTestId('edit-route-readout');
      const undo = panel.getByRole('button', { name: 'Undo' });
      const [from, to] = [await at(-81.7, 41.45), await at(-81.7, 41.455)];
      const camera = await page.evaluate(() => ({ center: window.__holdmytrack.getCenter().toArray(), zoom: window.__holdmytrack.getZoom() }));
      // A press that slips on a point not picked moves the map if anything, never the point.
      await page.mouse.click(...(await at(-81.72, 41.45)));
      await readout.getByText('point 1 of 3').waitFor();
      await page.mouse.move(...from);
      await page.mouse.down();
      await page.mouse.move(from[0] + 30, from[1] + 20, { steps: 5 });
      await page.mouse.up();
      await page.waitForFunction(() => !window.__holdmytrack.isMoving());
      assert.notDeepEqual(await mapCenter(page), camera.center);
      await page.evaluate((c) => window.__holdmytrack.jumpTo(c), camera);
      // A click picks it, and a slip of a pixel leaves it there, picked or not.
      for (let i = 0; i < 2; i++) {
        await page.mouse.move(...from);
        await page.mouse.down();
        await page.mouse.move(from[0] + 1, from[1] + 1);
        await page.mouse.up();
        await readout.getByText('point 2 of 3').waitFor();
      }
      await undo.click();
      await points(2);
      await panel.getByRole('button', { name: 'Redo' }).click();
      await points(3);
      await page.mouse.move(...from);
      await page.mouse.down();
      await page.mouse.move(...to, { steps: 5 });
      await page.mouse.up();
      await tool('delete');
      await page.mouse.click(...to);
      await points(2);
      for (let i = 0; i < 3; i++) await panel.getByRole('button', { name: 'Undo' }).click();
      assert.equal(await panel.getByRole('button', { name: 'Undo' }).isDisabled(), true);

      await tool('bridge');
      await panel.getByRole('radio', { name: 'Trails' }).click();
      await panel.getByTestId('path-status').getByText(orSlow('Finding a path…')).waitFor();
      assert.equal(await page.locator('.draw-waiting--shown .draw-waiting__leg').count(), 1);
      assert.equal(await apply.isDisabled(), true);
      await page.screenshot({ path: new URL('./screenshots/flows-bridge-finding.png', import.meta.url).pathname });
      // Another kind picked meanwhile waits behind the first, and the wait shows without a break.
      await panel.getByRole('radio', { name: 'Bike paths' }).click();
      await page.waitForTimeout(600);
      await page.evaluate(() => {
        window.__gaps = 0;
        window.__gapWatch = new MutationObserver(() => {
          if (!document.querySelector('.draw-waiting--shown .draw-waiting__leg') || !document.querySelector('.path-status__spinner')) window.__gaps++;
        });
        window.__gapWatch.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ['class'] });
      });
      assert.deepEqual(asked, ['trails']);
      answer.trails();
      // Drawing the map without a GPU can hold the page up for seconds.
      await within(bikeAsked, 20_000, 'Bike paths were never asked for');
      // Long enough for a break in the wait to show.
      await page.waitForTimeout(600);
      assert.deepEqual(asked, ['trails', 'bike']);
      assert.equal(await page.evaluate(() => (window.__gapWatch.disconnect(), window.__gaps)), 0);
      answer.bike();
      await page.waitForFunction(() => !document.querySelector('[data-testid="edit-route-apply"]').disabled, undefined, { timeout: 10_000 });
      // A quick lookup shows no wait.
      await page.evaluate(() => {
        window.__waits = 0;
        window.__waitWatch = new MutationObserver(() => {
          if (document.querySelector('.draw-waiting--shown, .path-status__spinner')) window.__waits++;
        });
        window.__waitWatch.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ['class'] });
      });
      await panel.getByRole('radio', { name: 'Roads' }).click();
      await page.waitForFunction(() => document.querySelector('[data-testid="edit-route-apply"]').disabled);
      await page.waitForFunction(() => !document.querySelector('[data-testid="edit-route-apply"]').disabled, undefined, { timeout: 10_000 });
      assert.deepEqual(asked, ['trails', 'bike', 'roads']);
      assert.equal(await page.evaluate(() => (window.__waitWatch.disconnect(), window.__waits)), 0);
      await panel.getByRole('radio', { name: 'Trails' }).click();
      await apply.click();
      await points(5);

      // On the line, a quarter of the way along.
      await tool('split');
      await page.mouse.click(...(await at(-81.7075, 41.455)));
      assert.match(await panel.getByTestId('edit-route-readout').textContent(), /between points/);
      await page.screenshot({ path: new URL('./screenshots/flows-edit-route.png', import.meta.url).pathname });
      await apply.click();
      await panel.getByTestId('edit-route-split-note').waitFor();
      await panel.getByTestId('edit-save').click();
      await panel.waitFor({ state: 'detached', timeout: 30_000 });
      await settledTracks(before.length + 2);
      const parts = await added();
      const seconds = parts.map((a) => a.duration_seconds);
      // The split's moment isn't on a whole second, and each part's duration is cut to one.
      assert.ok([599, 600].includes(seconds[0] + seconds[1]), `the parts share the split point: ${seconds}`);
      assert.ok(parts.every((a) => a.distance_meters > 500), JSON.stringify(parts.map((a) => a.distance_meters)));
    } catch (err) {
      // Before the stub goes: the screenshot every failure leaves is taken after it, when a late lookup has reached the server.
      console.error('asked for', asked, 'panel:', await panel.innerText().catch(String));
      await page.screenshot({ path: new URL('./screenshots/flows-bridge-failed.png', import.meta.url).pathname }).catch(() => {});
      throw err;
    } finally {
      await page.unroute('**/v2/path-legs');
      for (const { id } of await added()) await call('DELETE', `/tracks/${id}`);
    }
  });

  it('the editing panel reads the route at the first tool, which shares the map with the photos, and Reset needs no tool', async () => {
    const trkpts = [-81.72, -81.70, -81.68].map((lon, i) => `<trkpt lat="41.45" lon="${lon}"><time>${new Date(Date.UTC(2026, 8, 6, 10, i * 10)).toISOString()}</time></trkpt>`);
    const before = (await call('GET', '/tracks')).tracks.map((a) => a.id);
    const added = async () => (await call('GET', '/tracks')).tracks.filter((a) => !before.includes(a.id));
    const panel = page.getByTestId('edit-panel');
    const tool = (name) => panel.getByTestId(`edit-route-tool-${name}`);
    const inHand = (name) => tool(name).getAttribute('aria-pressed');
    const undo = panel.getByRole('button', { name: 'Undo', exact: true });
    const marker = page.locator('.photo-marker');
    const camera = () => page.evaluate(() => [...window.__holdmytrack.getCenter().toArray(), window.__holdmytrack.getZoom()]);
    let read = 0;
    const onRequest = (request) => {
      if (request.url().endsWith('/route-points')) read++;
    };
    const open = async (id) => {
      await page.goto(`${BASE}/#map=15.00/41.45/-81.70&theme=light`);
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await row(id).locator('.tracks-panel__text').click();
      await page.locator('.tracks-panel__edit').click();
      await panel.waitFor();
      await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });
    };
    try {
      const upload = await context.request.post(`${API_BASE}/v2/tracks/upload`, { multipart: { file: { name: 'photos.gpx', mimeType: 'application/gpx+xml', buffer: Buffer.from(`<gpx><trk><trkseg>${trkpts.join('')}</trkseg></trk></gpx>`) } } });
      assert.ok(upload.ok(), await upload.text());
      await settledTracks(before.length + 1);
      const [{ id }] = await added();
      page.on('request', onRequest);
      await open(id);
      await panel.getByLabel('Name').fill('One panel');
      assert.equal(read, 0);
      assert.equal(await inHand('chop'), 'false');
      assert.equal(await panel.getByRole('button', { name: 'Reset' }).isDisabled(), true);

      // Zoomed in on the route already, the map stays.
      const was = await camera();
      await openSection(panel, 'edit-section-route');
      await tool('add').click();
      await panel.getByTestId('edit-route-readout').waitFor({ timeout: 10_000 });
      await page.waitForTimeout(500);
      assert.deepEqual(await camera(), was);
      assert.equal(read, 1);

      // Leaving Route puts the tool down, and a tool takes the photo off the map.
      await openSection(panel, 'edit-section-photos');
      assert.equal(await inHand('add'), 'false');
      const png = await page.evaluate(() => {
        const canvas = document.createElement('canvas');
        canvas.width = canvas.height = 40;
        canvas.getContext('2d').fillRect(0, 0, 40, 40);
        return canvas.toDataURL('image/png').split(',')[1];
      });
      await panel.getByTestId('photo-input').setInputFiles({ name: 'plain.png', mimeType: 'image/png', buffer: Buffer.from(png, 'base64') });
      await panel.getByTestId('photo-slider').waitFor({ timeout: 10_000 });
      // Save opens the section it can't go on without.
      await openSection(panel, 'edit-section-track');
      assert.match(await panel.getByTestId('edit-section-photos').textContent(), /Photos1$/);
      await panel.getByTestId('edit-save').click();
      await panel.getByTestId('photo-place-here').waitFor({ timeout: 5_000 });
      // With Photos open but scrolled past the waiting photo, Save brings it back into view.
      const scrolled = await panel.locator('.draw-panel__body').evaluate((body) => {
        const pad = body.appendChild(document.createElement('div'));
        pad.className = 'test-pad';
        pad.style.cssText = 'flex: none; height: 2000px';
        body.scrollTop = 2000;
        return body.scrollTop;
      });
      assert.ok(scrolled > 1000, `scrolled ${scrolled}`);
      await panel.getByTestId('edit-save').click();
      await page.waitForFunction(() => document.querySelector('.draw-panel__body').scrollTop < 400);
      await page.evaluate(() => document.querySelector('.test-pad').remove());
      // A photo that can't be added is said on the closed section too.
      await panel.getByTestId('photo-input').setInputFiles({ name: 'broken.png', mimeType: 'image/png', buffer: Buffer.from('not a picture') });
      await openSection(panel, 'edit-section-track');
      await panel.getByTestId('edit-section-photos').getByText("1 photo couldn't be added").waitFor({ timeout: 10_000 });
      await openSection(panel, 'edit-section-photos');
      await panel.getByTestId('photo-slider').fill('500');
      await marker.waitFor({ timeout: 5_000 });
      await panel.getByTestId('photo-place-here').click();
      await openSection(panel, 'edit-section-route');
      await tool('delete').click();
      await marker.waitFor({ state: 'detached', timeout: 5_000 });
      await tool('delete').click();
      await marker.waitFor({ timeout: 5_000 });
      assert.equal(await undo.isDisabled(), true);
      await page.screenshot({ path: new URL('./screenshots/flows-edit-panel.png', import.meta.url).pathname });

      await tool('delete').click();
      await panel.getByRole('button', { name: 'Next point' }).click();
      await panel.getByTestId('edit-route-apply').click();
      assert.equal(await undo.isDisabled(), false);
      await panel.getByTestId('edit-save').click();
      await panel.waitFor({ state: 'detached', timeout: 30_000 });
      await settledTracks(before.length + 1);
      const [after] = await added();
      assert.equal(after.name, 'One panel');

      await open(id);
      assert.equal(read, 1);
      await openSection(panel, 'edit-section-photos');
      await panel.getByTestId('photo-row').waitFor({ timeout: 10_000 });
      await panel.getByRole('button', { name: 'Reset' }).click();
      await tool('chop').waitFor();
      await panel.locator('.draw-panel__stats', { hasText: '3 points' }).waitFor({ timeout: 10_000 });
      assert.equal(await undo.isDisabled(), false);
      assert.equal(read, 2);
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      await page.getByRole('button', { name: 'Discard', exact: true }).click();
      await panel.waitFor({ state: 'detached' });

      // Several tracks take a type alone, with no sections.
      await viewAll();
      for (const key of ['2026-10-01', '2026-10-05']) await row(ids[key]).locator('.tracks-panel__checkbox').check();
      await page.locator('.tracks-panel__edit').click();
      await panel.getByText('Type applies to every checked track.').waitFor();
      assert.equal(await panel.getByLabel('Name').isDisabled(), true);
      assert.equal(await tool('chop').count(), 0);
      assert.equal(await panel.locator('.panel-section').count(), 0);
      assert.equal(await undo.count(), 0);
      await page.screenshot({ path: new URL('./screenshots/flows-edit-group.png', import.meta.url).pathname });
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      await panel.waitFor({ state: 'detached' });
    } finally {
      page.off('request', onRequest);
      for (const { id } of await added()) await call('DELETE', `/tracks/${id}`);
    }
  });

  it('Draw over the editing panel closes it, asking first when something is unsaved, and waits for a save', async () => {
    const edit = page.getByTestId('edit-panel');
    const drawing = page.locator('.draw-panel', { hasText: 'Draw a track' });
    const start = page.locator('[data-draw-start]');
    const open = async () => {
      await row(ids['2026-10-05']).locator('.tracks-panel__text').click();
      await page.locator('.tracks-panel__edit').click();
      await edit.waitFor();
    };
    const drawn = async () => {
      await drawing.waitFor();
      assert.equal(await edit.count(), 0);
      await drawing.getByRole('button', { name: 'Close without saving' }).click();
      await drawing.waitFor({ state: 'detached' });
    };
    await page.goto(`${BASE}/#map=12.00/41.45/-81.70&theme=light`);
    await page.reload();
    await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
    const refuse = await holdSaves();
    try {
      await viewAll();
      await open();
      await start.click();
      await drawn();

      await open();
      const name = edit.getByLabel('Name');
      await name.fill('Not saved');
      await start.click();
      await page.getByRole('button', { name: 'Keep editing' }).click();
      assert.equal(await name.inputValue(), 'Not saved');
      assert.equal(await drawing.count(), 0);

      // A save under way holds Draw back, and one that failed gives it back.
      await edit.getByTestId('edit-save').click();
      await page.locator('[data-draw-start][aria-disabled="true"]').waitFor();
      await start.click({ force: true });
      assert.equal(await page.getByRole('dialog').count(), 0);
      assert.equal(await drawing.count(), 0);
      refuse.now();
      await page.locator('[data-draw-start]:not([aria-disabled])').waitFor();

      await start.click();
      await page.getByRole('button', { name: 'Discard', exact: true }).click();
      await drawn();
      await open();
      assert.notEqual(await name.inputValue(), 'Not saved');
      await edit.getByRole('button', { name: 'Close without saving' }).click();
      await edit.waitFor({ state: 'detached' });
    } finally {
      await refuse.done();
    }
  });

  it('a crowded route takes a point by the slider, Escape closes one thing at a time, and an edit that leaves nothing can be reset', async () => {
    // A walk at 1 Hz, its points 1.4 meters apart.
    const start = [-81.7, 41.45];
    const trkpts = Array.from({ length: 300 }, (_, i) => `<trkpt lat="${(start[1] + i * 0.0000126).toFixed(7)}" lon="${start[0]}"><time>${new Date(Date.UTC(2026, 8, 2, 10, 0, i)).toISOString()}</time></trkpt>`);
    const before = (await call('GET', '/tracks')).tracks.map((a) => a.id);
    const added = async () => (await call('GET', '/tracks')).tracks.filter((a) => !before.includes(a.id));
    const panel = page.getByTestId('edit-panel');
    const points = (n) => panel.locator('.draw-panel__stats', { hasText: new RegExp(`(?<!\\d)${n} points`) }).waitFor({ timeout: 10_000 });
    const tool = (name) => panel.getByTestId(`edit-route-tool-${name}`).click();
    const apply = panel.getByTestId('edit-route-apply');
    const openRoute = async (id) => {
      await row(id).locator('.tracks-panel__text').click();
      await page.locator('.tracks-panel__edit').click();
      await openSection(panel, 'edit-section-route');
      await tool('chop');
    };
    const routePoints = '**/v2/tracks/*/route-points';
    try {
      const upload = await context.request.post(`${API_BASE}/v2/tracks/upload`, { multipart: { file: { name: 'walk.gpx', mimeType: 'application/gpx+xml', buffer: Buffer.from(`<gpx><trk><trkseg>${trkpts.join('')}</trkseg></trk></gpx>`) } } });
      assert.ok(upload.ok(), await upload.text());
      await settledTracks(before.length + 1);
      const [{ id }] = await added();
      await page.goto(`${BASE}/#map=12.00/41.45/-81.70&theme=light`);
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await openRoute(id);
      await points(300);
      await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });

      await tool('add');
      await page.evaluate((center) => window.__holdmytrack.jumpTo({ center, zoom: 17 }), [start[0], start[1] + 200 * 0.0000126]);
      // The route's points are all the click needs; every tile of the basemap can take a slow runner longer.
      await page.waitForFunction(() => {
        const map = window.__holdmytrack;
        return map.queryRenderedFeatures(map.project(map.getCenter()), { layers: ['route-edit-points'] }).length > 0;
      }, undefined, { timeout: 60_000 });
      const canvas = await page.locator('.maplibregl-canvas').boundingBox();
      const middle = await page.evaluate(() => window.__holdmytrack.project(window.__holdmytrack.getCenter()));
      const onLine = [canvas.x + middle.x, canvas.y + middle.y];
      await page.mouse.click(...onLine);
      await page.getByText('Too crowded here. Use the slider or zoom in.').waitFor({ timeout: 5_000 });
      await points(300);
      // The knob came to where the click was.
      const near = Number((await panel.getByTestId('edit-route-readout').textContent()).match(/between points (\d+)/)[1]);
      assert.ok(Math.abs(near - 201) <= 2, `the knob is after point ${near}`);
      await apply.click();
      await points(301);
      await tool('delete');
      await apply.click();
      await points(300);

      // With a change unsaved, Escape closes the menu alone, then asks about the panel.
      const menu = page.locator('.map-toggles button[aria-expanded]').first();
      await menu.click();
      assert.equal(await menu.getAttribute('aria-expanded'), 'true');
      await page.keyboard.press('Escape');
      await page.waitForFunction(() => document.querySelector('.map-toggles button[aria-expanded]').getAttribute('aria-expanded') === 'false', undefined, { timeout: 5_000 });
      assert.equal(await page.getByRole('dialog').count(), 0);
      const search = page.getByTestId('place-search-input');
      await search.fill('Clev');
      await search.press('Escape');
      assert.equal(await search.inputValue(), '');
      assert.equal(await page.getByRole('dialog').count(), 0);
      assert.ok(await panel.isVisible());
      await search.press('Escape');
      await page.getByRole('button', { name: 'Discard', exact: true }).click();
      await panel.waitFor({ state: 'detached' });

      // As when a Private location has since covered the section an earlier Chop kept.
      await page.route(routePoints, async (route) => {
        const response = await route.fetch();
        const body = await response.json();
        return route.fulfill({ response, json: { ...body, edit: { keep: [1000, 2000] } } });
      });
      await openRoute(id);
      await panel.getByTestId('edit-route-empty').waitFor({ timeout: 10_000 });
      await panel.getByRole('button', { name: 'Reset' }).click();
      await points(300);
      await panel.getByRole('button', { name: 'Undo' }).click();
      await panel.getByTestId('edit-route-empty').waitFor();
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      await panel.waitFor({ state: 'detached' });
    } finally {
      await page.unroute(routePoints);
      for (const { id } of await added()) await call('DELETE', `/tracks/${id}`);
    }
  });

  it('a route across the antimeridian, two of its points at one moment, has each point picked, moved and split past', async () => {
    const lons = [179.98, 179.99, -179.99, -179.98, -179.97];
    const seconds = [0, 60, 60, 120, 180];
    const trkpts = lons.map((lon, i) => `<trkpt lat="52" lon="${lon}"><time>${new Date(Date.UTC(2026, 8, 5, 10, 0, seconds[i])).toISOString()}</time></trkpt>`);
    const before = (await call('GET', '/tracks')).tracks.map((a) => a.id);
    const added = async () => (await call('GET', '/tracks')).tracks.filter((a) => !before.includes(a.id));
    const panel = page.getByTestId('edit-panel');
    const readout = panel.getByTestId('edit-route-readout');
    const at = async (lon, lat) => {
      const canvas = await page.locator('.maplibregl-canvas').boundingBox();
      // On the copy of the world in view.
      const on = await page.evaluate(([lng, lat]) => {
        const map = window.__holdmytrack;
        return map.project([lng - 360 * Math.round((lng - map.getCenter().lng) / 360), lat]);
      }, [lon, lat]);
      return [canvas.x + on.x, canvas.y + on.y];
    };
    try {
      const upload = await context.request.post(`${API_BASE}/v2/tracks/upload`, { multipart: { file: { name: 'line.gpx', mimeType: 'application/gpx+xml', buffer: Buffer.from(`<gpx><trk><trkseg>${trkpts.join('')}</trkseg></trk></gpx>`) } } });
      assert.ok(upload.ok(), await upload.text());
      await settledTracks(before.length + 1);
      const [{ id }] = await added();
      await page.goto(`${BASE}/#map=12.00/52.0/179.98&theme=light`);
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await row(id).locator('.tracks-panel__text').click();
      await page.locator('.tracks-panel__edit').click();
      await openSection(panel, 'edit-section-route');
      await panel.getByTestId('edit-route-tool-move').click();
      // Until the points are in, a click on the map does nothing.
      await readout.waitFor({ timeout: 10_000 });
      await page.waitForFunction(() => !window.__holdmytrack.isMoving(), undefined, { timeout: 10_000 });

      // The last point, past 180°, then the second of the two sharing a moment.
      await page.mouse.click(...(await at(180.03, 52)));
      await readout.getByText('point 5 of 5').waitFor({ timeout: 5_000 });
      await page.mouse.click(...(await at(180.01, 52)));
      await readout.getByText('point 3 of 5').waitFor({ timeout: 5_000 });
      await panel.getByRole('button', { name: 'Next point' }).click();
      await readout.getByText('point 4 of 5').waitFor({ timeout: 5_000 });
      await panel.getByRole('button', { name: 'Next point' }).click();
      await readout.getByText('point 5 of 5').waitFor({ timeout: 5_000 });
      const distance = async () => parseFloat(await panel.locator('.draw-panel__distance').textContent());
      const was = await distance();
      await page.mouse.move(...(await at(180.03, 52)));
      await page.mouse.down();
      await page.mouse.move(...(await at(180.035, 52.002)), { steps: 5 });
      await page.mouse.up();
      await page.waitForFunction(() => [...document.querySelectorAll('.draw-steps__step')].some((b) => b.textContent === 'Undo' && !b.disabled));
      assert.ok((await distance()) < was * 2, `not around the world: ${await distance()}`);

      await panel.getByTestId('edit-route-tool-split').click();
      await page.mouse.click(...(await at(180.015, 52)));
      await readout.getByText('between points 3 and 4').waitFor({ timeout: 5_000 });
      assert.equal(await panel.getByTestId('edit-route-apply').isDisabled(), false);
      await panel.getByRole('button', { name: 'Close without saving' }).click();
      await page.getByRole('button', { name: 'Discard', exact: true }).click();
      await panel.waitFor({ state: 'detached' });
    } finally {
      for (const { id } of await added()) await call('DELETE', `/tracks/${id}`);
    }
  });

  it('a session that ends under an unsaved edit goes to sign-in without asking to stay', async () => {
    const tab = await page.context().newPage();
    const asked = [];
    tab.on('dialog', (dialog) => {
      asked.push(dialog.type());
      return dialog.accept();
    });
    try {
      await tab.goto(`${BASE}/?theme=light`);
      await tab.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await tab.locator('li[data-track-id]').first().locator('.tracks-panel__text').click();
      const edit = async (name) => {
        await tab.locator('.tracks-panel__edit').click();
        await tab.getByTestId('edit-panel').getByLabel('Name').fill(name);
      };
      await edit('Never saved');
      // Left any other way, the page asks.
      await tab.reload();
      assert.deepEqual(asked, ['beforeunload']);

      await tab.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await tab.locator('li[data-track-id]').first().locator('.tracks-panel__text').click();
      await edit('Never saved');
      // The site's page, which this dev server doesn't have.
      await tab.route('**/signin', (route) => route.fulfill({ contentType: 'text/html', body: 'Sign in' }));
      await tab.route('**/v2/tracks/area*', (route) => route.fulfill({ status: 401, json: {} }));
      await Promise.all([tab.waitForURL('**/signin', { timeout: 20_000 }), scrollMap(tab).catch(() => {})]);
      assert.deepEqual(asked, ['beforeunload']);
    } finally {
      await tab.close();
    }
  });

  it("on a phone the editing sheet keeps the list and what is hidden, and a zoom under it doesn't; held sideways it scrolls", async () => {
    // One track above the middle of the map, one in the half the sheet takes.
    const walk = (lat, day) => `<gpx><trk><trkseg>${[-81.705, -81.695].map((lon, i) => `<trkpt lat="${lat}" lon="${lon}"><time>2026-09-0${day}T10:${i}0:00Z</time></trkpt>`).join('')}</trkseg></trk></gpx>`;
    const before = (await call('GET', '/tracks')).tracks.map((a) => a.id);
    const added = async () => (await call('GET', '/tracks')).tracks.filter((a) => !before.includes(a.id));
    const desktop = page.viewportSize();
    const panel = page.getByTestId('edit-panel');
    const listed = [];
    const onRequest = (request) => {
      if (listRequest(new URL(request.url()))) listed.push(request.url());
    };
    /** Past the list's own wait for the map to settle. */
    const settle = () => page.waitForTimeout(1500);
    try {
      for (const [name, body] of [['upper.gpx', walk(41.452, 3)], ['lower.gpx', walk(41.435, 4)]]) {
        const upload = await context.request.post(`${API_BASE}/v2/tracks/upload`, { multipart: { file: { name, mimeType: 'application/gpx+xml', buffer: Buffer.from(body) } } });
        assert.ok(upload.ok(), await upload.text());
      }
      await settledTracks(before.length + 2);
      const [lower, upper] = (await added()).map((a) => a.id);
      await page.setViewportSize({ width: 390, height: 800 });
      await page.goto(`${BASE}/#map=13.00/41.45/-81.70&theme=light`);
      await page.reload();
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await row(lower).waitFor({ state: 'attached', timeout: 30_000 });
      await page.getByTestId('tracks-panel-sheet-toggle').click();
      await row(lower).locator('.tracks-panel__checkbox').check();
      await page.locator('.tracks-panel__visibility').click();
      await row(lower).locator('.tracks-panel__checkbox').uncheck();
      await row(upper).locator('.tracks-panel__checkbox').check();
      assert.equal(await hiddenRows().count(), 1);
      await settle();

      page.on('request', onRequest);
      const height = () => page.evaluate(() => window.__holdmytrack.getContainer().clientHeight);
      const full = await height();
      await page.locator('.tracks-panel__edit').click();
      await panel.waitFor();
      await page.waitForFunction((h) => window.__holdmytrack.getContainer().clientHeight < h, full, { timeout: 5_000 });
      await settle();
      const close = panel.getByRole('button', { name: 'Close without saving' });
      await close.click();
      await panel.waitFor({ state: 'detached' });
      await settle();
      assert.deepEqual(listed, []);
      assert.equal(await hiddenRows().count(), 1);

      // Zoomed in under the sheet, the list follows; the map the sheet then uncovers is asked about too.
      await page.locator('.tracks-panel__edit').click();
      await panel.waitFor();
      await settle();
      await page.evaluate(() => window.__holdmytrack.zoomTo(14, { animate: false }));
      await settle();
      assert.equal(listed.length, 1);
      await close.click();
      await panel.waitFor({ state: 'detached' });
      await settle();
      assert.equal(listed.length, 2);

      // On a small phone the sections keep room to scroll in.
      await page.setViewportSize({ width: 375, height: 553 });
      await page.locator('.tracks-panel__edit').click();
      await panel.waitFor();
      const room = (await panel.locator('.draw-panel__body').boundingBox()).height;
      assert.ok(room > 110, `${room} px for the sections`);
      await page.screenshot({ path: new URL('./screenshots/flows-edit-small-phone.png', import.meta.url).pathname });
      await close.click();
      await panel.waitFor({ state: 'detached' });

      // Held sideways, the sheet scrolls to everything in it.
      await page.setViewportSize({ width: 667, height: 375 });
      await page.locator('.tracks-panel__edit').click();
      await openSection(panel, 'edit-section-route');
      for (const id of ['edit-route-tool-bridge', 'edit-route-tool-delete']) {
        await panel.getByTestId(id).click({ timeout: 10_000 });
        assert.equal(await panel.getByTestId(id).getAttribute('aria-pressed'), 'true');
      }
      const save = panel.getByTestId('edit-save');
      await save.scrollIntoViewIfNeeded();
      const { y, height: tall } = await save.boundingBox();
      // Scrolling stops on a whole pixel.
      assert.ok(y + tall < 376, `Save ends at ${y + tall}`);
      await page.screenshot({ path: new URL('./screenshots/flows-edit-sideways.png', import.meta.url).pathname });
      await close.click();
      await panel.waitFor({ state: 'detached' });

      // A window made larger after the opening view, which the app itself moves to, lists what it uncovers.
      await page.setViewportSize({ width: 900, height: 600 });
      await page.goto(`${BASE}/?theme=light`);
      await page.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await rows().first().waitFor({ state: 'attached', timeout: 30_000 });
      await settle();
      listed.length = 0;
      await page.setViewportSize({ width: 1280, height: 800 });
      await settle();
      assert.equal(listed.length, 1);
    } finally {
      page.off('request', onRequest);
      await page.setViewportSize(desktop);
      for (const { id } of await added()) await call('DELETE', `/tracks/${id}`);
    }
  });

  it('Draw keeps a drawing for each tab, and brings back one whose tab is gone', async () => {
    const drafts = (p) => p.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('hmt_draw_draft:')).length);
    const open = async (p) => {
      await p.goto(`${BASE}/?draw#map=12.00/41.45/-81.70&theme=light`);
      await p.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await p.locator('.draw-panel').waitFor();
    };
    const draw = async (p, points) => {
      await p.getByRole('radio', { name: 'Straight' }).click();
      const box = await p.locator('.maplibregl-canvas').boundingBox();
      for (let i = 0; i < points; i++) {
        // Apart in time and place, or two clicks are a double one.
        await p.mouse.click(box.x + box.width / 2 + i * 70, box.y + box.height / 2 + (i % 2) * 60);
        await has(p, i + 1);
        await p.waitForTimeout(350);
      }
    };
    const has = (p, points) => p.locator('.draw-panel__stats', { hasText: new RegExp(`(?<!\\d)${points} points?`) }).waitFor({ timeout: 10_000 });
    const back = (p) => p.getByText('Your unsaved drawing is back.');
    const discard = async (p) => {
      await p.getByRole('button', { name: 'Close without saving' }).click();
      await p.getByRole('button', { name: 'Discard', exact: true }).click();
      await p.locator('.draw-panel').waitFor({ state: 'detached' });
    };
    const pages = [];
    const tab = async () => {
      const p = await page.context().newPage();
      pages.push(p);
      await open(p);
      return p;
    };
    try {
      const a = await tab();
      await draw(a, 2);
      const b = await tab();
      await has(b, 0);
      await draw(b, 3);
      assert.equal(await drafts(a), 2);

      // A reload brings back the tab's own, though the other's is newer.
      a.once('dialog', (dialog) => dialog.accept());
      await a.reload();
      await a.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await a.locator('[data-draw-start]').click();
      await back(a).waitFor({ timeout: 10_000 });
      await has(a, 2);

      // Discarding one leaves the other, and a tab closed for good leaves its drawing to the next.
      await discard(b);
      assert.equal(await drafts(a), 1);
      await a.close();
      await b.locator('[data-draw-start]').click();
      await back(b).waitFor();
      await has(b, 2);

      // A dragged point stays where it is let go, pressed again too.
      await b.getByRole('button', { name: 'Move point' }).click();
      const box = await b.locator('.maplibregl-canvas').boundingBox();
      const at = (x, y) => [box.x + box.width / 2 + x, box.y + box.height / 2 + y];
      const undo = b.getByRole('button', { name: 'Undo' });
      assert.equal(await undo.isDisabled(), true);
      await b.mouse.move(...at(70, 60));
      await b.mouse.down();
      await b.mouse.move(...at(100, 120), { steps: 4 });
      await b.mouse.up();
      await b.waitForTimeout(400);
      assert.equal(await undo.isEnabled(), true);
      const moved = await b.locator('.draw-panel__stats').textContent();
      await b.mouse.click(...at(100, 120));
      await b.waitForTimeout(200);
      assert.equal(await b.locator('.draw-panel__stats').textContent(), moved);

      // A session that ended goes to sign-in without asking.
      let asked = 0;
      b.on('dialog', (dialog) => { asked++; void dialog.accept(); });
      await b.route('**/v2/tracks/drawn', (route) => route.fulfill({ status: 401, json: {} }));
      await openSection(b, 'draw-section-track');
      await b.getByLabel('Date').fill('2009-05-03');
      await b.locator('.draw-panel__actions button').click();
      await b.waitForURL((url) => !url.search.includes('draw') || url.pathname !== '/', { timeout: 30_000 });
      assert.equal(asked, 0);
      assert.equal(await drafts(page), 1);

      // The account deleted in another tab takes a drawing still open with it.
      const c = await tab();
      c.on('dialog', (dialog) => { asked++; void dialog.accept(); });
      await back(c).waitFor();
      await page.evaluate(() => {
        const account = document.querySelector('[data-draw-account]').getAttribute('data-draw-account');
        localStorage.setItem('hmt_deleted_account', account);
        localStorage.removeItem('hmt_deleted_account');
      });
      await c.locator('.draw-panel').waitFor({ state: 'detached' });
      assert.equal(asked, 0);
      assert.equal(await drafts(page), 0);
    } finally {
      for (const p of pages) if (!p.isClosed()) await p.close();
      await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('hmt_draw_draft:')).forEach((k) => localStorage.removeItem(k)));
    }
  });

  it('Draw looks a restored leg up by the zoom it was drawn at, and a second finger ends a drag', async () => {
    const snaps = [];
    let refuse = true;
    const pages = [];
    const open = async (zoom) => {
      const p = await page.context().newPage();
      pages.push(p);
      await p.route('**/v2/path-legs', (route) => {
        const { from, to, snap_m } = route.request().postDataJSON();
        snaps.push(snap_m);
        return route.fulfill(refuse ? { status: 503, json: {} } : { json: { result: 'found', path: [[from.lon, from.lat], [to.lon, to.lat]] } });
      });
      await p.goto(`${BASE}/?draw#map=${zoom}/41.45/-81.70&theme=light`);
      await p.waitForFunction(() => Boolean(window.__holdmytrack), undefined, { timeout: 60_000 });
      await p.locator('.draw-panel').waitFor();
      return p;
    };
    const straight = (p) => p.locator('.draw-panel__stats', { hasText: '2 points · 1 straight leg' }).waitFor({ timeout: 10_000 });
    try {
      const a = await open(12);
      const box = await a.locator('.maplibregl-canvas').boundingBox();
      const [x, y] = [box.x + box.width / 2, box.y + box.height / 2];
      await a.mouse.click(x, y);
      await a.waitForTimeout(400);
      await a.mouse.click(x + 100, y + 40);
      await straight(a);

      await a.getByRole('button', { name: 'Move point' }).click();
      const undo = a.getByRole('button', { name: 'Undo' });
      const stats = a.locator('.draw-panel__stats');
      const touch = await a.context().newCDPSession(a);
      const fingers = (type, ...at) => touch.send('Input.dispatchTouchEvent', { type, touchPoints: at.map(([px, py], id) => ({ x: px, y: py, id })) });
      const before = await stats.textContent();
      await fingers('touchStart', [x + 100, y + 40]);
      await fingers('touchMove', [x + 110, y + 60]);
      await fingers('touchStart', [x + 110, y + 60], [x - 200, y - 100]);
      await fingers('touchMove', [x + 112, y + 62], [x - 210, y - 110]);
      await fingers('touchEnd');
      await a.waitForTimeout(300);
      assert.equal(await stats.textContent(), before);
      // The same with one finger moves it.
      await fingers('touchStart', [x + 100, y + 40]);
      await fingers('touchMove', [x + 110, y + 100]);
      await fingers('touchEnd');
      await a.waitForFunction((t) => document.querySelector('.draw-panel__stats').textContent !== t, before);
      await undo.click();
      await straight(a);

      const drawnAt = snaps[0];
      assert.ok(drawnAt > 0);
      await a.close();
      refuse = false;
      snaps.length = 0;
      const b = await open(6);
      await b.locator('.draw-panel__stats', { hasText: /2 points$/ }).waitFor({ timeout: 10_000 });
      assert.deepEqual(snaps, [drawnAt]);
    } finally {
      for (const p of pages) if (!p.isClosed()) await p.close();
      await page.evaluate(() => Object.keys(localStorage).filter((k) => k.startsWith('hmt_draw_draft:')).forEach((k) => localStorage.removeItem(k)));
    }
  });

  describe('the bell over a list of its own', () => {
    let all; // newest first
    let from; // the first one the server has yet
    let holdMore; // what a Show more waits for
    let signedOut = false;
    let passing = []; // what only pops up, with ids past any real one the tab remembers
    const bell = () => page.locator('[data-bell-menu]');
    const toasts = () => page.locator('.toast');
    const made = (i, over) => {
      // Later than any real one the tab remembers from the flows before.
      const at = new Date(Date.UTC(2040, 0, 1, 0, i)).toISOString();
      return { id: i, kind: 'import', at, announced_at: at, text: `n${i}`, failed: false, read: true, new: false, quiet: false, items: [], ...over };
    };
    const poll = () => page.evaluate(() => window.dispatchEvent(new Event('hmt:notifications-changed')));
    const texts = () => bell().locator('.notice__text').allTextContents();

    before(async () => {
      await page.route('**/v2/notifications**', async (route) => {
        if (route.request().method() !== 'GET') return route.fulfill({ status: 500 });
        if (signedOut) return route.fulfill({ status: 401, json: { error: 'unauthenticated', message: '' } });
        const cursor = new URL(route.request().url()).searchParams.get('before');
        if (cursor) await holdMore;
        const start = cursor ? all.findIndex((n) => String(n.id) === cursor) + 1 : from;
        const rows = all.slice(start, start + 20);
        const left = all.slice(from).filter((n) => !n.read);
        const next = start + 20 < all.length ? { next: String(rows.at(-1).id) } : {};
        return route.fulfill({
          json: { unseen: 0, unread: left.length, unread_failure: left.some((n) => n.failed), latest: all[from]?.announced_at, notifications: rows, passing: from === 0 ? passing : [], ...next },
        });
      });
    });
    beforeEach(async () => {
      holdMore = undefined;
      from = 1;
      all = Array.from({ length: 31 }, (_, i) => made(31 - i));
      await page.goto(`${BASE}/help`);
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 20);
    });
    after(() => page.unroute('**/v2/notifications**'));

    it('a notification that only pops up does so once, over an open list too, and is never listed', async () => {
      await bell().locator('summary').click();
      passing = [made(99, { id: 1e9, kind: 'route_edit', text: 'Route edit saved: Ridge' })];
      from = 0;
      await poll();
      const saved = toasts().filter({ hasText: 'Route edit saved: Ridge' });
      await saved.waitFor();
      assert.equal(await bell().locator('.bell-menu__count').isVisible(), false);
      assert.ok(!(await texts()).includes('Route edit saved: Ridge'));
      // The open list is over it, and its time waits until the list closes.
      const covered = () => saved.evaluate((box) => {
        const r = box.getBoundingClientRect();
        return !box.contains(document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2));
      });
      assert.equal(await covered(), true);
      await page.waitForTimeout(7000);
      assert.equal(await saved.count(), 1);
      await bell().locator('summary').click();
      assert.equal(await covered(), false);
      // In line with the bell, under the header.
      const [box, trigger, header] = await Promise.all([saved, bell(), page.locator('.page-header')].map((l) => l.boundingBox()));
      assert.ok(Math.abs(box.x + box.width - trigger.x - trigger.width) < 1, 'right edge in line with the bell');
      assert.ok(box.y >= header.y + header.height, 'below the header');
      // It leads nowhere: a click only closes it.
      const at = page.url();
      await saved.locator('.notice__main').click();
      await saved.waitFor({ state: 'detached' });
      assert.equal(page.url(), at);
      const again = page.waitForResponse('**/v2/notifications');
      await poll();
      await again;
      assert.equal(await saved.count(), 0);
      passing = [];
      // The flows after this one start from what is older than it.
      await page.evaluate(() => ['hmt.notificationsSince', 'hmt.notificationsPassing'].forEach((k) => sessionStorage.removeItem(k)));
    });

    it('pop-ups open clear of the Upload menu, and one a menu covers waits for it to close', async () => {
      const upload = page.locator('[data-upload-menu]');
      const account = page.locator('.user-menu');
      const size = page.viewportSize();
      try {
        passing = [made(98, { id: 1e9 + 10, kind: 'route_edit', text: 'Edit 0' })];
        from = 0;
        await poll();
        await toasts().waitFor();
        await upload.locator('summary').click();
        for (const width of [1280, 961, 960, 769]) {
          await page.setViewportSize({ width, height: 800 });
          const [menu, box] = await Promise.all([upload.locator('.upload-menu__dropdown'), toasts()].map((l) => l.boundingBox()));
          assert.ok(menu.x + menu.width <= box.x, `clear of the Upload menu at ${width}px`);
        }
        await page.setViewportSize(size);
        // The account menu covers only its right half.
        await account.locator('summary').click();
        await page.waitForTimeout(7000);
        assert.equal(await toasts().count(), 1);
        // More than show at once, none of them listed anywhere: all are kept until they can be seen.
        await bell().locator('summary').click();
        passing = [4, 3, 2, 1].map((i) => made(98, { id: 1e9 + 10 + i, kind: 'route_edit', text: `Edit ${i}` })).concat(passing);
        await poll();
        await toasts().filter({ hasText: 'Edit 4' }).waitFor();
        assert.deepEqual(await toasts().locator('.notice__main').allTextContents(), ['Edit 4', 'Edit 3', 'Edit 2', 'Edit 1', 'Edit 0']);
        await bell().locator('summary').click();
        await toasts().first().waitFor({ state: 'detached', timeout: 15_000 });
      } finally {
        passing = [];
        await page.setViewportSize(size);
        await page.evaluate(() => ['hmt.notificationsSince', 'hmt.notificationsPassing'].forEach((k) => sessionStorage.removeItem(k)));
      }
    });

    it('an announcement is listed and counted without a pop-up, and a withdrawn one leaves the list', async () => {
      await bell().locator('summary').click();
      await bell().locator('.bell-menu__more').click();
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 30);
      await bell().locator('summary').click();
      all[0] = made(31, { kind: 'announcement', text: 'New privacy policy', target: { kind: 'page', id: '/privacy' }, read: false, new: true, quiet: true });
      from = 0;
      await poll();
      const listed = bell().locator('a.notice__main', { hasText: 'New privacy policy' });
      await listed.waitFor({ state: 'attached' });
      assert.equal(await listed.getAttribute('href'), '/privacy');
      assert.equal(await toasts().count(), 0);
      all.splice(0, 1);
      await poll();
      await listed.waitFor({ state: 'detached' });
      assert.equal((await texts()).length, 30);
      // Further down too, on the pages Show more added: one changed and one withdrawn.
      Object.assign(all[25], { text: 'n5, corrected' });
      const gone = all.splice(27, 1)[0].text;
      await bell().locator('summary').click();
      await poll();
      await bell().locator('.notice__text', { hasText: 'n5, corrected' }).waitFor();
      assert.ok(!(await texts()).includes(gone));
      assert.deepEqual(await texts(), all.map((n) => n.text));
    });

    it('new notifications add only themselves to a list Show more made longer', async () => {
      all = Array.from({ length: 100 }, (_, i) => made(100 - i));
      from = 0;
      await page.reload();
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 20);
      await bell().locator('summary').click();
      await bell().locator('.bell-menu__more').click();
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 40);
      const asked = [];
      const onRequest = (r) => { if (r.url().includes('/v2/notifications?before=')) asked.push(r.url()); };
      page.on('request', onRequest);
      for (const i of [101, 102]) {
        all.unshift(made(i));
        // Opened again, the list reads its older rows again. One changed says when it has.
        await bell().locator('summary').click();
        await poll();
        await bell().locator('.notice__text', { hasText: new RegExp(`^n${i}$`) }).waitFor({ state: 'attached' });
        await page.waitForTimeout(300);
        assert.deepEqual(asked, [], 'older rows read with the list closed');
        all[30].text = `changed for ${i}`;
        await bell().locator('summary').click();
        await poll();
        await bell().locator('.notice__text', { hasText: `changed for ${i}` }).waitFor();
        assert.deepEqual(await texts(), all.slice(0, i - 60).map((n) => n.text));
        asked.length = 0;
      }
      page.off('request', onRequest);
      // And Show more goes on from the last one shown.
      await bell().locator('.bell-menu__more').click();
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 62);
      assert.deepEqual(await texts(), all.slice(0, 62).map((n) => n.text));
      // The flows after this one start from what is older than these.
      await page.evaluate(() => sessionStorage.removeItem('hmt.notificationsSince'));
    });

    it("pop-ups announced together keep their order, and failures don't push out one shown nowhere else", async () => {
      const at = made(90).at;
      const over = { read: false, new: true, announced_at: at };
      all = [made(89, over), made(88, over), made(87, over), made(86, over), ...all];
      from = 0;
      await poll();
      await toasts().filter({ hasText: 'n89' }).waitFor();
      assert.deepEqual(await toasts().locator('.notice__main').allTextContents(), ['n89', 'n88', 'n87']);
      all = [93, 92, 91].map((i) => made(i, { read: false, new: true, failed: true })).concat(all);
      await poll();
      await toasts().filter({ hasText: 'n93' }).waitFor();
      passing = [made(99, { id: 1e9, kind: 'route_edit', text: 'Route edit saved: Ridge' })];
      await poll();
      await toasts().filter({ hasText: 'Route edit saved: Ridge' }).waitFor();
      assert.deepEqual(await toasts().locator('.notice__main').allTextContents(), ['Route edit saved: Ridge', 'n93', 'n92']);
      // Opening the list closes the pop-ups it shows, and leaves the one it doesn't.
      await bell().locator('summary').click();
      await toasts().filter({ hasText: 'n93' }).waitFor({ state: 'detached' });
      assert.deepEqual(await toasts().locator('.notice__main').allTextContents(), ['Route edit saved: Ridge']);
      // One read late, its time before the newest known, still pops up.
      passing = [made(100, { id: 1e9 + 1, kind: 'route_edit', text: 'Track split: Ridge', announced_at: made(50).at }), ...passing];
      await poll();
      await toasts().filter({ hasText: 'Track split: Ridge' }).waitFor();
      passing = [];
      await page.evaluate(() => ['hmt.notificationsSince', 'hmt.notificationsPassing'].forEach((k) => sessionStorage.removeItem(k)));
    });

    it('14. a new notification pushes no row out, after Show more or during it', async () => {
      await bell().locator('summary').click();
      let answer;
      holdMore = new Promise((resolve) => { answer = resolve; });
      await bell().locator('.bell-menu__more').click();
      from = 0;
      await poll();
      await bell().locator('.notice__text', { hasText: /^n31$/ }).waitFor();
      answer();
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 31);
      assert.deepEqual(await texts(), all.map((n) => n.text));
      all.unshift(made(32));
      await poll();
      await page.waitForFunction(() => document.querySelectorAll('.notice').length === 32);
      assert.deepEqual(await texts(), all.map((n) => n.text));
    });

    it('15. Mark all as read is offered for an unread one further down than the rows shown', async () => {
      Object.assign(all.at(-1), { read: false, failed: true });
      await poll();
      await bell().locator('.bell-menu__alert').waitFor();
      await bell().locator('summary').click();
      assert.equal(await bell().locator('.notice--unread').count(), 0);
      await bell().locator('.bell-menu__read-all').waitFor();
    });

    it("16. successes don't push a failure's pop-up out, and one another page showed doesn't come back", async () => {
      from = 0;
      for (const [i, failed] of [[40, true], [41, false], [42, false], [43, false]]) {
        all.unshift(made(i, { failed, new: true, read: false }));
        await poll();
        await toasts().filter({ hasText: `n${i}` }).waitFor();
      }
      assert.deepEqual(await toasts().locator('.notice__main').allTextContents(), ['n43', 'n42', 'n40']);
      all.unshift(made(44, { new: true, read: false }));
      // As the page Back left would have: this one still remembers n43.
      await page.evaluate((at) => sessionStorage.setItem('hmt.notificationsSince', at), all[0].announced_at);
      await poll();
      await bell().locator('.notice__text', { hasText: /^n44$/ }).waitFor({ state: 'attached' });
      assert.equal(await toasts().filter({ hasText: 'n44' }).count(), 0);
    });

    it('17. Mark as read works after a poll that changed nothing, and again after the server failed it', async () => {
      from = 0;
      Object.assign(all[0], { read: false });
      await poll();
      const unread = bell().locator('.notice--unread');
      await bell().locator('summary').click();
      await unread.waitFor();
      for (let i = 0; i < 2; i += 1) {
        const same = page.waitForResponse('**/v2/notifications');
        await poll();
        await same;
        await page.waitForTimeout(200);
        // The mock refuses every write, so only the page itself can have marked it.
        await bell().locator('.notice__read').click();
        assert.equal(await unread.count(), 0, `click ${i + 1}`);
        await poll();
        await unread.waitFor();
      }
    });

    it('18. what finished while signed out only counts after signing in again in the same tab', async () => {
      const kept = () => page.evaluate(() => sessionStorage.getItem('hmt.notificationsSince'));
      assert.notEqual(await kept(), null);
      signedOut = true;
      await poll();
      await page.waitForFunction(() => sessionStorage.getItem('hmt.notificationsSince') === null);
      signedOut = false;
      all.unshift(made(59, { new: true, read: false }));
      from = 0;
      await poll();
      await bell().locator('.notice__text', { hasText: /^n59$/ }).waitFor({ state: 'attached' });
      assert.equal(await toasts().count(), 0);
      // A signed-out page forgets it too.
      const visitor = await browser.newContext();
      const signedOutPage = await visitor.newPage();
      await signedOutPage.addInitScript(() => sessionStorage.setItem('hmt.notificationsSince', '2026-01-01T00:00:00Z'));
      await signedOutPage.goto(`${BASE}/help`);
      assert.equal(await signedOutPage.evaluate(() => sessionStorage.getItem('hmt.notificationsSince')), null);
      await visitor.close();
    });
  });
});
