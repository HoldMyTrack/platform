# App Store listing screenshots

The iPhone screenshots, English only: `raw/en/` holds the captures at 1320×2868, and `brand/play/source/render.mjs` draws the callouts in `iphone.json` over them into `brand/app-store/en/`. App Store Connect's iPhone slot, the 6.1-inch and 6.3-inch displays, takes 1206×2622, so `brand/app-store/en-6.3/` holds the same images scaled to that size; the two shapes differ by under 0.1%.

## Retaking them

Run a build with `HMT_API_BASE_URL=https://holdmytrack.com` on the iPhone 18 Pro Max simulator, with `xcrun simctl status_bar <device> override --time 9:41 --batteryState charged --batteryLevel 100 --cellularBars 4 --wifiBars 3`, the light appearance and the location set to Beachwood, Ohio (`xcrun simctl location <device> set 41.4755,-81.4916`). Sign in with **Try the demo**, then capture each view with `xcrun simctl io <device> screenshot`:
- `iphone-01-map`: Tracks tab, Day #3 focused with Zoom, the panel dragged down.
- `iphone-02-fog`: that view with Fog at City.
- `iphone-03-fog-exact`: that view with Fog at Exact.
- `iphone-04-trip`: Trips tab at its opening view.
- `iphone-05-track`: Day #3 focused, its Info open.
- `iphone-06-spots`: Tracks tab after Find my location.
- `iphone-07-you`: You tab.

```sh
node brand/play/source/render.mjs brand/app-store/source/iphone.json en brand/app-store/en
for f in brand/app-store/en/*.png; do sips -z 2622 1206 "$f" --out brand/app-store/en-6.3/; done
```

A callout's `x`, `y`, `w` and `to` are the capture's own pixels, as in `brand/play/source/README.md`.