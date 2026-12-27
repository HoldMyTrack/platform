# App Store listing screenshots

The iPhone screenshots, English only: `raw/en/` holds the captures at 1320×2868, and `brand/play/source/render.mjs` draws the callouts in `iphone.json` over them into `brand/app-store/en/`. App Store Connect's iPhone slot, the 6.1-inch and 6.3-inch displays, takes 1206×2622, so `brand/app-store/en-6.3/` holds the same images scaled to that size; the two shapes differ by under 0.1%.

## Retaking them

Run a build with `HMT_API_BASE_URL=https://holdmytrack.com` and `CURRENT_PROJECT_VERSION` set to `git rev-list --count HEAD` (production answers build 1 with the Update screen) on the iPhone 18 Pro Max simulator, with `xcrun simctl status_bar <device> override --time 9:41 --batteryState charged --batteryLevel 100 --cellularBars 4 --wifiBars 3`, the light appearance and the location set to Beachwood, Ohio (`xcrun simctl location <device> set 41.4755,-81.4916`). Sign in with **Try the demo** once and take every view in that session: production allows five demo sign-ins an hour from one address. Turn Playgrounds on in Places for every view but the plan. Capture each with `xcrun simctl io <device> screenshot --mask=ignored`, which keeps the corners square but leaves out the Dynamic Island; copy that from a second capture with `--mask=black`:
- `iphone-01-map`: Tracks tab, Day #3 focused with Zoom, the panel half open.
- `iphone-02-fog`: that view with the panel dragged down and Fog at City.
- `iphone-03-fog-exact`: that view with Fog at Exact.
- `iphone-04-trip`: Trips tab at its opening view.
- `iphone-05-track`: Day #3 focused, its Info open.
- `iphone-06-spots`: Tracks tab after Find my location at University Circle (`41.5075,-81.6090`), the panel dragged down, with all six kinds picked and the Places menu open. Wait about 12 seconds first, while the markers fade in.
- `iphone-07-you`: You tab.
- `iphone-08-plan`: You tab, Plans, Presque Isle bike ride focused.

```sh
node brand/play/source/render.mjs brand/app-store/source/iphone.json en brand/app-store/en
for f in brand/app-store/en/*.png; do sips -z 2622 1206 "$f" --out brand/app-store/en-6.3/; done
```

A callout's `x`, `y`, `w` and `to` are the capture's own pixels, as in `brand/play/source/README.md`.