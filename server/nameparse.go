package main

import (
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"unicode"
)

// Works out what a video is from its file and folder names. A port of the app's NameParser
// (the way Nova and Kodi do it), so the router and the phone agree.

const (
	KindUnknown = 0
	KindMovie   = 1
	KindEpisode = 2
)

type Parsed struct {
	Kind    int
	Title   string
	Year    int
	Season  int // -1 = none
	Episode int // -1 = none
	Tech    string
}

var videoExt = map[string]bool{
	"mkv": true, "mp4": true, "m4v": true, "avi": true, "mov": true, "wmv": true, "ts": true, "m2ts": true,
	"mts": true, "webm": true, "flv": true, "mpg": true, "mpeg": true, "vob": true, "3gp": true, "ogv": true,
	"rmvb": true, "divx": true, "f4v": true, "asf": true,
}

func extOf(name string) string { return strings.ToLower(strings.TrimPrefix(filepath.Ext(name), ".")) }
func isVideo(name string) bool { return videoExt[extOf(name)] }

var (
	episodePatterns = []*regexp.Regexp{
		regexp.MustCompile(`(?i)\bS(\d{1,2})\s?-?\s?E(\d{1,3})(?:\s?-?\s?E?\d{1,3})?\b`),
		regexp.MustCompile(`(?i)\b(\d{1,2})x(\d{2,3})\b`),
		regexp.MustCompile(`(?i)\bseason\s?(\d{1,2})\s?-?\s?episode\s?(\d{1,3})\b`),
	}
	seasonFolder = regexp.MustCompile(`(?i)^(season|series|staffel|saison|temporada)\s?(\d{1,2})$|^s(\d{1,2})$`)
	bareEpisode  = regexp.MustCompile(`(?i)(?:^|\s-\s|\bep?\.?\s?|\bepisode\s?)(\d{1,3})(?:\s|$)`)
	yearRe       = regexp.MustCompile(`(19[2-9]\d|20[0-4]\d)`)
	junkRe       = regexp.MustCompile(`(?i)\b(2160p|1080p|1080i|720p|576p|480p|4k|uhd|blu\s?ray|bdrip|brrip|bdremux|web\s?dl|webrip|web|hdrip|dvdrip|dvdscr|hdtv|hdcam|x264|x265|h\s?264|h\s?265|hevc|avc|av1|hdr10\+?|hdr10plus|hdr|dv|dovi|sdr|remux|proper|repack|extended|unrated|uncut|imax|directors\s?cut|10bit|8bit|aac\d?|ac3|eac3|ddp?\d?|dts(?:-?hd|-?x)?|atmos|truehd|multi|dual|subs?|esub|nf|amzn|dsnp|hmax|atvp|yts|yify|rarbg|hindi|tamil|telugu|malayalam|arabic)\b`)
	brackets     = regexp.MustCompile(`\[[^\]]*\]`)
	braces       = regexp.MustCompile(`\{[^}]*\}`)
	spaces       = regexp.MustCompile(`\s+`)
	parens       = regexp.MustCompile(`[()]`)
	showSuffix   = regexp.MustCompile(`\s+(US|UK|AU|\d{4})$`)
	discName     = regexp.MustCompile(`^(cd|disc|part)\s?\d$`)

	reUHD    = regexp.MustCompile(`2160p|\b4k\b|\buhd\b`)
	reDV     = regexp.MustCompile(`\b(dv|dovi)\b|dolby.?vision`)
	reHDR10p = regexp.MustCompile(`hdr10\+|hdr10plus|hdr10p\b`)
	reHDR    = regexp.MustCompile(`\bhdr(10)?\b`)
	reHLG    = regexp.MustCompile(`\bhlg\b`)
	reAV1    = regexp.MustCompile(`\bav1\b`)
	reHEVC   = regexp.MustCompile(`x265|h.?265|hevc`)
	reDTSX   = regexp.MustCompile(`dts.?x\b`)
)

func parseName(fileName, folderPath string) Parsed {
	base := strings.TrimSuffix(fileName, filepath.Ext(fileName))
	tech := detectTech(base)
	norm := normalizeName(base)
	var folders []string
	for _, f := range strings.FieldsFunc(folderPath, func(r rune) bool { return r == '/' || r == '\\' }) {
		if f = strings.TrimSpace(f); f != "" {
			folders = append(folders, f)
		}
	}

	// ---- Episodes ----
	for _, p := range episodePatterns {
		m := p.FindStringSubmatchIndex(norm)
		if m == nil {
			continue
		}
		season, _ := strconv.Atoi(norm[m[2]:m[3]])
		episode, _ := strconv.Atoi(norm[m[4]:m[5]])
		title, year := titleAndYear(norm[:m[0]])
		if title == "" {
			t, y := showFromFolders(folders)
			title = t
			if year == 0 {
				year = y
			}
		}
		return Parsed{KindEpisode, title, year, season, episode, tech}
	}

	// "Show/Season 2/05 - Name.mkv": season from the folder, episode from the name.
	if len(folders) > 0 {
		if sm := seasonFolder.FindStringSubmatch(normalizeName(folders[len(folders)-1])); sm != nil {
			s := sm[2]
			if s == "" {
				s = sm[3]
			}
			season, err1 := strconv.Atoi(s)
			if em := bareEpisode.FindStringSubmatch(norm); em != nil && err1 == nil {
				if ep, err := strconv.Atoi(em[1]); err == nil {
					t, y := showFromFolders(folders)
					return Parsed{KindEpisode, t, y, season, ep, tech}
				}
			}
		}
	}

	// ---- Movies ----
	title, year := titleAndYear(norm)
	if len(folders) > 0 {
		folder := normalizeName(folders[len(folders)-1])
		if !isGenericFolder(folder) {
			ft, fy := titleAndYear(folder)
			switch {
			case title == "" || isGenericName(title):
				title = ft
				if year == 0 {
					year = fy
				}
			case year == 0 && fy != 0 && similar(ft, title):
				year = fy
			}
		}
	}
	if title == "" {
		title = base
	}
	return Parsed{KindMovie, title, year, -1, -1, tech}
}

// normalizeName turns separators into spaces. Dots between two non-space, non-dot characters
// become spaces (the app does this with a look-around regex, which Go's regexp lacks).
func normalizeName(s string) string {
	s = brackets.ReplaceAllString(s, " ")
	s = braces.ReplaceAllString(s, " ")
	s = strings.ReplaceAll(s, "_", " ")
	r := []rune(s)
	for i := 1; i+1 < len(r); i++ {
		if r[i] == '.' && r[i-1] != '.' && !unicode.IsSpace(r[i-1]) && r[i+1] != '.' && !unicode.IsSpace(r[i+1]) {
			r[i] = ' '
		}
	}
	return strings.TrimSpace(spaces.ReplaceAllString(string(r), " "))
}

// findYears returns year matches that are not part of a longer number.
func findYears(s string) [][]int {
	var out [][]int
	for _, m := range yearRe.FindAllStringIndex(s, -1) {
		if m[0] > 0 && s[m[0]-1] >= '0' && s[m[0]-1] <= '9' {
			continue
		}
		if m[1] < len(s) && s[m[1]] >= '0' && s[m[1]] <= '9' {
			continue
		}
		out = append(out, m)
	}
	return out
}

// titleAndYear: the title is everything before the year (or before the first junk word).
func titleAndYear(s string) (string, int) {
	var yearMatch []int
	// A year at the very start is usually part of the title ("2001 A Space Odyssey 1968").
	for _, m := range findYears(s) {
		if m[0] > 0 {
			yearMatch = m
		}
	}
	title := s
	year := 0
	if yearMatch != nil {
		title = s[:yearMatch[0]]
		year, _ = strconv.Atoi(s[yearMatch[0]:yearMatch[1]])
	} else if j := junkRe.FindStringIndex(s); j != nil && j[0] > 0 {
		title = s[:j[0]]
	}
	if j := junkRe.FindStringIndex(title); j != nil && j[0] > 0 {
		title = title[:j[0]]
	}
	return cleanTitle(title), year
}

func cleanTitle(s string) string {
	s = parens.ReplaceAllString(s, " ")
	s = spaces.ReplaceAllString(s, " ")
	s = strings.Trim(s, " -–:,.")
	return strings.TrimSpace(s)
}

func showFromFolders(folders []string) (string, int) {
	for i := len(folders) - 1; i >= 0; i-- {
		n := normalizeName(folders[i])
		if seasonFolder.MatchString(n) || isGenericFolder(n) {
			continue
		}
		return titleAndYear(n)
	}
	return "", 0
}

var genericFolders = map[string]bool{
	"movies": true, "movie": true, "films": true, "film": true, "videos": true, "video": true, "tv": true,
	"tv shows": true, "shows": true, "series": true, "download": true, "downloads": true, "media": true,
	"complete": true, "public": true, "share": true, "telegram": true, "telegram video": true, "specials": true,
	"extras": true, "featurettes": true, "nas": true, "home": true, "multimedia": true, "torrents": true,
}

func isGenericFolder(n string) bool { return genericFolders[strings.ToLower(n)] }

func isGenericName(n string) bool {
	l := strings.ToLower(n)
	return len([]rune(l)) <= 2 || l == "movie" || l == "video" || l == "film" || l == "sample" || l == "trailer" || discName.MatchString(l)
}

func alnum(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(s) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func similar(a, b string) bool {
	x, y := alnum(a), alnum(b)
	return x != "" && (strings.Contains(x, y) || strings.Contains(y, x))
}

func detectTech(name string) string {
	n := strings.ToLower(name)
	var tags []string
	switch {
	case reUHD.MatchString(n):
		tags = append(tags, "4K")
	case strings.Contains(n, "1080"):
		tags = append(tags, "1080p")
	case strings.Contains(n, "720p"):
		tags = append(tags, "720p")
	}
	switch {
	case reDV.MatchString(n):
		tags = append(tags, "DV")
	case reHDR10p.MatchString(n):
		tags = append(tags, "HDR10+")
	case reHDR.MatchString(n):
		tags = append(tags, "HDR10")
	case reHLG.MatchString(n):
		tags = append(tags, "HLG")
	}
	switch {
	case reAV1.MatchString(n):
		tags = append(tags, "AV1")
	case reHEVC.MatchString(n):
		tags = append(tags, "HEVC")
	}
	switch {
	case strings.Contains(n, "atmos"):
		tags = append(tags, "ATMOS")
	case strings.Contains(n, "truehd"):
		tags = append(tags, "TrueHD")
	case reDTSX.MatchString(n):
		tags = append(tags, "DTS:X")
	case strings.Contains(n, "dts"):
		tags = append(tags, "DTS")
	}
	if strings.Contains(n, "remux") {
		tags = append(tags, "REMUX")
	}
	return strings.Join(tags, "|")
}
