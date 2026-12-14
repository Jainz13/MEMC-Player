package main

import (
	_ "embed"
	"encoding/json"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

//go:embed web/index.html
var indexHTML []byte

var version = "dev"

type server struct {
	lib     *Library
	scanner *Scanner
	tr      *Transmission
	started time.Time
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]string{"error": msg})
}

func (s *server) routes() http.Handler {
	mux := http.NewServeMux()
	page := func(b []byte) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.Header().Set("Cache-Control", "no-cache")
			w.Write(b)
		}
	}
	mux.HandleFunc("GET /{$}", page(indexHTML))
	mux.HandleFunc("GET /settings", page(indexHTML)) // the page opens its Settings screen
	mux.HandleFunc("GET /api/info", s.info)
	mux.HandleFunc("GET /api/library", s.library)
	mux.HandleFunc("POST /api/progress", s.progress)
	mux.HandleFunc("POST /api/rescan", func(w http.ResponseWriter, r *http.Request) {
		s.scanner.request()
		writeJSON(w, 200, map[string]bool{"ok": true})
	})
	mux.HandleFunc("POST /api/rematch", func(w http.ResponseWriter, r *http.Request) {
		rematchAll(s.lib)
		s.scanner.request()
		writeJSON(w, 200, map[string]bool{"ok": true})
	})
	mux.HandleFunc("GET /api/config", s.getConfig)
	mux.HandleFunc("POST /api/config", s.setConfig)
	mux.HandleFunc("GET /api/torrents", s.torrents)
	mux.HandleFunc("POST /api/torrents", s.addTorrent)
	mux.HandleFunc("POST /api/torrents/{id}/{action}", s.torrentAction)
	mux.HandleFunc("GET /v/{id}/{name}", s.stream)
	mux.HandleFunc("HEAD /v/{id}/{name}", s.stream)
	mux.HandleFunc("GET /art/{size}/{name}", s.art)
	mux.HandleFunc("GET /m3u/{id}/{name}", s.playlist)
	mux.HandleFunc("GET /api/explore", s.exploreList)
	mux.HandleFunc("GET /api/explore/search", s.exploreSearch)
	mux.HandleFunc("GET /api/sources", s.sources)
	mux.HandleFunc("GET /api/providers", s.providerList)
	return mux
}

func (s *server) info(w http.ResponseWriter, r *http.Request) {
	items, movies, shows, rev := s.lib.counts()
	c := getConfig()
	writeJSON(w, 200, map[string]any{
		"app":          "memc-server",
		"name":         c.Name,
		"version":      version,
		"rev":          rev,
		"items":        items,
		"movies":       movies,
		"shows":        shows,
		"scanning":     s.scanner.running.Load(),
		"status":       s.scanner.status.Load(),
		"lastScan":     s.scanner.lastScan.Load(),
		"error":        s.scanner.err(),
		"tmdb":         c.TmdbKey != "",
		"transmission": c.Transmission.URL != "",
		"folders":      s.scanner.roots(),
		"uptimeSec":    int64(time.Since(s.started).Seconds()),
	})
}

func (s *server) library(w http.ResponseWriter, r *http.Request) {
	since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
	d := s.lib.since(since)
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	if strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		gzipJSON(w, d)
		return
	}
	json.NewEncoder(w).Encode(d)
}

func (s *server) progress(w http.ResponseWriter, r *http.Request) {
	var p struct {
		ID         string `json:"id"`
		PositionMs int64  `json:"positionMs"`
		DurationMs int64  `json:"durationMs"`
		Watched    bool   `json:"watched"`
		PlayedAt   int64  `json:"playedAt"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&p); err != nil {
		fail(w, 400, "bad request")
		return
	}
	if !s.lib.setProgress(p.ID, p.PositionMs, p.DurationMs, p.Watched, p.PlayedAt) {
		fail(w, 404, "no such video")
		return
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}

// stream sends a video file, with seeking (HTTP ranges). The name in the address is only for
// players that look at the extension.
func (s *server) stream(w http.ResponseWriter, r *http.Request) {
	it := s.lib.item(r.PathValue("id"))
	if it == nil {
		http.NotFound(w, r)
		return
	}
	f, err := os.Open(it.Path)
	if err != nil {
		http.Error(w, "file not available", 404)
		s.scanner.request()
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	w.Header().Set("Content-Type", mimeOf(it.File))
	w.Header().Set("Accept-Ranges", "bytes")
	http.ServeContent(w, r, it.File, st.ModTime(), f)
}

// playlist gives a one-line .m3u for a video, so a computer opens it in its own video player
// (VLC, MPC-HC, PotPlayer, IINA…) instead of the browser.
func (s *server) playlist(w http.ResponseWriter, r *http.Request) {
	it := s.lib.item(r.PathValue("id"))
	if it == nil {
		http.NotFound(w, r)
		return
	}
	scheme := "http"
	if r.TLS != nil || r.Header.Get("X-Forwarded-Proto") == "https" {
		scheme = "https"
	}
	u := scheme + "://" + r.Host + "/v/" + it.ID + "/" + url.PathEscape(it.File)
	title := strings.NewReplacer("\n", " ", "\r", " ").Replace(r.URL.Query().Get("title"))
	if title == "" {
		title = it.File
	}
	name := strings.TrimSuffix(it.File, filepath.Ext(it.File)) + ".m3u"
	w.Header().Set("Content-Type", "audio/x-mpegurl")
	w.Header().Set("Content-Disposition", `attachment; filename="`+strings.ReplaceAll(name, `"`, "")+`"`)
	w.Write([]byte("#EXTM3U\n#EXTINF:-1," + title + "\n" + u + "\n"))
}

func mimeOf(name string) string {
	switch extOf(name) {
	case "mkv", "mk3d":
		return "video/x-matroska"
	case "webm":
		return "video/webm"
	case "mp4", "m4v":
		return "video/mp4"
	case "mov":
		return "video/quicktime"
	case "ts", "m2ts", "mts":
		return "video/mp2t"
	case "avi":
		return "video/x-msvideo"
	}
	return "application/octet-stream"
}

func (s *server) art(w http.ResponseWriter, r *http.Request) {
	p, err := fetchArt(r.PathValue("size"), r.PathValue("name"))
	if err != nil {
		http.Error(w, err.Error(), 404)
		return
	}
	w.Header().Set("Cache-Control", "public, max-age=2592000, immutable")
	http.ServeFile(w, r, p)
}

func (s *server) getConfig(w http.ResponseWriter, r *http.Request) {
	c := getConfig()
	// Secrets are never sent back, only whether they are set.
	out := map[string]any{
		"name": c.Name, "port": c.Port, "media": c.Media, "dataDir": c.DataDir, "language": c.Language,
		"scanMinutes": c.ScanMin, "tmdbKeySet": c.TmdbKey != "", "version": version,
		"transmission": map[string]any{
			"url": c.Transmission.URL, "user": c.Transmission.User, "passSet": c.Transmission.Pass != "",
			"downloadDir": c.Transmission.DownloadDir,
		},
	}
	writeJSON(w, 200, out)
}

func (s *server) setConfig(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name         *string   `json:"name"`
		Media        *[]string `json:"media"`
		DataDir      *string   `json:"dataDir"`
		Language     *string   `json:"language"`
		ScanMin      *int      `json:"scanMinutes"`
		Sources      *[]string `json:"sources"`
		TmdbKey      *string   `json:"tmdbKey"`
		Transmission *struct {
			URL         *string `json:"url"`
			User        *string `json:"user"`
			Pass        *string `json:"pass"`
			DownloadDir *string `json:"downloadDir"`
		} `json:"transmission"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&in); err != nil {
		fail(w, 400, "bad request")
		return
	}
	c := getConfig()
	old := c
	set := func(dst *string, v *string) {
		if v != nil {
			*dst = strings.TrimSpace(*v)
		}
	}
	set(&c.Name, in.Name)
	set(&c.DataDir, in.DataDir)
	set(&c.Language, in.Language)
	if in.TmdbKey != nil && strings.TrimSpace(*in.TmdbKey) != "" {
		c.TmdbKey = strings.TrimSpace(*in.TmdbKey)
	}
	if in.Media != nil {
		c.Media = *in.Media
	}
	if in.ScanMin != nil {
		c.ScanMin = *in.ScanMin
	}
	if in.Sources != nil {
		c.Sources = append([]string{}, *in.Sources...)
		if len(c.Sources) == 0 {
			c.Sources = []string{"none"} // all switched off, not "back to the defaults"
		}
	}
	if t := in.Transmission; t != nil {
		set(&c.Transmission.URL, t.URL)
		set(&c.Transmission.User, t.User)
		set(&c.Transmission.DownloadDir, t.DownloadDir)
		if t.Pass != nil && *t.Pass != "" {
			c.Transmission.Pass = *t.Pass
		}
	}
	for _, m := range c.Media {
		if st, err := os.Stat(strings.TrimSpace(m)); err != nil || !st.IsDir() {
			fail(w, 400, "Folder not found: "+m)
			return
		}
	}
	if err := saveConfig(c); err != nil {
		fail(w, 500, err.Error())
		return
	}
	if old.Language != c.Language || (old.TmdbKey == "" && c.TmdbKey != "") {
		if old.Language != c.Language {
			rematchAll(s.lib)
		}
	}
	s.scanner.request()
	writeJSON(w, 200, map[string]any{"ok": true, "restartNeeded": old.DataDir != getConfig().DataDir})
}

func (s *server) torrents(w http.ResponseWriter, r *http.Request) {
	list, err := s.tr.list()
	if err != nil {
		writeJSON(w, 200, map[string]any{"torrents": []Torrent{}, "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"torrents": list})
}

func (s *server) addTorrent(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Link string `json:"link"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&in); err != nil || strings.TrimSpace(in.Link) == "" {
		fail(w, 400, "No link")
		return
	}
	link := strings.TrimSpace(in.Link)
	if !strings.HasPrefix(link, "magnet:") && !strings.HasPrefix(link, "http://") && !strings.HasPrefix(link, "https://") {
		fail(w, 400, "Only magnet links and .torrent addresses can be added")
		return
	}
	name, err := s.tr.add(link)
	if err != nil {
		fail(w, 502, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true, "name": name})
}

func (s *server) torrentAction(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		fail(w, 400, "bad id")
		return
	}
	if err := s.tr.action(id, r.PathValue("action")); err != nil {
		fail(w, 502, err.Error())
		return
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}
