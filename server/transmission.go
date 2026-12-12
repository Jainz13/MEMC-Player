package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"path/filepath"
	"sync"
	"time"
)

// Transmission (the BitTorrent client OpenWrt packages as transmission-daemon), over its RPC:
// add links sent from the app, list downloads, and rescan the library when one finishes.

type Transmission struct {
	mu      sync.Mutex
	session string
	done    map[int64]bool
	scanner *Scanner
}

type Torrent struct {
	ID          int64   `json:"id"`
	Name        string  `json:"name"`
	Status      int     `json:"status"` // 0 stopped, 1-2 checking, 3-4 downloading, 5-6 seeding
	PercentDone float64 `json:"percentDone"`
	RateDown    int64   `json:"rateDownload"`
	RateUp      int64   `json:"rateUpload"`
	Eta         int64   `json:"eta"`
	Size        int64   `json:"totalSize"`
	Error       int     `json:"error"`
	ErrorString string  `json:"errorString"`
	DownloadDir string  `json:"downloadDir"`
	AddedDate   int64   `json:"addedDate"`
	Peers       int     `json:"peersConnected"`
}

func (t *Transmission) call(method string, args any, out any) error {
	c := getConfig().Transmission
	if c.URL == "" {
		return errors.New("Transmission isn't set up")
	}
	body, _ := json.Marshal(map[string]any{"method": method, "arguments": args})
	for attempt := 0; attempt < 2; attempt++ {
		req, _ := http.NewRequest("POST", c.URL, bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		t.mu.Lock()
		if t.session != "" {
			req.Header.Set("X-Transmission-Session-Id", t.session)
		}
		t.mu.Unlock()
		if c.User != "" {
			req.SetBasicAuth(c.User, c.Pass)
		}
		resp, err := (&http.Client{Timeout: 15 * time.Second}).Do(req)
		if err != nil {
			return fmt.Errorf("can't reach Transmission: %w", err)
		}
		if resp.StatusCode == 409 {
			// Transmission hands out a session id on the first call.
			t.mu.Lock()
			t.session = resp.Header.Get("X-Transmission-Session-Id")
			t.mu.Unlock()
			resp.Body.Close()
			continue
		}
		defer resp.Body.Close()
		if resp.StatusCode == 401 {
			return errors.New("Transmission rejected the user name or password")
		}
		if resp.StatusCode != 200 {
			return fmt.Errorf("Transmission error %d", resp.StatusCode)
		}
		var r struct {
			Result    string          `json:"result"`
			Arguments json.RawMessage `json:"arguments"`
		}
		if err := json.NewDecoder(resp.Body).Decode(&r); err != nil {
			return err
		}
		if r.Result != "success" {
			return errors.New("Transmission: " + r.Result)
		}
		if out != nil {
			return json.Unmarshal(r.Arguments, out)
		}
		return nil
	}
	return errors.New("Transmission session refused")
}

var torrentFields = []string{"id", "name", "status", "percentDone", "rateDownload", "rateUpload", "eta", "totalSize", "error", "errorString", "downloadDir", "addedDate", "peersConnected"}

func (t *Transmission) list() ([]Torrent, error) {
	var r struct {
		Torrents []Torrent `json:"torrents"`
	}
	err := t.call("torrent-get", map[string]any{"fields": torrentFields}, &r)
	if r.Torrents == nil {
		r.Torrents = []Torrent{}
	}
	return r.Torrents, err
}

// add sends a magnet link or a .torrent address. Downloads go to the configured folder, or
// Transmission's own; either way that folder is indexed.
func (t *Transmission) add(link string) (string, error) {
	args := map[string]any{"filename": link}
	if d := getConfig().Transmission.DownloadDir; d != "" {
		args["download-dir"] = d
	}
	var r struct {
		Added *struct {
			Name string `json:"name"`
		} `json:"torrent-added"`
		Dup *struct {
			Name string `json:"name"`
		} `json:"torrent-duplicate"`
	}
	if err := t.call("torrent-add", args, &r); err != nil {
		return "", err
	}
	switch {
	case r.Added != nil:
		return r.Added.Name, nil
	case r.Dup != nil:
		return r.Dup.Name + " (already added)", nil
	}
	return "", nil
}

func (t *Transmission) action(id int64, what string) error {
	args := map[string]any{"ids": []int64{id}}
	switch what {
	case "start":
		return t.call("torrent-start", args, nil)
	case "stop":
		return t.call("torrent-stop", args, nil)
	case "remove":
		return t.call("torrent-remove", args, nil)
	case "delete":
		args["delete-local-data"] = true
		err := t.call("torrent-remove", args, nil)
		if err == nil {
			t.scanner.request()
		}
		return err
	}
	return errors.New("unknown action")
}

// watch keeps the download folder in the scan list and rescans when a download finishes.
func (t *Transmission) watch() {
	t.done = map[int64]bool{}
	first := true
	for {
		wait := time.Minute
		if getConfig().Transmission.URL == "" {
			time.Sleep(5 * time.Minute)
			continue
		}
		var sess struct {
			Dir string `json:"download-dir"`
		}
		if err := t.call("session-get", map[string]any{"fields": []string{"download-dir"}}, &sess); err != nil {
			wait = 10 * time.Minute
		} else {
			dirs := []string{}
			if sess.Dir != "" {
				dirs = append(dirs, filepath.Clean(sess.Dir))
			}
			if d := getConfig().Transmission.DownloadDir; d != "" {
				dirs = append(dirs, filepath.Clean(d))
			}
			t.scanner.extra.Store(dirs)
			list, err := t.list()
			if err == nil {
				finished := false
				for _, tr := range list {
					if tr.PercentDone >= 1 && !t.done[tr.ID] {
						t.done[tr.ID] = true
						if !first {
							log.Printf("transmission: finished %s", tr.Name)
							finished = true
						}
					}
				}
				if finished {
					// Give the file two minutes to settle (the scan skips files changed just now).
					go func() { time.Sleep(2*time.Minute + 10*time.Second); t.scanner.request() }()
				}
				first = false
			}
		}
		time.Sleep(wait)
	}
}
