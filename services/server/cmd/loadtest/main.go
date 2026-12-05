// cmd/loadtest drives the load-test sessions docs/PERFORMANCE.md logs: it creates test accounts,
// uploads tracks, browses the map the way the web client does and reports latency, and
// deletes the accounts again. Run it from services/server against a deployment you may load:
//
//	go run ./cmd/loadtest -base https://example.com -dir /tmp/lt signup 21
//	go run ./cmd/loadtest -base https://example.com -dir /tmp/lt seed
//	go run ./cmd/loadtest -base https://example.com -dir /tmp/lt browse 25 3m
//	go run ./cmd/loadtest -base https://example.com -dir /tmp/lt cleanup
//
// seed and import send more files than an account may upload in an hour, so run them against
// an api with UPLOADS_PER_HOUR raised, and browse against one with TILES_PER_MINUTE raised
// (docs/PERFORMANCE.md).
//
// Subcommands:
//
//	signup N        create N accounts on the /signup page (the deployment must skip email
//	                verification and Turnstile meanwhile, docs/PERFORMANCE.md "Test accounts");
//	                their sessions go to -dir/tokens.json
//	seed            upload every demo track (internal/httpapi/demo_data) to every account
//	gen K N         write K sets of N tracks each to -dir/set-1..K, demo tracks moved apart and
//	                back in time so every file is new; -long keeps the three tracks of 200+ z14
//	                tiles
//	import K        upload set-1..K, one per account, all accounts at once, each set's files one
//	                at a time as the web's Upload menu sends them
//	browse VUS DUR  VUS people at the map for DUR, each in Normal or Fog mode (or all in
//	                -mode), panning and zooming and requesting the tiles the web client would;
//	                each keeps a browser-like tile cache unless -cold; Normal visitors from z4 ask
//	                for the area's track list on every view, as the web does after each settled
//	                move, and Spots visitors at z10-12 also ask "Show in this area". Latency per
//	                tile layer, tracks-area and spots-area every 30 s
//	library VUS DUR VUS people in the Library for DUR, each paging, sorting and filtering from
//	                the bounds the page reports; latency per move every 30 s
//	gpx             every load account downloads its newest downloadable tracks, one page's
//	                worth, all at once; the server takes 60 an hour from an account
//	probe           upload one new track from the last account and time it until it's processed
//	cleanup         delete every account in tokens.json
//
// browse, library and gpx use the first 20 accounts, the last being the probe's, or with
// -account N only the Nth, for a session measuring one heavy account.
//
// Nothing it writes goes in the repo: tokens and track sets live in -dir.
package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"math"
	mrand "math/rand"
	"mime/multipart"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

var (
	base     = flag.String("base", "", "the deployment's origin, e.g. https://example.com (required)")
	dir      = flag.String("dir", "", "working directory for tokens.json and track sets (required)")
	demoDir  = flag.String("demo", "internal/httpapi/demo_data", "the demo tracks, relative to services/server")
	emailFmt = flag.String("email", "loadtest+%02d@holdmytrack.com", "test account address, numbered from 1")
	only     = flag.Int("account", 0, "browse, library, gpx: use only this account, numbered from 1 in tokens.json")
	long     = flag.Bool("long", false, "gen: keep the long demo tracks (200+ z14 tiles each)")
	client   = &http.Client{Timeout: 60 * time.Second, Transport: &http.Transport{MaxIdleConnsPerHost: 512}}
	// noRedirect reads the /signup page's 303 itself: following it would load the page signed out.
	noRedirect = &http.Client{Timeout: 60 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	upload     = &http.Client{Timeout: 30 * time.Minute}
)

type acct struct {
	Email    string `json:"email"`
	Password string `json:"password"`
	Token    string `json:"token"`
}

func inDir(name string) string { return filepath.Join(*dir, name) }

func loadAccts() []acct {
	b, err := os.ReadFile(inDir("tokens.json"))
	must(err)
	var a []acct
	must(json.Unmarshal(b, &a))
	return a
}

// people is the accounts browse, library and gpx act as: the -account one, or the load
// accounts, which are all but the probe's last.
func people() []acct {
	a := loadAccts()
	if *only > 0 {
		if *only > len(a) {
			must(fmt.Errorf("-account %d: tokens.json has %d", *only, len(a)))
		}
		return a[*only-1 : *only]
	}
	return a[:min(len(a), 20)]
}

func must(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, "fatal:", err)
		os.Exit(1)
	}
}

func main() {
	flag.Parse()
	// Every request's URL is base plus a path that starts with "/".
	*base = strings.TrimRight(*base, "/")
	args := flag.Args()
	if len(args) < 1 || *dir == "" || (*base == "" && args[0] != "gen") {
		fmt.Fprintln(os.Stderr, "usage: loadtest -base URL -dir DIR signup N | seed | gen K N | import K | browse VUS DUR | library VUS DUR | gpx | probe | cleanup")
		os.Exit(2)
	}
	must(os.MkdirAll(*dir, 0o700))
	os.Args = append([]string{os.Args[0]}, args...)
	switch os.Args[1] {
	case "signup":
		n, _ := strconv.Atoi(os.Args[2])
		signup(n)
	case "seed":
		seed()
	case "gen":
		k, _ := strconv.Atoi(os.Args[2])
		n, _ := strconv.Atoi(os.Args[3])
		gen(k, n)
	case "browse":
		v, _ := strconv.Atoi(os.Args[2])
		d, _ := time.ParseDuration(os.Args[3])
		browse(v, d)
	case "library":
		v, _ := strconv.Atoi(os.Args[2])
		d, _ := time.ParseDuration(os.Args[3])
		library(v, d)
	case "gpx":
		gpxDownloads()
	case "import":
		k, _ := strconv.Atoi(os.Args[2])
		importSets(k)
	case "probe":
		probe()
	case "cleanup":
		cleanup()
	}
}

// ---- accounts

// signup refuses to run over an existing tokens.json: its accounts' sessions and password are
// only there, and losing them leaves accounts cleanup can't delete.
func signup(n int) {
	if _, err := os.Stat(inDir("tokens.json")); err == nil {
		fmt.Fprintln(os.Stderr, "signup: tokens.json exists; run cleanup and remove it first")
		os.Exit(1)
	}
	var out []acct
	secret := make([]byte, 12)
	_, err := rand.Read(secret)
	must(err)
	password := "lt-" + hex.EncodeToString(secret) // one per run, kept in tokens.json
	// A form's Origin is the bare scheme://host the server compares with APP_BASE_URL.
	u, err := url.Parse(*base)
	must(err)
	origin := u.Scheme + "://" + u.Host
	for i := 1; i <= n; i++ {
		email := fmt.Sprintf(*emailFmt, i)
		// The /signup page's form, the only way to make an account; its 303 sets the session
		// cookie, whose token the other subcommands send as a bearer.
		form := url.Values{"email": {email}, "password": {password}, "timezone": {"UTC"}}
		req, _ := http.NewRequest("POST", origin+"/signup", strings.NewReader(form.Encode()))
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("Origin", origin)
		resp, err := noRedirect.Do(req)
		must(err)
		rb, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		var token string
		for _, c := range resp.Cookies() {
			if c.Name == "holdmytrack_session" {
				token = c.Value
			}
		}
		fmt.Printf("%s %d %s\n", email, resp.StatusCode, trunc(string(rb), 200))
		if resp.StatusCode != http.StatusSeeOther || token == "" {
			continue
		}
		out = append(out, acct{email, password, token})
		// After every account, so a run cut short leaves cleanup every account it made.
		b, _ := json.MarshalIndent(out, "", " ")
		must(os.WriteFile(inDir("tokens.json"), b, 0o600))
	}
}

func cleanup() {
	for _, a := range loadAccts() {
		body, _ := json.Marshal(map[string]string{"email": a.Email})
		req, _ := http.NewRequest("DELETE", *base+"/v2/account", bytes.NewReader(body))
		req.Header.Set("Authorization", "Bearer "+a.Token)
		req.Header.Set("Content-Type", "application/json")
		resp, err := client.Do(req)
		if err != nil {
			fmt.Println(a.Email, err)
			continue
		}
		rb, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		fmt.Println(a.Email, resp.StatusCode, trunc(string(rb), 200))
	}
}

// ---- uploads

// busyRetries counts the uploads the server refused as busy and uploadFile sent again.
var busyRetries atomic.Int64

// uploadFile sends one file and returns the time from the first try. A refusal as busy, the
// server checking as many files as it lets wait, is sent again after a pause, as the clients do:
// many accounts seeding at once reach it, and a seed that gave up on it lost files.
func uploadFile(c *http.Client, tok, name string, data []byte) (int, []byte, time.Duration, error) {
	t := time.Now()
	for {
		var buf bytes.Buffer
		mw := multipart.NewWriter(&buf)
		fw, _ := mw.CreateFormFile("file", name)
		fw.Write(data)
		mw.Close()
		req, _ := http.NewRequest("POST", *base+"/v2/tracks/upload", &buf)
		req.Header.Set("Authorization", "Bearer "+tok)
		req.Header.Set("Content-Type", mw.FormDataContentType())
		resp, err := c.Do(req)
		if err != nil {
			return 0, nil, time.Since(t), err
		}
		rb, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		if resp.StatusCode == http.StatusTooManyRequests && bytes.Contains(rb, []byte(`"upload_busy"`)) && time.Since(t) < 5*time.Minute {
			busyRetries.Add(1)
			time.Sleep(time.Second + time.Duration(mrand.Intn(2000))*time.Millisecond)
			continue
		}
		return resp.StatusCode, rb, time.Since(t), nil
	}
}

func demoFiles() []string {
	f, _ := filepath.Glob(filepath.Join(*demoDir, "*.gpx"))
	sort.Strings(f)
	return f
}

func seed() {
	accts := loadAccts()
	files := demoFiles()
	st := newStats()
	var wg sync.WaitGroup
	t0 := time.Now()
	for _, a := range accts {
		wg.Add(1)
		go func(a acct) {
			defer wg.Done()
			for _, f := range files {
				data, _ := os.ReadFile(f)
				code, rb, d, err := uploadFile(upload, a.Token, filepath.Base(f), data)
				st.add("upload", code, d, err)
				if code != 202 && code != 200 {
					fmt.Println(a.Email, filepath.Base(f), code, err, trunc(string(rb), 200))
				}
			}
		}(a)
	}
	wg.Wait()
	fmt.Printf("seed uploads done in %s, %d sent again after a busy refusal\n", time.Since(t0).Round(time.Second), busyRetries.Load())
	st.print()
}

var latRe = regexp.MustCompile(`lat="(-?[0-9.]+)"`)
var lonRe = regexp.MustCompile(`lon="(-?[0-9.]+)"`)
var timeRe = regexp.MustCompile(`<time>([^<]+)</time>`)

// shift moves a GPX by (dlat, dlon) degrees and by days, so every copy has a distinct hash,
// a distinct place on the fog map and a distinct date.
func shift(gpx []byte, dlat, dlon float64, days int) []byte {
	sh := func(re *regexp.Regexp, key string, d float64) func([]byte) []byte {
		return func(m []byte) []byte {
			v, _ := strconv.ParseFloat(string(re.FindSubmatch(m)[1]), 64)
			return []byte(fmt.Sprintf(`%s="%.6f"`, key, v+d))
		}
	}
	gpx = latRe.ReplaceAllFunc(gpx, sh(latRe, "lat", dlat))
	gpx = lonRe.ReplaceAllFunc(gpx, sh(lonRe, "lon", dlon))
	gpx = timeRe.ReplaceAllFunc(gpx, func(m []byte) []byte {
		t, err := time.Parse(time.RFC3339, string(timeRe.FindSubmatch(m)[1]))
		if err != nil {
			return m
		}
		return []byte("<time>" + t.AddDate(0, 0, -days).Format(time.RFC3339) + "</time>")
	})
	return gpx
}

func gen(k, n int) {
	var files []string
	for _, f := range demoFiles() {
		// The three demo tracks of 200+ z14 tiles each (the 1,478 km "2026-01-22 Vietnam" drive and
		// two Niagara trips) are left out by default: an import made of copies of them measures
		// those tracks, not an import.
		if *long || !strings.Contains(f, "01-22 Vietnam") && !strings.Contains(f, "07-13 Niagara") && !strings.Contains(f, "07-17 Niagara") {
			files = append(files, f)
		}
	}
	src := make([][]byte, len(files))
	for i, f := range files {
		src[i], _ = os.ReadFile(f)
	}
	for a := 1; a <= k; a++ {
		set := inDir(fmt.Sprintf("set-%d", a))
		must(os.MkdirAll(set, 0o755))
		var size int
		for i := 0; i < n; i++ {
			// a spiral of offsets, ~0.05° (5 km) apart, so copies spread outward around each origin
			ang := float64(i) * 2.399963
			r := 0.05 * math.Sqrt(float64(i+1)) * float64(a)
			g := shift(src[i%len(src)], r*math.Sin(ang), r*math.Cos(ang), i+a*1000)
			must(os.WriteFile(filepath.Join(set, fmt.Sprintf("a%d-track-%04d.gpx", a, i)), g, 0o644))
			size += len(g)
		}
		fmt.Printf("set-%d %d files %.1f MB\n", a, n, float64(size)/1e6)
	}
}

func importSets(k int) {
	accts := loadAccts()
	var wg sync.WaitGroup
	for a := 1; a <= k; a++ {
		wg.Add(1)
		go func(a int, ac acct) {
			defer wg.Done()
			files, err := filepath.Glob(filepath.Join(inDir(fmt.Sprintf("set-%d", a)), "*.gpx"))
			must(err)
			sort.Strings(files)
			t0 := time.Now()
			failed := 0
			for _, f := range files {
				code, rb, _, err := uploadFile(upload, ac.Token, filepath.Base(f), mustRead(f))
				if err != nil || code >= 300 {
					failed++
					fmt.Printf("%s set-%d %s: %d err=%v %s\n", time.Now().Format("15:04:05"), a, filepath.Base(f), code, err, trunc(string(rb), 200))
				}
			}
			fmt.Printf("%s set-%d: %d files sent in %s, %d failed\n", time.Now().Format("15:04:05"), a, len(files), time.Since(t0).Round(time.Millisecond), failed)
		}(a, accts[a-1])
	}
	wg.Wait()
}

func probe() {
	accts := loadAccts()
	a := accts[len(accts)-1]
	files := demoFiles()
	g := shift(mustRead(files[mrand.Intn(len(files))]), mrand.Float64()*0.2, mrand.Float64()*0.2, mrand.Intn(3000)+5000)
	code, rb, d, err := uploadFile(client, a.Token, "probe.gpx", g)
	fmt.Printf("probe upload %d in %s err=%v %s\n", code, d.Round(time.Millisecond), err, trunc(string(rb), 200))
	var r struct {
		ExternalID string `json:"external_id"`
	}
	json.Unmarshal(rb, &r)
	if r.ExternalID == "" {
		return
	}
	t0 := time.Now()
	for {
		req, _ := http.NewRequest("GET", *base+"/v2/uploads/"+r.ExternalID, nil)
		req.Header.Set("Authorization", "Bearer "+a.Token)
		resp, err := client.Do(req)
		if err == nil {
			sb, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			var s struct{ Status string }
			json.Unmarshal(sb, &s)
			if s.Status == "done" || s.Status == "failed" {
				fmt.Printf("probe %s after %s\n", s.Status, time.Since(t0).Round(time.Second))
				return
			}
		}
		time.Sleep(5 * time.Second)
	}
}

func mustRead(f string) []byte {
	b, err := os.ReadFile(f)
	must(err)
	return b
}

// ---- browse

type pt struct{ lat, lon float64 }

func centres() []pt {
	var out []pt
	for _, f := range demoFiles() {
		b := mustRead(f)
		la := latRe.FindSubmatch(b)
		lo := lonRe.FindSubmatch(b)
		if la == nil || lo == nil {
			continue
		}
		x, _ := strconv.ParseFloat(string(la[1]), 64)
		y, _ := strconv.ParseFloat(string(lo[1]), 64)
		out = append(out, pt{x, y})
	}
	return out
}

// The served style's tiers (apps/web/src/map/coverageStyle.ts and the layers' own zoom ranges): Fog
// draws whole countries below z3 and whole regions below z7, its veil from z7; Normal draws
// tracks from z4. Every tile source stops at z14 and is stretched past it.
const (
	countryMaxZoom = 3
	regionMaxZoom  = 7
	tracksMinZoom  = 4
	spotsMinZoom   = 13
	sourceMaxZoom  = 14
	viewW, viewH   = 1280, 800 // a laptop browser window, CSS pixels; the clients draw tiles 512 px
)

// layers returns the tile layers the web client requests at whole zoom z in mode, each as
// "name:ext", and the zoom it requests them at.
func layers(mode string, spots bool, z int) ([]string, int) {
	tz := min(z, sourceMaxZoom)
	var out []string
	switch mode {
	case "normal":
		if z >= tracksMinZoom {
			out = append(out, "tracks:mvt")
		}
	default: // fog
		switch {
		case z < countryMaxZoom:
			out = append(out, "countries:mvt")
		case z < regionMaxZoom:
			out = append(out, "regions:mvt")
		default:
			out = append(out, "fog-vector:mvt")
		}
	}
	if spots && z >= spotsMinZoom {
		out = append(out, "spots:mvt")
	}
	return out, tz
}

// Below spotsMinZoom the web draws places only when asked, "Show in this area" (SPEC.md
// FR-14.4): a live query over the window's box rather than a tile. A Spots visitor at those
// zooms asks on one view in areaShare.
const (
	spotsInAreaMinZoom = 10
	areaShare          = 3
	areaCategories     = "playground,dog_park,monument,viewpoint,waterfall,history"
)

func asksArea(spots bool, z, roll int) bool {
	return spots && z >= spotsInAreaMinZoom && z < spotsMinZoom && roll%areaShare == 0
}

// windowBBox is the window's west, south, east and north in degrees, centred on c at zoom z.
// East can exceed 180 and west fall below -180 where the window crosses the antimeridian; the
// server's parseBBox takes either.
func windowBBox(c pt, z int) [4]float64 {
	n := math.Exp2(float64(z))
	hw, hh := float64(viewW)/512/2, float64(viewH)/512/2
	fx := (c.lon + 180) / 360 * n
	lr := c.lat * math.Pi / 180
	fy := (1 - math.Log(math.Tan(lr)+1/math.Cos(lr))/math.Pi) / 2 * n
	lat := func(y float64) float64 {
		y = math.Max(0, math.Min(n, y))
		return math.Atan(math.Sinh(math.Pi*(1-2*y/n))) * 180 / math.Pi
	}
	return [4]float64{(fx-hw)/n*360 - 180, lat(fy + hh), (fx+hw)/n*360 - 180, lat(fy - hh)}
}

// visitor is one simulated person at the map: one account, one mode at a time, and — unless
// -cold — a tile cache like a browser's, which keeps every tile it has fetched for good (they
// carry the account's tile version and are served immutable, IMPLEMENTATION.md §4.2.6).
type visitor struct {
	r     *mrand.Rand
	tok   string
	mode  string
	spots bool
	c     pt
	z     int
	cache map[string]bool
}

// onlyMode pins every visitor to one mode for the whole run, for a session measuring one.
var onlyMode = flag.String("mode", "", "browse: keep every visitor in this mode (normal or fog) instead of the usual mix")

func pickMode(r *mrand.Rand) string {
	if *onlyMode != "" {
		return *onlyMode
	}
	if r.Intn(100) < 50 {
		return "normal"
	}
	return "fog"
}

// step moves the visitor the way people use the map: mostly panning about half a screen,
// sometimes zooming in or out a level, now and then pulling right out to see a country and
// coming back, and rarely switching mode.
func (v *visitor) step() {
	switch n := v.r.Intn(100); {
	case n < 55:
		// Half a screen in a random direction, in degrees at this zoom.
		span := 360 / math.Exp2(float64(v.z)) * (float64(viewW) / 512)
		v.c.lon += (v.r.Float64() - 0.5) * span
		v.c.lat += (v.r.Float64() - 0.5) * span * float64(viewH) / float64(viewW) * math.Cos(v.c.lat*math.Pi/180)
		// The map stops at Web Mercator's edge and wraps east-west, as the web client's does; a
		// centre past a pole sends view's tile rows to infinity.
		v.c.lat = math.Max(-85, math.Min(85, v.c.lat))
		v.c.lon = math.Mod(math.Mod(v.c.lon+180, 360)+360, 360) - 180
	case n < 80:
		if v.r.Intn(2) == 0 {
			v.z = max(v.z-1, 2)
		} else {
			v.z = min(v.z+1, 17)
		}
	case n < 92:
		v.z = 2 + v.r.Intn(4) // out to a country or region
	case n < 97:
		v.z = 11 + v.r.Intn(4) // back into a city
	default:
		v.mode = pickMode(v.r)
	}
}

// -cold drops the tile cache: every view fetches all its tiles again, the worst case the
// 2026-10-08 and 2026-10-09 runs measured.
var cold = flag.Bool("cold", false, "browse: no tile cache, every view fetches every tile")

func browse(vus int, dur time.Duration) {
	accts := people()
	cs := centres()
	st := newStats()
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	defer cancel()
	var wg sync.WaitGroup
	var views, hits atomic.Int64
	for i := 0; i < vus; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			r := mrand.New(mrand.NewSource(int64(i) + time.Now().UnixNano()))
			// Opening the map frames the account's latest track, at city zoom (SPEC.md FR-4.4).
			v := &visitor{r: r, tok: accts[i%len(accts)].Token, mode: pickMode(r), spots: r.Intn(5) == 0,
				c: cs[r.Intn(len(cs))], z: 12 + r.Intn(3), cache: map[string]bool{}}
			time.Sleep(time.Duration(r.Intn(3000)) * time.Millisecond)
			for ctx.Err() == nil {
				hits.Add(int64(view(ctx, st, v)))
				views.Add(1)
				time.Sleep(time.Duration(1500+r.Intn(2500)) * time.Millisecond)
				v.step()
			}
		}(i)
	}
	t0 := time.Now()
	report(st, &wg, func() string {
		return fmt.Sprintf("vus=%d views=%d cached tiles=%d", vus, views.Load(), hits.Load())
	})
	secs := time.Since(t0).Seconds()
	reqs := st.total()
	fmt.Printf("=== FINAL vus=%d dur=%s cold=%v views=%d (%.1f views/s) requests=%d (%.1f/s, %.1f a view) cached tiles=%d\n",
		vus, dur, *cold, views.Load(), float64(views.Load())/secs, reqs, float64(reqs)/secs, float64(reqs)/math.Max(1, float64(views.Load())), hits.Load())
	st.print()
}

// report prints the last 30 s's latencies, headed by progress(), until wg is done.
func report(st *stats, wg *sync.WaitGroup, progress func() string) {
	tick := time.NewTicker(30 * time.Second)
	defer tick.Stop()
	done := make(chan struct{})
	go func() { wg.Wait(); close(done) }()
	t0 := time.Now()
	for {
		select {
		case <-tick.C:
			fmt.Printf("--- %s  %s\n", time.Since(t0).Round(time.Second), progress())
			st.printInterval()
		case <-done:
			return
		}
	}
}

// view requests the tiles the visitor's window shows at its zoom, in its mode, six at a time
// like a browser, skipping those its cache already holds. It returns how many it skipped.
func view(ctx context.Context, st *stats, v *visitor) int {
	ls, tz := layers(v.mode, v.spots, v.z)
	// The window in tiles of zoom tz: viewW/512 tiles across at zoom z, twice as many per zoom
	// level the tiles are deeper than that.
	scale := math.Exp2(float64(tz - v.z))
	hw, hh := float64(viewW)/512/2*scale, float64(viewH)/512/2*scale
	n := math.Exp2(float64(tz))
	fx := (v.c.lon + 180) / 360 * n
	lr := v.c.lat * math.Pi / 180
	fy := (1 - math.Log(math.Tan(lr)+1/math.Cos(lr))/math.Pi) / 2 * n
	sem := make(chan struct{}, 6)
	var wg sync.WaitGroup
	skipped := 0
	for _, l := range ls {
		parts := strings.SplitN(l, ":", 2)
		for x := int(math.Floor(fx - hw)); x <= int(math.Floor(fx+hw)); x++ {
			for y := int(math.Floor(fy - hh)); y <= int(math.Floor(fy+hh)); y++ {
				if y < 0 || y >= int(n) {
					continue
				}
				wx := ((x % int(n)) + int(n)) % int(n)
				key := fmt.Sprintf("%s/%d/%d/%d", parts[0], tz, wx, y)
				if !*cold {
					if v.cache[key] {
						skipped++
						continue
					}
					v.cache[key] = true
				}
				url := fmt.Sprintf("%s/tiles/v1/%s.%s", *base, key, parts[1])
				wg.Add(1)
				sem <- struct{}{}
				go func(name, url string) {
					defer wg.Done()
					defer func() { <-sem }()
					req, _ := http.NewRequestWithContext(ctx, "GET", url, nil)
					req.Header.Set("Authorization", "Bearer "+v.tok)
					t := time.Now()
					resp, err := client.Do(req)
					if err == nil {
						io.Copy(io.Discard, resp.Body)
						resp.Body.Close()
					}
					if ctx.Err() != nil {
						return
					}
					code := 0
					if resp != nil {
						code = resp.StatusCode
					}
					st.add(name, code, time.Since(t), err)
				}(parts[0], url)
			}
		}
	}
	wg.Wait()
	b := windowBBox(v.c, v.z)
	if v.mode == "normal" && v.z >= tracksMinZoom {
		get(ctx, st, v, "tracks-area", fmt.Sprintf("%s/v2/tracks/area?bbox=%.5f,%.5f,%.5f,%.5f", *base, b[0], b[1], b[2], b[3]))
	}
	if asksArea(v.spots, v.z, v.r.Intn(areaShare)) {
		get(ctx, st, v, "spots-area", fmt.Sprintf("%s/v2/spots?bbox=%.5f,%.5f,%.5f,%.5f&categories=%s", *base, b[0], b[1], b[2], b[3], areaCategories))
	}
	return skipped
}

// get asks for url as v and records its latency under name.
func get(ctx context.Context, st *stats, v *visitor, name, url string) {
	req, _ := http.NewRequestWithContext(ctx, "GET", url, nil)
	req.Header.Set("Authorization", "Bearer "+v.tok)
	t := time.Now()
	resp, err := client.Do(req)
	code := 0
	if err == nil {
		io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		code = resp.StatusCode
	}
	if ctx.Err() == nil {
		st.add(name, code, time.Since(t), err)
	}
}

// ---- stats

type stats struct {
	mu     sync.Mutex
	lat    map[string][]time.Duration
	codes  map[string]map[int]int
	errs   map[string]int
	ilat   map[string][]time.Duration
	icodes map[string]map[int]int
}

func newStats() *stats {
	return &stats{lat: map[string][]time.Duration{}, codes: map[string]map[int]int{}, errs: map[string]int{}, ilat: map[string][]time.Duration{}, icodes: map[string]map[int]int{}}
}

func (s *stats) add(name string, code int, d time.Duration, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.codes[name] == nil {
		s.codes[name] = map[int]int{}
	}
	if s.icodes[name] == nil {
		s.icodes[name] = map[int]int{}
	}
	if err != nil {
		s.errs[name]++
		s.codes[name][0]++
		s.icodes[name][0]++
		return
	}
	s.lat[name] = append(s.lat[name], d)
	s.ilat[name] = append(s.ilat[name], d)
	s.codes[name][code]++
	s.icodes[name][code]++
}

func pct(d []time.Duration, p float64) time.Duration {
	if len(d) == 0 {
		return 0
	}
	sort.Slice(d, func(i, j int) bool { return d[i] < d[j] })
	return d[int(math.Min(float64(len(d)-1), p*float64(len(d))))]
}

func dump(lat map[string][]time.Duration, codes map[string]map[int]int) {
	names := make([]string, 0, len(codes))
	for n := range codes {
		names = append(names, n)
	}
	sort.Strings(names)
	for _, n := range names {
		d := lat[n]
		fmt.Printf("  %-16s n=%-6d p50=%-8s p95=%-8s p99=%-8s max=%-8s codes=%v\n", n, len(d),
			pct(d, .5).Round(time.Millisecond), pct(d, .95).Round(time.Millisecond), pct(d, .99).Round(time.Millisecond), pct(d, 1).Round(time.Millisecond), codes[n])
	}
}

func (s *stats) printInterval() {
	s.mu.Lock()
	defer s.mu.Unlock()
	dump(s.ilat, s.icodes)
	s.ilat = map[string][]time.Duration{}
	s.icodes = map[string]map[int]int{}
}

// total is every request made, failed ones included.
func (s *stats) total() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := 0
	for _, codes := range s.codes {
		for _, c := range codes {
			n += c
		}
	}
	return n
}

func (s *stats) print() {
	s.mu.Lock()
	defer s.mu.Unlock()
	dump(s.lat, s.codes)
}

func trunc(s string, n int) string {
	s = strings.ReplaceAll(s, "\n", " ")
	if len(s) > n {
		return s[:n] + "…"
	}
	return s
}
