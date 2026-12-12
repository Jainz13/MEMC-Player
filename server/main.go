// memc-server: a small media library server for MEMC Player, made to run on an OpenWrt router
// (or any Linux box) next to a USB drive. It indexes the videos, matches them on TMDB, keeps
// the artwork on the drive, streams files to the app, remembers where you stopped watching, and
// hands download links to Transmission. All decoding is done by the phone or TV playing the file.
package main

import (
	"compress/gzip"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"runtime/debug"
	"strconv"
	"syscall"
	"time"
)

func gzipJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Encoding", "gzip")
	zw, _ := gzip.NewWriterLevel(w, gzip.BestSpeed)
	json.NewEncoder(zw).Encode(v)
	zw.Close()
}

func main() {
	config := flag.String("config", "/etc/memc-server.json", "settings file")
	showVersion := flag.Bool("version", false, "print the version")
	flag.Parse()
	if *showVersion {
		fmt.Println(version)
		return
	}
	log.SetFlags(log.LstdFlags)
	// Stay small on a router: collect garbage early and keep the heap under 48 MB.
	debug.SetGCPercent(50)
	debug.SetMemoryLimit(48 << 20)

	if err := loadConfig(*config); err != nil {
		log.Fatalf("settings %s: %v", *config, err)
	}
	c := getConfig()
	// At boot the USB drive may be mounted a little after the server starts. Wait for the data
	// folder's parent, so nothing is ever written into the router's own flash by mistake.
	parent := filepath.Dir(c.DataDir)
	for i := 0; i < 60; i++ {
		if st, err := os.Stat(parent); err == nil && st.IsDir() {
			break
		}
		if i == 0 {
			log.Printf("waiting for %s (drive not mounted yet?)", parent)
		}
		time.Sleep(2 * time.Second)
	}
	if err := os.Mkdir(c.DataDir, 0755); err != nil && !os.IsExist(err) {
		log.Printf("data folder %s: %v", c.DataDir, err)
	}
	lib := newLibrary(c.DataDir)
	lib.load()
	// Look up again, after a restart or update, what TMDB didn't find before.
	lib.mu.Lock()
	for _, it := range lib.Items {
		if it.Match == MatchNotFound {
			it.Match = MatchPending
		}
	}
	lib.mu.Unlock()
	go lib.saver()

	sc := newScanner(lib)
	tr := &Transmission{scanner: sc}
	go sc.loop()
	go tr.watch()

	srv := &server{lib: lib, scanner: sc, tr: tr, started: time.Now()}
	addr := net.JoinHostPort(c.Listen, strconv.Itoa(c.Port))
	hs := &http.Server{Addr: addr, Handler: srv.routes(), ReadHeaderTimeout: 10 * time.Second}

	go func() {
		ch := make(chan os.Signal, 1)
		signal.Notify(ch, syscall.SIGTERM, syscall.SIGINT)
		<-ch
		lib.save()
		os.Exit(0)
	}()

	items, _, _, _ := lib.counts()
	log.Printf("memc-server %s on %s, %d videos, folders %v", version, addr, items, c.Media)
	log.Fatal(hs.ListenAndServe())
}
