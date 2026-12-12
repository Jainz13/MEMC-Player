package main

import (
	"hash/fnv"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Scanning: walk the media folders, add new files, drop removed ones, then read the headers of
// new files and match them on TMDB. Only file names and sizes are read on a rescan, so it costs
// next to nothing when nothing changed.

type Scanner struct {
	lib      *Library
	trigger  chan struct{}
	running  atomic.Bool
	lastScan atomic.Int64
	status   atomic.Value // string
	errMu    sync.Mutex
	lastErr  string
	extra    atomic.Value // []string: extra folders (Transmission's download folder)
}

func newScanner(lib *Library) *Scanner {
	s := &Scanner{lib: lib, trigger: make(chan struct{}, 1)}
	s.status.Store("idle")
	s.extra.Store([]string{})
	return s
}

func (s *Scanner) request() {
	select {
	case s.trigger <- struct{}{}:
	default:
	}
}

func (s *Scanner) setErr(e string) {
	s.errMu.Lock()
	s.lastErr = e
	s.errMu.Unlock()
}

func (s *Scanner) err() string {
	s.errMu.Lock()
	defer s.errMu.Unlock()
	return s.lastErr
}

func (s *Scanner) loop() {
	s.request()
	for {
		every := time.Duration(getConfig().ScanMin) * time.Minute
		if s.missingRoot() {
			// A drive isn't mounted (yet): look again soon.
			every = time.Minute
		}
		select {
		case <-s.trigger:
		case <-time.After(every):
		}
		s.running.Store(true)
		s.scan()
		s.probeNew()
		matchPending(s.lib, s)
		s.running.Store(false)
		s.status.Store("idle")
		s.lastScan.Store(time.Now().UnixMilli())
		s.lib.save()
	}
}

const minVideoSize = 20 << 20

// isTransportStream checks for the MPEG-TS sync byte (0x47) every 188 bytes (192 in m2ts).
func isTransportStream(path string) bool {
	f, err := os.Open(path)
	if err != nil {
		return false
	}
	defer f.Close()
	b := make([]byte, 192*3)
	if _, err := f.ReadAt(b, 0); err != nil {
		return false
	}
	for _, step := range []struct{ off, size int }{{0, 188}, {4, 192}} {
		if b[step.off] == 0x47 && b[step.off+step.size] == 0x47 && b[step.off+2*step.size] == 0x47 {
			return true
		}
	}
	return false
}

func (s *Scanner) missingRoot() bool {
	for _, r := range s.roots() {
		if _, err := os.Stat(r); err != nil {
			return true
		}
	}
	return false
}

func itemID(path string) string {
	h := fnv.New64a()
	h.Write([]byte(path))
	return strconv.FormatUint(h.Sum64(), 36)
}

type found struct {
	path, root string
	size, mod  int64
}

func (s *Scanner) roots() []string {
	c := getConfig()
	roots := append([]string{}, c.Media...)
	for _, e := range s.extra.Load().([]string) {
		inside := false
		for _, r := range roots {
			if e == r || strings.HasPrefix(e, r+string(os.PathSeparator)) {
				inside = true
			}
		}
		if !inside && e != "" {
			roots = append(roots, e)
		}
	}
	return roots
}

func (s *Scanner) scan() {
	s.status.Store("scanning folders")
	c := getConfig()
	dataDir := filepath.Clean(c.DataDir)
	files := map[string]found{}
	// Files changed in the last two minutes may still be copying or downloading: next time.
	fresh := time.Now().Add(-2 * time.Minute).UnixMilli()
	reachable := map[string]bool{}
	for _, root := range s.roots() {
		if _, err := os.Stat(root); err != nil {
			s.setErr("Can't read " + root + ": " + err.Error())
			continue
		}
		reachable[root] = true
		filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
			if err != nil {
				return nil
			}
			name := d.Name()
			if d.IsDir() {
				if p != root && (strings.HasPrefix(name, ".") || p == dataDir || strings.EqualFold(name, "lost+found") || name == "$RECYCLE.BIN") {
					return filepath.SkipDir
				}
				return nil
			}
			if strings.HasPrefix(name, ".") || !isVideo(name) {
				return nil
			}
			info, err := d.Info()
			if err != nil {
				return nil
			}
			// Skip samples, and small clips that come with apps (intro videos, icons).
			if info.Size() < minVideoSize || (info.Size() < 150<<20 && strings.Contains(strings.ToLower(name), "sample")) {
				return nil
			}
			// ".ts" is also TypeScript source code: only real MPEG transport streams count.
			if e := extOf(name); (e == "ts" || e == "m2ts" || e == "mts") && !isTransportStream(p) {
				return nil
			}
			mod := info.ModTime().UnixMilli()
			if mod > fresh {
				return nil
			}
			files[p] = found{path: p, root: root, size: info.Size(), mod: mod}
			return nil
		})
	}

	l := s.lib
	l.mu.Lock()
	added, removed := 0, 0
	now := time.Now().UnixMilli()
	for p, f := range files {
		id := itemID(p)
		if it, ok := l.Items[id]; ok && it.Size == f.size && it.Mod == f.mod {
			continue
		}
		rel, _ := filepath.Rel(f.root, filepath.Dir(p))
		folder := filepath.ToSlash(filepath.Join(filepath.Base(f.root), rel))
		name := filepath.Base(p)
		parsed := parseName(name, folder)
		it := l.Items[id]
		if it == nil {
			it = &Item{ID: id, Added: now}
			added++
		}
		keepProgress := *it
		*it = Item{
			ID: id, Path: p, Folder: folder, File: name, Size: f.size, Mod: f.mod, Added: it.Added,
			Kind: parsed.Kind, Title: parsed.Title, Year: parsed.Year, Season: parsed.Season, Episode: parsed.Episode,
			Tech: parsed.Tech, NameTech: parsed.Tech, Match: MatchPending,
			PositionMs: keepProgress.PositionMs, Watched: keepProgress.Watched, PlayedAt: keepProgress.PlayedAt,
		}
		// A changed file with the same name keeps its match.
		if keepProgress.Title == it.Title && keepProgress.Match == MatchFound {
			it.MovieID, it.ShowID, it.Match = keepProgress.MovieID, keepProgress.ShowID, MatchFound
		}
		it.Rev = l.bump()
		l.Items[id] = it
		delete(l.Deleted, id)
	}
	for id, it := range l.Items {
		if _, ok := files[it.Path]; ok {
			continue
		}
		// A drive that isn't mounted right now isn't a reason to forget its files.
		under := false
		for root := range reachable {
			if strings.HasPrefix(it.Path, root+string(os.PathSeparator)) {
				under = true
			}
		}
		if !under {
			continue
		}
		delete(l.Items, id)
		l.Deleted[id] = l.bump()
		removed++
	}
	// Films and shows no file points to any more.
	used := map[int64]bool{}
	usedShows := map[int64]bool{}
	for _, it := range l.Items {
		used[it.MovieID] = true
		usedShows[it.ShowID] = true
	}
	for id := range l.Movies {
		if !used[id] {
			delete(l.Movies, id)
		}
	}
	for id := range l.Shows {
		if !usedShows[id] {
			delete(l.Shows, id)
		}
	}
	l.mu.Unlock()
	if added+removed > 0 {
		log.Printf("scan: %d files, %d new, %d removed", len(files), added, removed)
	}
}

// probeNew reads the headers of files not read yet.
func (s *Scanner) probeNew() {
	l := s.lib
	l.mu.RLock()
	var todo []string
	for id, it := range l.Items {
		if !it.Probed {
			todo = append(todo, id)
		}
	}
	l.mu.RUnlock()
	for i, id := range todo {
		s.status.Store("reading file details " + strconv.Itoa(i+1) + "/" + strconv.Itoa(len(todo)))
		it := l.item(id)
		if it == nil {
			continue
		}
		mi, err := probeFile(it.Path)
		if err != nil {
			mi = nil
		}
		l.mu.Lock()
		if cur, ok := l.Items[id]; ok && cur.Mod == it.Mod {
			cur.Probed = true
			cur.Media = mi
			if mi != nil {
				cur.Tech = techFromMedia(cur.NameTech, mi)
				if mi.DurationMs > 0 {
					cur.DurationMs = mi.DurationMs
				}
			}
			cur.Rev = l.bump()
		}
		l.mu.Unlock()
	}
}
