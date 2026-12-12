package main

import (
	"compress/gzip"
	"encoding/json"
	"log"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// The library: every video file plus the TMDB details of the films and shows they belong to.
// Every change gets a new revision number, so a phone that last synced at revision N asks only
// for what changed since N (usually nothing, or a few files).

const (
	MatchPending  = 0
	MatchFound    = 1
	MatchNotFound = 2
)

type Item struct {
	ID         string     `json:"id"`
	Path       string     `json:"path"` // absolute path on the router
	Folder     string     `json:"folder"`
	File       string     `json:"file"`
	Size       int64      `json:"size"`
	Mod        int64      `json:"mod"`
	Added      int64      `json:"added"`
	Kind       int        `json:"kind"`
	Title      string     `json:"title"`
	Year       int        `json:"year,omitempty"`
	Season     int        `json:"season"`  // -1 = none
	Episode    int        `json:"episode"` // -1 = none
	Tech       string     `json:"tech"`
	NameTech   string     `json:"nameTech,omitempty"`
	DurationMs int64      `json:"durationMs,omitempty"`
	Media      *MediaInfo `json:"media,omitempty"`
	Probed     bool       `json:"probed,omitempty"`
	MovieID    int64      `json:"movieId,omitempty"`
	ShowID     int64      `json:"showId,omitempty"`
	Match      int        `json:"match"`
	PositionMs int64      `json:"positionMs,omitempty"`
	Watched    bool       `json:"watched,omitempty"`
	PlayedAt   int64      `json:"playedAt,omitempty"`
	Rev        int64      `json:"rev"`
}

type Movie struct {
	ID            int64   `json:"tmdbId"`
	Title         string  `json:"title"`
	OriginalTitle string  `json:"originalTitle,omitempty"`
	Year          int     `json:"year,omitempty"`
	Overview      string  `json:"overview,omitempty"`
	Tagline       string  `json:"tagline,omitempty"`
	PosterPath    string  `json:"posterPath,omitempty"`
	BackdropPath  string  `json:"backdropPath,omitempty"`
	Rating        float64 `json:"rating"`
	Runtime       int     `json:"runtime,omitempty"`
	Genres        string  `json:"genres"`
	ReleaseDate   string  `json:"releaseDate,omitempty"`
	Director      string  `json:"director,omitempty"`
	Cast          string  `json:"cast"` // one per line: name|character|profilePath (as the app stores it)
	Certification string  `json:"certification,omitempty"`
	FetchedAt     int64   `json:"fetchedAt"`
	Rev           int64   `json:"rev"`
}

type Season struct {
	Season     int    `json:"season"`
	Name       string `json:"name,omitempty"`
	Overview   string `json:"overview,omitempty"`
	PosterPath string `json:"posterPath,omitempty"`
}

type Episode struct {
	Season    int    `json:"season"`
	Episode   int    `json:"episode"`
	Name      string `json:"name,omitempty"`
	Overview  string `json:"overview,omitempty"`
	StillPath string `json:"stillPath,omitempty"`
	AirDate   string `json:"airDate,omitempty"`
	Runtime   int    `json:"runtime,omitempty"`
}

type Show struct {
	ID           int64     `json:"tmdbId"`
	Name         string    `json:"name"`
	Year         int       `json:"year,omitempty"`
	Overview     string    `json:"overview,omitempty"`
	PosterPath   string    `json:"posterPath,omitempty"`
	BackdropPath string    `json:"backdropPath,omitempty"`
	Rating       float64   `json:"rating"`
	Genres       string    `json:"genres"`
	Status       string    `json:"status,omitempty"`
	Network      string    `json:"network,omitempty"`
	Cast         string    `json:"cast"`
	FetchedAt    int64     `json:"fetchedAt"`
	Seasons      []Season  `json:"seasons"`
	Episodes     []Episode `json:"episodes"`
	Rev          int64     `json:"rev"`
}

type Library struct {
	mu      sync.RWMutex
	Rev     int64            `json:"rev"`
	Items   map[string]*Item `json:"items"`
	Movies  map[int64]*Movie `json:"movies"`
	Shows   map[int64]*Show  `json:"shows"`
	Deleted map[string]int64 `json:"deleted"` // removed item id -> revision
	// Revisions at or below this are not covered by Deleted any more: phones that old get a full list.
	Floor int64 `json:"floor"`

	dirty   bool
	path    string
	saveMu  sync.Mutex
	changed chan struct{}
}

func newLibrary(dataDir string) *Library {
	return &Library{
		Items:   map[string]*Item{},
		Movies:  map[int64]*Movie{},
		Shows:   map[int64]*Show{},
		Deleted: map[string]int64{},
		path:    filepath.Join(dataDir, "library.json.gz"),
		changed: make(chan struct{}, 1),
	}
}

func (l *Library) load() {
	f, err := os.Open(l.path)
	if err != nil {
		return
	}
	defer f.Close()
	zr, err := gzip.NewReader(f)
	if err != nil {
		log.Printf("library: %v", err)
		return
	}
	defer zr.Close()
	tmp := newLibrary(filepath.Dir(l.path))
	if err := json.NewDecoder(zr).Decode(tmp); err != nil {
		log.Printf("library: couldn't read %s: %v", l.path, err)
		return
	}
	l.Rev, l.Items, l.Movies, l.Shows, l.Deleted, l.Floor = tmp.Rev, tmp.Items, tmp.Movies, tmp.Shows, tmp.Deleted, tmp.Floor
	if l.Items == nil {
		l.Items = map[string]*Item{}
	}
	if l.Movies == nil {
		l.Movies = map[int64]*Movie{}
	}
	if l.Shows == nil {
		l.Shows = map[int64]*Show{}
	}
	if l.Deleted == nil {
		l.Deleted = map[string]int64{}
	}
}

// bump gives the next revision. Call with the write lock held.
func (l *Library) bump() int64 {
	l.Rev++
	l.dirty = true
	select {
	case l.changed <- struct{}{}:
	default:
	}
	return l.Rev
}

// save writes the library if it changed (gzip JSON, written to a temp file then renamed).
func (l *Library) save() {
	l.saveMu.Lock()
	defer l.saveMu.Unlock()
	l.mu.Lock()
	if !l.dirty {
		l.mu.Unlock()
		return
	}
	// Keep at most 20000 deletion records.
	if len(l.Deleted) > 20000 {
		min := l.Rev
		for _, r := range l.Deleted {
			if r < min {
				min = r
			}
		}
		cut := min + (l.Rev-min)/2
		for id, r := range l.Deleted {
			if r <= cut {
				delete(l.Deleted, id)
			}
		}
		l.Floor = cut
	}
	b, err := json.Marshal(l)
	l.dirty = false
	l.mu.Unlock()
	if err != nil {
		log.Printf("library: %v", err)
		return
	}
	os.MkdirAll(filepath.Dir(l.path), 0755)
	tmp := l.path + ".tmp"
	f, err := os.Create(tmp)
	if err != nil {
		log.Printf("library: %v", err)
		return
	}
	zw, _ := gzip.NewWriterLevel(f, gzip.BestSpeed)
	zw.Write(b)
	zw.Close()
	f.Close()
	if err := os.Rename(tmp, l.path); err != nil {
		log.Printf("library: %v", err)
	}
}

// saver writes changes at most every 10 seconds.
func (l *Library) saver() {
	for range l.changed {
		time.Sleep(10 * time.Second)
		l.save()
	}
}

type Delta struct {
	Rev     int64    `json:"rev"`
	Full    bool     `json:"full"`
	Items   []*Item  `json:"items"`
	Deleted []string `json:"deleted"`
	Movies  []*Movie `json:"movies"`
	Shows   []*Show  `json:"shows"`
}

// since returns everything changed after revision rev (everything when rev is 0 or too old).
func (l *Library) since(rev int64) Delta {
	l.mu.RLock()
	defer l.mu.RUnlock()
	d := Delta{Rev: l.Rev, Items: []*Item{}, Deleted: []string{}, Movies: []*Movie{}, Shows: []*Show{}}
	if rev <= 0 || rev < l.Floor || rev > l.Rev {
		d.Full = true
		rev = 0
	}
	for _, it := range l.Items {
		if it.Rev > rev {
			c := *it
			d.Items = append(d.Items, &c)
		}
	}
	if !d.Full {
		for id, r := range l.Deleted {
			if r > rev {
				d.Deleted = append(d.Deleted, id)
			}
		}
	}
	for _, m := range l.Movies {
		if m.Rev > rev {
			d.Movies = append(d.Movies, m)
		}
	}
	for _, s := range l.Shows {
		if s.Rev > rev {
			d.Shows = append(d.Shows, s)
		}
	}
	return d
}

func (l *Library) counts() (items, movies, shows int, rev int64) {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return len(l.Items), len(l.Movies), len(l.Shows), l.Rev
}

func (l *Library) item(id string) *Item {
	l.mu.RLock()
	defer l.mu.RUnlock()
	if it, ok := l.Items[id]; ok {
		c := *it
		return &c
	}
	return nil
}

// setProgress records where playback stopped (newest report wins, across devices).
func (l *Library) setProgress(id string, pos, dur int64, watched bool, at int64) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	it, ok := l.Items[id]
	if !ok {
		return false
	}
	if at == 0 {
		at = time.Now().UnixMilli()
	}
	if at < it.PlayedAt {
		return true
	}
	it.PositionMs, it.Watched, it.PlayedAt = pos, watched, at
	if dur > 0 && it.DurationMs == 0 {
		it.DurationMs = dur
	}
	it.Rev = l.bump()
	return true
}
