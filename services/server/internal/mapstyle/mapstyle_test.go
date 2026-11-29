package mapstyle

import (
	"bytes"
	"encoding/json"
	"errors"
	"slices"
	"strings"
	"testing"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
)

// The style is generated from apps/web/src/map/style.ts, so these tests deliberately assert
// the contract this package is responsible for — that every flavor is embedded, parses, and
// has its origin substituted — not the style's content, which is style.ts's to define and
// `npm run verify:style` to police.

func TestFlavorsMatchWebClient(t *testing.T) {
	// Mirrors FLAVORS in apps/web/src/map/style.ts. If that list changes, the generator
	// writes a new file and this fails, which is the intended way to notice.
	want := []string{"black", "dark", "grayscale", "light", "white"}
	got := Flavors()
	if len(got) != len(want) {
		t.Fatalf("Flavors() = %v, want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Errorf("Flavors()[%d] = %q, want %q", i, got[i], want[i])
		}
	}
}

func TestDocumentSubstitutesOrigin(t *testing.T) {
	const origin = "https://cdn.example.com"
	for _, flavor := range Flavors() {
		doc, err := Document(flavor, "en", origin, Satellite{})
		if err != nil {
			t.Fatalf("Document(%q): %v", flavor, err)
		}
		if strings.Contains(string(doc), originPlaceholder) {
			t.Errorf("%s: placeholder survived substitution", flavor)
		}

		var style struct {
			Version int    `json:"version"`
			Glyphs  string `json:"glyphs"`
			Sprite  string `json:"sprite"`
			Sources map[string]struct {
				URL         string `json:"url"`
				Attribution string `json:"attribution"`
			} `json:"sources"`
			Layers []json.RawMessage `json:"layers"`
		}
		if err := json.Unmarshal(doc, &style); err != nil {
			t.Fatalf("%s: not valid JSON: %v", flavor, err)
		}
		if style.Version != 8 {
			t.Errorf("%s: version = %d, want 8", flavor, style.Version)
		}
		if len(style.Layers) == 0 {
			t.Errorf("%s: no layers", flavor)
		}
		if !strings.HasPrefix(style.Glyphs, origin) {
			t.Errorf("%s: glyphs = %q, want prefix %q", flavor, style.Glyphs, origin)
		}
		if !strings.HasSuffix(style.Sprite, "/"+flavor) {
			t.Errorf("%s: sprite = %q, want it to name its own flavor", flavor, style.Sprite)
		}
		src, ok := style.Sources["protomaps"]
		if !ok {
			t.Fatalf("%s: missing the protomaps source", flavor)
		}
		if !strings.Contains(src.URL, origin) {
			t.Errorf("%s: source url = %q, want it to carry the origin", flavor, src.URL)
		}
		// ODbL "Produced Work" credit is mandatory, not decoration (style.ts's ATTRIBUTION)
		// — a client rendering this document must be able to show OSM credit.
		if !strings.Contains(src.Attribution, "OpenStreetMap") {
			t.Errorf("%s: attribution missing OSM credit: %q", flavor, src.Attribution)
		}
	}
}

func TestDocumentTrimsTrailingSlash(t *testing.T) {
	with, err := Document("light", "en", "https://cdn.example.com/", Satellite{})
	if err != nil {
		t.Fatal(err)
	}
	without, err := Document("light", "en", "https://cdn.example.com", Satellite{})
	if err != nil {
		t.Fatal(err)
	}
	// A trailing slash would otherwise produce "https://cdn.example.com//basemap/...".
	if string(with) != string(without) {
		t.Error("a trailing slash on origin changed the document")
	}
}

func TestDocumentUnknownFlavor(t *testing.T) {
	if _, err := Document("neon", "en", "https://example.com", Satellite{}); !errors.Is(err, ErrUnknownFlavor) {
		t.Errorf("err = %v, want ErrUnknownFlavor so the handler can answer 404", err)
	}
}

func TestLanguagesMatchCatalogs(t *testing.T) {
	// The generator writes one set per catalog in apps/web/src/i18n, which has the same
	// languages as the server's. A language added to one and not the other fails here.
	want := slices.Sorted(slices.Values(i18n.Supported))
	if got := Languages(); !slices.Equal(got, want) {
		t.Fatalf("Languages() = %v, want %v", got, want)
	}
}

func TestDocumentLabelsInLanguage(t *testing.T) {
	for _, lang := range Languages() {
		for _, flavor := range Flavors() {
			doc, err := Document(flavor, lang, "https://cdn.example.com", Satellite{})
			if err != nil {
				t.Fatalf("Document(%q, %q): %v", flavor, lang, err)
			}
			if !strings.Contains(string(doc), `"name:`+lang+`"`) {
				t.Errorf("%s/%s: labels don't read name:%s", lang, flavor, lang)
			}
		}
	}
}

func TestDocumentUnknownLanguage(t *testing.T) {
	if _, err := Document("light", "xx", "https://example.com", Satellite{}); !errors.Is(err, ErrUnknownLanguage) {
		t.Fatalf("err = %v, want ErrUnknownLanguage", err)
	}
}

func TestETagVariesWithOrigin(t *testing.T) {
	a, _ := Document("light", "en", "https://a.example.com", Satellite{})
	b, _ := Document("light", "en", "https://b.example.com", Satellite{})
	if ETag(a) == ETag(b) {
		t.Error("same ETag for different origins — a client would cache the wrong asset URLs")
	}
	if again, _ := Document("light", "en", "https://a.example.com", Satellite{}); ETag(a) != ETag(again) {
		t.Error("ETag is not stable for identical input")
	}
}

// satelliteStyle decodes just what the satellite tests look at.
type satelliteStyle struct {
	Sources  map[string]map[string]any `json:"sources"`
	Metadata *struct {
		Hides       []string `json:"holdmytrack:satellite-hides"`
		Dims        []string `json:"holdmytrack:satellite-dims"`
		RoadOpacity float64  `json:"holdmytrack:satellite-road-opacity"`
		StyleBuild  string   `json:"holdmytrack:style-build"`
	} `json:"metadata"`
	Layers []struct {
		ID     string         `json:"id"`
		Type   string         `json:"type"`
		Layout map[string]any `json:"layout"`
	} `json:"layers"`
}

func decodeSatellite(t *testing.T, doc []byte) satelliteStyle {
	t.Helper()
	var s satelliteStyle
	if err := json.Unmarshal(doc, &s); err != nil {
		t.Fatalf("not valid JSON: %v", err)
	}
	return s
}

// The satellite imagery source is generated with placeholders in place of a real tile URL and
// credit (docs/SPEC.md FR-4.10), which withSatellite replaces structurally. Must match
// SATELLITE_PLACEHOLDER in apps/web/scripts/build-style.mjs.
const (
	satelliteTilesPlaceholder       = "__HOLDMYTRACK_SATELLITE_TILES__"
	satelliteAttributionPlaceholder = "__HOLDMYTRACK_SATELLITE_ATTRIBUTION__"
)

func TestDocumentFillsSatellite(t *testing.T) {
	sat := Satellite{
		Tiles:       `https://tiles.example.com/sat/{z}/{x}/{y}.jpg?key=k&"quoted"`,
		TileSize:    512,
		MaxZoom:     18,
		Attribution: `<a href="https://example.com">© Imagery "Co"</a>`,
	}
	for _, flavor := range Flavors() {
		doc, err := Document(flavor, "en", "https://cdn.example.com", sat)
		if err != nil {
			t.Fatalf("Document(%q): %v", flavor, err)
		}
		for _, placeholder := range []string{satelliteTilesPlaceholder, satelliteAttributionPlaceholder, originPlaceholder} {
			if strings.Contains(string(doc), placeholder) {
				t.Errorf("%s: %s survived", flavor, placeholder)
			}
		}
		s := decodeSatellite(t, doc)
		src := s.Sources["satellite"]
		// Arbitrary text in the URL and credit comes back intact: the source is encoded, not
		// spliced in as a string.
		if tiles, _ := src["tiles"].([]any); len(tiles) != 1 || tiles[0] != sat.Tiles {
			t.Errorf("%s: tiles = %v, want [%q]", flavor, src["tiles"], sat.Tiles)
		}
		if src["type"] != "raster" || src["tileSize"] != float64(512) || src["maxzoom"] != float64(18) {
			t.Errorf("%s: source = %v", flavor, src)
		}
		if src["attribution"] != sat.Attribution {
			t.Errorf("%s: attribution = %v, want %q", flavor, src["attribution"], sat.Attribution)
		}
		// Hidden by default, right above the background; the metadata names what it hides.
		if len(s.Layers) < 2 || s.Layers[0].Type != "background" || s.Layers[1].ID != "satellite" {
			t.Fatalf("%s: satellite is not the layer right above the background", flavor)
		}
		if s.Layers[1].Layout["visibility"] != "none" {
			t.Errorf("%s: satellite starts %v, want hidden", flavor, s.Layers[1].Layout["visibility"])
		}
		if s.Metadata == nil {
			t.Fatalf("%s: no metadata", flavor)
		}
		if m := s.Metadata; !slices.Contains(m.Hides, "background") || !slices.Contains(m.Hides, "water") {
			t.Errorf("%s: satellite-hides = %v, want the background and fills", flavor, m.Hides)
		}
		if m := s.Metadata; !slices.Contains(m.Dims, "roads_major") || slices.Contains(m.Dims, "roads_rail") {
			t.Errorf("%s: satellite-dims = %v, want the roads but not rail", flavor, m.Dims)
		}
		if s.Metadata.RoadOpacity != 0.4 {
			t.Errorf("%s: satellite-road-opacity = %v, want 0.4", flavor, s.Metadata.RoadOpacity)
		}
		if _, ok := s.Sources["protomaps"]; !ok {
			t.Errorf("%s: lost the basemap source", flavor)
		}
	}
}

func TestDocumentStripsSatelliteUnconfigured(t *testing.T) {
	for _, flavor := range Flavors() {
		doc, err := Document(flavor, "en", "https://cdn.example.com", Satellite{})
		if err != nil {
			t.Fatalf("Document(%q): %v", flavor, err)
		}
		if strings.Contains(string(doc), "__HOLDMYTRACK_SATELLITE") {
			t.Errorf("%s: a satellite placeholder survived", flavor)
		}
		s := decodeSatellite(t, doc)
		if _, ok := s.Sources["satellite"]; ok {
			t.Errorf("%s: satellite source served with no imagery configured", flavor)
		}
		if m := s.Metadata; m == nil || m.Hides != nil || m.Dims != nil || m.RoadOpacity != 0 {
			t.Errorf("%s: metadata = %v, want the satellite keys gone", flavor, s.Metadata)
		} else if m.StyleBuild != StyleBuild() {
			t.Errorf("%s: the style build went with the satellite keys", flavor)
		}
		for _, l := range s.Layers {
			if l.ID == "satellite" {
				t.Errorf("%s: satellite layer served with no imagery configured", flavor)
			}
		}
		// Only the imagery goes: every other layer is still there.
		with, _ := Document(flavor, "en", "https://cdn.example.com", Satellite{Tiles: "https://t/{z}/{x}/{y}", TileSize: 256, MaxZoom: 19})
		if got, want := len(s.Layers), len(decodeSatellite(t, with).Layers)-1; got != want {
			t.Errorf("%s: %d layers without imagery, want %d", flavor, got, want)
		}
	}
}

func TestETagVariesWithSatellite(t *testing.T) {
	a, _ := Document("light", "en", "https://a.example.com", Satellite{})
	b, _ := Document("light", "en", "https://a.example.com", Satellite{Tiles: "https://t/{z}/{x}/{y}", TileSize: 512, MaxZoom: 18})
	if ETag(a) == ETag(b) {
		t.Error("same ETag with and without imagery — a client would keep a style missing the switch")
	}
}

func TestLayersFillTheTileVersion(t *testing.T) {
	us := Words{Region: "state", County: "county"}
	for _, flavor := range Flavors() {
		doc, err := Layers(flavor, "abcd1234.9", "en", us)
		if err != nil {
			t.Fatalf("Layers(%q): %v", flavor, err)
		}
		if strings.Contains(string(doc), tileVersionPlaceholder) {
			t.Errorf("%s: the tile version placeholder survived", flavor)
		}
		var head struct {
			StyleBuild  string `json:"styleBuild"`
			Flavor      string `json:"flavor"`
			TileVersion string `json:"tileVersion"`
			Levels      []struct {
				Level string `json:"level"`
				Word  string `json:"word"`
			} `json:"levels"`
		}
		if err := json.Unmarshal(doc, &head); err != nil {
			t.Fatalf("%s: not valid JSON: %v", flavor, err)
		}
		if head.StyleBuild != StyleBuild() || head.Flavor != flavor || head.TileVersion != "abcd1234.9" {
			t.Errorf("%s: head = %+v", flavor, head)
		}
		words := map[string]string{}
		for _, l := range head.Levels {
			words[l.Level] = l.Word
		}
		if words["region"] != "state" || words["county"] != "county" || words["city"] != "" {
			t.Errorf("%s: level words %v", flavor, words)
		}
	}
	// A word that isn't a plain local_type would need escaping in JSON: it's left out.
	doc, _ := Layers("light", "x", "en", Words{Region: `st"ate`})
	if !json.Valid(doc) || strings.Contains(string(doc), `st\"ate`) || strings.Contains(string(doc), "__HOLDMYTRACK_REGION_WORD__") {
		t.Error("an odd word reached the document")
	}
	if _, err := Layers("neon", "x", "en", us); !errors.Is(err, ErrUnknownFlavor) {
		t.Errorf("err = %v, want ErrUnknownFlavor", err)
	}
	etag := func(flavor, version, lang string, w Words) string { return LayersETag(flavor, version, lang, w) }
	base := etag("light", "a.1", "en", us)
	if base == etag("light", "a.2", "en", us) || base == etag("dark", "a.1", "en", us) || base == etag("light", "a.1", "ru", us) || base == etag("light", "a.1", "en", Words{}) {
		t.Error("the layers ETag doesn't vary with the tile version, flavor, language and words")
	}
}

// Style answers as Document and ETag do, for each flavor, language and imagery, and builds each
// once.
func TestStyleMatchesDocument(t *testing.T) {
	sats := []Satellite{{}, {Tiles: "https://t/{z}/{x}/{y}", TileSize: 512, MaxZoom: 18}}
	for _, flavor := range Flavors() {
		for _, lang := range Languages() {
			for _, sat := range sats {
				want, err := Document(flavor, lang, "https://cdn.example.com", sat)
				if err != nil {
					t.Fatal(err)
				}
				doc, etag, err := Style(flavor, lang, "https://cdn.example.com", sat)
				if err != nil || !bytes.Equal(doc, want) || etag != ETag(want) {
					t.Errorf("Style(%q, %q, %+v) differs from Document", flavor, lang, sat)
				}
				again, _, _ := Style(flavor, lang, "https://cdn.example.com", sat)
				if &again[0] != &doc[0] {
					t.Errorf("Style(%q, %q, %+v) built the document again", flavor, lang, sat)
				}
			}
		}
	}
	if _, _, err := Style("neon", "en", "https://example.com", Satellite{}); !errors.Is(err, ErrUnknownFlavor) {
		t.Errorf("unknown flavor: %v, want ErrUnknownFlavor", err)
	}
}

// Languages lists the embedded label languages, sorted — one per catalog in
// apps/web/src/i18n, the same set as i18n.Supported.
func Languages() []string {
	load()
	out := make([]string, len(languages))
	copy(out, languages)
	return out
}
