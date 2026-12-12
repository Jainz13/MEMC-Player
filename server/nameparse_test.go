package main

import "testing"

func TestParseName(t *testing.T) {
	cases := []struct {
		file, folder string
		kind         int
		title        string
		year, s, e   int
	}{
		{"The.Matrix.1999.1080p.BluRay.x264.mkv", "Movies", KindMovie, "The Matrix", 1999, -1, -1},
		{"2001.A.Space.Odyssey.1968.2160p.mkv", "", KindMovie, "2001 A Space Odyssey", 1968, -1, -1},
		{"movie.mkv", "Movies/Inception (2010)", KindMovie, "Inception", 2010, -1, -1},
		{"Breaking.Bad.S05E14.Ozymandias.720p.mkv", "TV", KindEpisode, "Breaking Bad", 0, 5, 14},
		{"S01E02.mkv", "Shows/The Office (US)/Season 1", KindEpisode, "The Office US", 0, 1, 2},
		{"05 - Name.mkv", "Shows/Dark/Season 2", KindEpisode, "Dark", 0, 2, 5},
		{"Friends 3x07.avi", "", KindEpisode, "Friends", 0, 3, 7},
		{"[YTS] Arrival (2016) [1080p].mp4", "", KindMovie, "Arrival", 2016, -1, -1},
		{"Blade_Runner_2049_2017_HDR.mkv", "", KindMovie, "Blade Runner 2049", 2017, -1, -1},
	}
	for _, c := range cases {
		p := parseName(c.file, c.folder)
		if p.Kind != c.kind || p.Title != c.title || p.Year != c.year || p.Season != c.s || p.Episode != c.e {
			t.Errorf("%s | %s: got %+v", c.folder, c.file, p)
		}
	}
	if tech := detectTech("Dune.2021.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos"); tech != "4K|DV|HEVC|ATMOS|REMUX" {
		t.Errorf("tech %q", tech)
	}
}
