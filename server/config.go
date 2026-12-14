package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

// Config is kept in one small JSON file (by default /etc/memc-server.json) and edited from the
// settings page.
type Config struct {
	Name     string   `json:"name"`
	Port     int      `json:"port"`
	Listen   string   `json:"listen"`   // address to listen on; empty = all (the router's firewall keeps WAN out)
	Media    []string `json:"media"`    // folders to index
	DataDir  string   `json:"dataDir"`  // library file and artwork cache (put it on the USB drive)
	TmdbKey  string   `json:"tmdbKey"`  // v3 key or v4 read token
	Language string   `json:"language"` // e.g. en-US
	ScanMin  int      `json:"scanMinutes"`
	Sources  []string `json:"sources,omitempty"` // Explore source providers switched on; empty = the defaults

	Transmission TransmissionConfig `json:"transmission"`
}

type TransmissionConfig struct {
	URL         string `json:"url"` // e.g. http://127.0.0.1:9091/transmission/rpc; empty = off
	User        string `json:"user"`
	Pass        string `json:"pass"`
	DownloadDir string `json:"downloadDir"` // empty = Transmission's own setting
}

var (
	cfgMu   sync.RWMutex
	cfg     Config
	cfgPath string
)

func defaults() Config {
	return Config{
		Name:     "Jainz Media",
		Port:     8642,
		Language: "en-US",
		ScanMin:  30,
		Transmission: TransmissionConfig{
			URL: "http://127.0.0.1:9091/transmission/rpc",
		},
	}
}

func loadConfig(path string) error {
	cfgPath = path
	c := defaults()
	b, err := os.ReadFile(path)
	if err == nil {
		if err := json.Unmarshal(b, &c); err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	normalize(&c)
	cfgMu.Lock()
	cfg = c
	cfgMu.Unlock()
	return nil
}

func normalize(c *Config) {
	d := defaults()
	if c.Port <= 0 {
		c.Port = d.Port
	}
	if c.Name == "" {
		c.Name = d.Name
	}
	if c.Language == "" {
		c.Language = d.Language
	}
	if c.ScanMin <= 0 {
		c.ScanMin = d.ScanMin
	}
	var media []string
	for _, m := range c.Media {
		m = strings.TrimSpace(m)
		if m != "" {
			media = append(media, filepath.Clean(m))
		}
	}
	c.Media = media
	if c.DataDir == "" {
		if len(c.Media) > 0 {
			c.DataDir = filepath.Join(c.Media[0], ".memc-server")
		} else {
			c.DataDir = "/tmp/memc-server"
		}
	}
	c.TmdbKey = strings.TrimSpace(c.TmdbKey)
}

func getConfig() Config {
	cfgMu.RLock()
	defer cfgMu.RUnlock()
	c := cfg
	c.Media = append([]string(nil), cfg.Media...)
	return c
}

func saveConfig(c Config) error {
	normalize(&c)
	b, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	tmp := cfgPath + ".tmp"
	if err := os.WriteFile(tmp, b, 0600); err != nil {
		return err
	}
	if err := os.Rename(tmp, cfgPath); err != nil {
		return err
	}
	cfgMu.Lock()
	cfg = c
	cfgMu.Unlock()
	return nil
}
