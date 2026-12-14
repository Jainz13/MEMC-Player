package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Explore: what is trending on TMDB, and for a title, the sources (torrents) found for it, with
// quality and size, the same way MEMC Player's Explore screen does it. The providers and how each
// is asked follow the app's TorrentSearch.kt (taken from the open-source TorrentSearch app).

type exploreTitle struct {
	ID       int64   `json:"id"`
	TV       bool    `json:"tv"`
	Title    string  `json:"title"`
	Year     int     `json:"year,omitempty"`
	Overview string  `json:"overview,omitempty"`
	Poster   string  `json:"poster,omitempty"`
	Backdrop string  `json:"backdrop,omitempty"`
	Rating   float64 `json:"rating"`
}

type tmdbListHit struct {
	ID       int64   `json:"id"`
	Media    string  `json:"media_type"`
	Title    string  `json:"title"`
	Name     string  `json:"name"`
	Rel      string  `json:"release_date"`
	Air      string  `json:"first_air_date"`
	Overview string  `json:"overview"`
	Poster   string  `json:"poster_path"`
	Backdrop string  `json:"backdrop_path"`
	Vote     float64 `json:"vote_average"`
}

func (h tmdbListHit) toTitle(tv bool) exploreTitle {
	t := exploreTitle{ID: h.ID, TV: tv, Title: h.Title, Overview: h.Overview, Poster: h.Poster, Backdrop: h.Backdrop, Rating: h.Vote}
	d := h.Rel
	if tv {
		t.Title, d = h.Name, h.Air
	}
	if len(d) >= 4 {
		t.Year, _ = strconv.Atoi(d[:4])
	}
	return t
}

type exploreCache struct {
	mu   sync.Mutex
	data map[string]cachedList
}

type cachedList struct {
	at    time.Time
	items []exploreTitle
}

var explore = &exploreCache{data: map[string]cachedList{}}

// list returns a TMDB list (trending, popular, top rated, now playing…), kept for half an hour.
func (e *exploreCache) list(kind, list string, page int) ([]exploreTitle, error) {
	tv := kind == "tv"
	var path string
	switch list {
	case "trending":
		path = "/trending/" + kind + "/week"
	case "popular", "top_rated":
		path = "/" + kind + "/" + list
	case "now_playing", "upcoming":
		if tv {
			return nil, errors.New("not for shows")
		}
		path = "/movie/" + list
	case "on_the_air", "airing_today":
		if !tv {
			return nil, errors.New("not for movies")
		}
		path = "/tv/" + list
	default:
		return nil, errors.New("unknown list")
	}
	key := fmt.Sprintf("%s|%d|%s", path, page, getConfig().Language)
	e.mu.Lock()
	if c, ok := e.data[key]; ok && time.Since(c.at) < 30*time.Minute {
		e.mu.Unlock()
		return c.items, nil
	}
	e.mu.Unlock()
	var out struct {
		Results []tmdbListHit `json:"results"`
	}
	if err := tmdbGet(path, url.Values{"page": {strconv.Itoa(page)}}, &out); err != nil {
		return nil, err
	}
	items := make([]exploreTitle, 0, len(out.Results))
	for _, h := range out.Results {
		items = append(items, h.toTitle(tv))
	}
	e.mu.Lock()
	if len(e.data) > 40 { // keep it small on a router
		e.data = map[string]cachedList{}
	}
	e.data[key] = cachedList{time.Now(), items}
	e.mu.Unlock()
	return items, nil
}

func tmdbSearchAll(q string) ([]exploreTitle, error) {
	var out struct {
		Results []tmdbListHit `json:"results"`
	}
	if err := tmdbGet("/search/multi", url.Values{"query": {q}, "include_adult": {"false"}}, &out); err != nil {
		return nil, err
	}
	items := []exploreTitle{}
	for _, h := range out.Results {
		if h.Media == "movie" || h.Media == "tv" {
			items = append(items, h.toTitle(h.Media == "tv"))
		}
	}
	return items, nil
}

// ---- Sources ----------------------------------------------------------------------------------

type source struct {
	Title    string `json:"title"`
	Link     string `json:"link"` // magnet link
	Size     int64  `json:"size"`
	Seeders  int    `json:"seeders"`
	Provider string `json:"provider"`
	Quality  string `json:"quality"`
}

type provider struct {
	ID, Name string
	On       bool // on by default
	Movies   bool
	TV       bool
	search   func(q string, tv bool) ([]source, error)
}

var trackers = []string{
	"udp://tracker.opentrackr.org:1337/announce",
	"udp://open.demonii.com:1337/announce",
	"udp://open.stealth.si:80/announce",
	"udp://exodus.desync.com:6969/announce",
	"udp://tracker.torrent.eu.org:451/announce",
	"udp://explodie.org:6969/announce",
	"udp://tracker.qu.ax:6969/announce",
	"udp://tracker.dler.org:6969/announce",
	"udp://opentracker.io:6969/announce",
	"udp://open.tracker.cl:1337/announce",
}

func magnetOf(hash, name string) string {
	var b strings.Builder
	b.WriteString("magnet:?xt=urn:btih:" + strings.ToLower(strings.TrimSpace(hash)) + "&dn=" + url.QueryEscape(name))
	for _, t := range trackers {
		b.WriteString("&tr=" + url.QueryEscape(t))
	}
	return b.String()
}

var (
	reHash    = regexp.MustCompile(`(?i)xt=urn:btih:([a-z0-9]+)`)
	re4K      = regexp.MustCompile(`(?i)2160p|\b4k\b|\buhd\b`)
	srcClient = &http.Client{Timeout: 20 * time.Second}
)

func qualityOf(name string) string {
	n := strings.ToLower(name)
	switch {
	case re4K.MatchString(n):
		return "4K"
	case strings.Contains(n, "1080"):
		return "1080p"
	case strings.Contains(n, "720"):
		return "720p"
	}
	return "Other"
}

func srcGet(u string, out any) error {
	req, _ := http.NewRequest("GET", u, nil)
	req.Header.Set("User-Agent", "MEMC-Player")
	req.Header.Set("Accept", "application/json, */*")
	return srcDo(req, out)
}

func srcDo(req *http.Request, out any) error {
	resp, err := srcClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("error %d", resp.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(resp.Body, 8<<20)).Decode(out)
}

// num reads a JSON number that some sites send as a string.
type num float64

func (n *num) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	f, _ := strconv.ParseFloat(s, 64)
	*n = num(f)
	return nil
}

var providers = []provider{
	{ID: "knaben", Name: "Knaben", On: true, Movies: true, TV: true, search: func(q string, tv bool) ([]source, error) {
		cat := 3000000
		if tv {
			cat = 2000000
		}
		body, _ := json.Marshal(map[string]any{"query": q, "size": 100, "order_by": "seeders", "order_direction": "desc",
			"hide_unsafe": true, "hide_xxx": true, "categories": []int{cat}})
		req, _ := http.NewRequest("POST", "https://api.knaben.org/v1", bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("User-Agent", "MEMC-Player")
		var out struct {
			Hits []struct {
				Title   string `json:"title"`
				Magnet  string `json:"magnetUrl"`
				Hash    string `json:"hash"`
				Bytes   num    `json:"bytes"`
				Seeders num    `json:"seeders"`
			} `json:"hits"`
		}
		if err := srcDo(req, &out); err != nil {
			return nil, err
		}
		var l []source
		for _, h := range out.Hits {
			link := h.Magnet
			if !strings.HasPrefix(link, "magnet:") {
				if len(h.Hash) != 40 {
					continue
				}
				link = magnetOf(h.Hash, h.Title)
			}
			l = append(l, source{Title: h.Title, Link: link, Size: int64(h.Bytes), Seeders: int(h.Seeders), Provider: "Knaben"})
		}
		return l, nil
	}},
	{ID: "yts", Name: "YTS", On: true, Movies: true, search: func(q string, _ bool) ([]source, error) {
		var out struct {
			Data struct {
				Movies []struct {
					Title    string `json:"title_long"`
					Torrents []struct {
						Hash    string `json:"hash"`
						Quality string `json:"quality"`
						Type    string `json:"type"`
						Codec   string `json:"video_codec"`
						Size    num    `json:"size_bytes"`
						Seeds   num    `json:"seeds"`
					} `json:"torrents"`
				} `json:"movies"`
			} `json:"data"`
		}
		if err := srcGet("https://movies-api.accel.li/api/v2/list_movies.json?limit=50&query_term="+url.QueryEscape(q), &out); err != nil {
			return nil, err
		}
		var l []source
		for _, m := range out.Data.Movies {
			for _, t := range m.Torrents {
				if len(t.Hash) != 40 {
					continue
				}
				parts := []string{m.Title}
				for _, p := range []string{t.Quality, t.Type, t.Codec} {
					if p != "" {
						parts = append(parts, p)
					}
				}
				name := strings.Join(parts, " · ")
				l = append(l, source{Title: name, Link: magnetOf(t.Hash, name), Size: int64(t.Size), Seeders: int(t.Seeds), Provider: "YTS"})
			}
		}
		return l, nil
	}},
	{ID: "torrentscsv", Name: "Torrents-CSV", On: true, Movies: true, TV: true, search: func(q string, _ bool) ([]source, error) {
		var out struct {
			Torrents []struct {
				Name    string `json:"name"`
				Hash    string `json:"infohash"`
				Size    num    `json:"size_bytes"`
				Seeders num    `json:"seeders"`
			} `json:"torrents"`
		}
		if err := srcGet("https://torrents-csv.com/service/search?q="+url.QueryEscape(q), &out); err != nil {
			return nil, err
		}
		var l []source
		for _, t := range out.Torrents {
			if len(t.Hash) != 40 || t.Name == "" {
				continue
			}
			l = append(l, source{Title: t.Name, Link: magnetOf(t.Hash, t.Name), Size: int64(t.Size), Seeders: int(t.Seeders), Provider: "Torrents-CSV"})
		}
		return l, nil
	}},
	{ID: "tpb", Name: "The Pirate Bay", On: false, Movies: true, TV: true, search: func(q string, tv bool) ([]source, error) {
		cat := "201,207"
		if tv {
			cat = "205,208"
		}
		var out []struct {
			Name    string `json:"name"`
			Hash    string `json:"info_hash"`
			Size    num    `json:"size"`
			Seeders num    `json:"seeders"`
		}
		if err := srcGet("https://apibay.org/q.php?cat="+cat+"&q="+url.QueryEscape(q), &out); err != nil {
			return nil, err
		}
		var l []source
		for _, t := range out {
			if len(t.Hash) != 40 || t.Name == "" || t.Name == "No results returned" {
				continue
			}
			l = append(l, source{Title: t.Name, Link: magnetOf(t.Hash, t.Name), Size: int64(t.Size), Seeders: int(t.Seeders), Provider: "The Pirate Bay"})
		}
		return l, nil
	}},
}

func providersOn() map[string]bool {
	c := getConfig()
	on := map[string]bool{}
	if c.Sources == nil {
		for _, p := range providers {
			on[p.ID] = p.On
		}
		return on
	}
	for _, id := range c.Sources {
		on[id] = true
	}
	return on
}

// searchSources asks every switched-on provider at the same time; one failing doesn't stop the others.
func searchSources(q string, tv bool) ([]source, []string) {
	on := providersOn()
	type answer struct {
		name string
		l    []source
		err  error
	}
	ch := make(chan answer)
	n := 0
	for _, p := range providers {
		if !on[p.ID] || (tv && !p.TV) || (!tv && !p.Movies) {
			continue
		}
		n++
		go func(p provider) {
			l, err := p.search(q, tv)
			ch <- answer{p.Name, l, err}
		}(p)
	}
	var all []source
	var failed []string
	for i := 0; i < n; i++ {
		a := <-ch
		if a.err != nil {
			failed = append(failed, a.name)
			continue
		}
		all = append(all, a.l...)
	}
	sort.SliceStable(all, func(i, j int) bool { return all[i].Seeders > all[j].Seeders })
	seen := map[string]bool{}
	out := make([]source, 0, len(all))
	for _, s := range all {
		key := s.Link
		if m := reHash.FindStringSubmatch(s.Link); m != nil {
			key = strings.ToLower(m[1])
		}
		if seen[key] {
			continue
		}
		seen[key] = true
		s.Quality = qualityOf(s.Title)
		out = append(out, s)
		if len(out) >= 150 {
			break
		}
	}
	return out, failed
}

// ---- Handlers ---------------------------------------------------------------------------------

func (s *server) exploreList(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	kind := q.Get("kind")
	if kind != "tv" {
		kind = "movie"
	}
	list := q.Get("list")
	if list == "" {
		list = "trending"
	}
	page, _ := strconv.Atoi(q.Get("page"))
	if page < 1 || page > 20 {
		page = 1
	}
	items, err := explore.list(kind, list, page)
	if err != nil {
		writeJSON(w, 200, map[string]any{"items": []exploreTitle{}, "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"items": items})
}

func (s *server) exploreSearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		writeJSON(w, 200, map[string]any{"items": []exploreTitle{}})
		return
	}
	items, err := tmdbSearchAll(q)
	if err != nil {
		writeJSON(w, 200, map[string]any{"items": []exploreTitle{}, "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"items": items})
}

func (s *server) sources(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		fail(w, 400, "No title")
		return
	}
	list, failed := searchSources(q, r.URL.Query().Get("kind") == "tv")
	writeJSON(w, 200, map[string]any{"sources": list, "failed": failed})
}

func (s *server) providerList(w http.ResponseWriter, r *http.Request) {
	on := providersOn()
	out := []map[string]any{}
	for _, p := range providers {
		out = append(out, map[string]any{"id": p.ID, "name": p.Name, "on": on[p.ID]})
	}
	writeJSON(w, 200, map[string]any{"providers": out})
}
