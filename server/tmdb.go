package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// TMDB matching and details, the same way the app does it (one search per title, a year off by
// one accepted, "Show US" style suffixes tried), plus the artwork, saved on the drive.

var httpClient = &http.Client{Timeout: 30 * time.Second}

var errAuth = errors.New("TMDB rejected the API key")

func tmdbGet(path string, params url.Values, out any) error {
	c := getConfig()
	if c.TmdbKey == "" {
		return errors.New("no TMDB key set")
	}
	if params == nil {
		params = url.Values{}
	}
	params.Set("language", c.Language)
	bearer := strings.HasPrefix(c.TmdbKey, "eyJ")
	if !bearer {
		params.Set("api_key", c.TmdbKey)
	}
	req, _ := http.NewRequest("GET", "https://api.themoviedb.org/3"+path+"?"+params.Encode(), nil)
	req.Header.Set("Accept", "application/json")
	if bearer {
		req.Header.Set("Authorization", "Bearer "+c.TmdbKey)
	}
	for attempt := 0; ; attempt++ {
		resp, err := httpClient.Do(req)
		if err != nil {
			return err
		}
		if resp.StatusCode == 429 && attempt < 3 {
			resp.Body.Close()
			time.Sleep(time.Duration(2+attempt*2) * time.Second)
			continue
		}
		defer resp.Body.Close()
		switch {
		case resp.StatusCode == 401:
			return errAuth
		case resp.StatusCode == 404:
			return fmt.Errorf("TMDB: not found (%s)", path)
		case resp.StatusCode != 200:
			return fmt.Errorf("TMDB error %d", resp.StatusCode)
		}
		return json.NewDecoder(resp.Body).Decode(out)
	}
}

type searchHit struct {
	ID    int64  `json:"id"`
	Title string `json:"title"`
	Name  string `json:"name"`
	Rel   string `json:"release_date"`
	Air   string `json:"first_air_date"`
}

func (h searchHit) title() string {
	if h.Title != "" {
		return h.Title
	}
	return h.Name
}

func (h searchHit) year() int {
	d := h.Rel
	if d == "" {
		d = h.Air
	}
	if len(d) >= 4 {
		y, _ := strconv.Atoi(d[:4])
		return y
	}
	return 0
}

func search(tv bool, query string, year int) ([]searchHit, error) {
	p := url.Values{"query": {query}, "include_adult": {"false"}}
	path := "/search/movie"
	if tv {
		path = "/search/tv"
		if year > 0 {
			p.Set("first_air_date_year", strconv.Itoa(year))
		}
	} else if year > 0 {
		p.Set("year", strconv.Itoa(year))
	}
	var r struct {
		Results []searchHit `json:"results"`
	}
	err := tmdbGet(path, p, &r)
	return r.Results, err
}

func pickBest(hits []searchHit, title string, year int) int64 {
	if len(hits) == 0 {
		return 0
	}
	t := alnum(title)
	for _, h := range hits {
		if alnum(h.title()) == t && (year == 0 || h.year() == year) {
			return h.ID
		}
	}
	for _, h := range hits {
		if alnum(h.title()) == t {
			return h.ID
		}
	}
	return hits[0].ID
}

// shorterTitles: "OtherLife - Sci-Fi" -> "OtherLife", for names that carry a genre or tagline.
func shorterTitles(title string) []string {
	out := []string{title}
	for _, sep := range []string{" - ", " – ", ": "} {
		if i := strings.Index(title, sep); i > 1 {
			out = append(out, strings.TrimSpace(title[:i]))
		}
	}
	return out
}

func findMovie(title string, year int) (int64, error) {
	if title == "" {
		return 0, nil
	}
	for _, t := range shorterTitles(title) {
		id, err := findMovieOnce(t, year)
		if err != nil || id != 0 {
			return id, err
		}
	}
	return 0, nil
}

func findMovieOnce(title string, year int) (int64, error) {
	hits, err := search(false, title, year)
	if err != nil {
		return 0, err
	}
	if len(hits) == 0 && year > 0 {
		// Release years differ between countries: accept one year either side.
		all, err := search(false, title, 0)
		if err != nil {
			return 0, err
		}
		for _, h := range all {
			if y := h.year(); y == 0 || (y-year <= 1 && year-y <= 1) {
				hits = append(hits, h)
			}
		}
	}
	return pickBest(hits, title, year), nil
}

func findShow(title string, year int) (int64, error) {
	if title == "" {
		return 0, nil
	}
	hits, err := search(true, title, year)
	if err != nil {
		return 0, err
	}
	if len(hits) == 0 && year > 0 {
		if hits, err = search(true, title, 0); err != nil {
			return 0, err
		}
	}
	if len(hits) == 0 {
		for _, t := range shorterTitles(title)[1:] {
			if hits, err = search(true, t, 0); err != nil || len(hits) > 0 {
				break
			}
		}
	}
	if len(hits) == 0 {
		if shorter := showSuffix.ReplaceAllString(title, ""); shorter != title {
			if hits, err = search(true, shorter, 0); err != nil {
				return 0, err
			}
		}
	}
	return pickBest(hits, title, year), nil
}

type tmdbPerson struct {
	Name      string `json:"name"`
	Character string `json:"character"`
	Job       string `json:"job"`
	Profile   string `json:"profile_path"`
}

type named struct {
	Name string `json:"name"`
}

func castOf(cast []tmdbPerson) string {
	var lines []string
	for i, c := range cast {
		if i == 15 {
			break
		}
		lines = append(lines, strings.ReplaceAll(c.Name, "|", " ")+"|"+strings.ReplaceAll(c.Character, "|", " ")+"|"+c.Profile)
	}
	return strings.Join(lines, "\n")
}

func genresOf(g []named) string {
	var s []string
	for _, x := range g {
		s = append(s, x.Name)
	}
	return strings.Join(s, ", ")
}

func yearOf(d string) int {
	if len(d) >= 4 {
		y, _ := strconv.Atoi(d[:4])
		return y
	}
	return 0
}

func fetchMovie(id int64) (*Movie, error) {
	var j struct {
		Title    string  `json:"title"`
		Original string  `json:"original_title"`
		Release  string  `json:"release_date"`
		Overview string  `json:"overview"`
		Tagline  string  `json:"tagline"`
		Poster   string  `json:"poster_path"`
		Backdrop string  `json:"backdrop_path"`
		Vote     float64 `json:"vote_average"`
		Runtime  int     `json:"runtime"`
		Genres   []named `json:"genres"`
		Credits  struct {
			Cast []tmdbPerson `json:"cast"`
			Crew []tmdbPerson `json:"crew"`
		} `json:"credits"`
		Dates struct {
			Results []struct {
				Country string `json:"iso_3166_1"`
				Dates   []struct {
					Cert string `json:"certification"`
				} `json:"release_dates"`
			} `json:"results"`
		} `json:"release_dates"`
	}
	if err := tmdbGet("/movie/"+strconv.FormatInt(id, 10), url.Values{"append_to_response": {"credits,release_dates"}}, &j); err != nil {
		return nil, err
	}
	m := &Movie{
		ID: id, Title: j.Title, OriginalTitle: j.Original, Year: yearOf(j.Release), Overview: j.Overview,
		Tagline: j.Tagline, PosterPath: j.Poster, BackdropPath: j.Backdrop, Rating: j.Vote, Runtime: j.Runtime,
		Genres: genresOf(j.Genres), ReleaseDate: j.Release, Cast: castOf(j.Credits.Cast), FetchedAt: time.Now().UnixMilli(),
	}
	for _, c := range j.Credits.Crew {
		if c.Job == "Director" {
			m.Director = c.Name
			break
		}
	}
	for _, r := range j.Dates.Results {
		if r.Country == "US" {
			for _, d := range r.Dates {
				if d.Cert != "" {
					m.Certification = d.Cert
					break
				}
			}
		}
	}
	return m, nil
}

func fetchShow(id int64) (*Show, error) {
	var j struct {
		Name     string  `json:"name"`
		First    string  `json:"first_air_date"`
		Overview string  `json:"overview"`
		Poster   string  `json:"poster_path"`
		Backdrop string  `json:"backdrop_path"`
		Vote     float64 `json:"vote_average"`
		Genres   []named `json:"genres"`
		Status   string  `json:"status"`
		Networks []named `json:"networks"`
		Credits  struct {
			Cast []tmdbPerson `json:"cast"`
		} `json:"credits"`
		Seasons []struct {
			Number   int    `json:"season_number"`
			Name     string `json:"name"`
			Overview string `json:"overview"`
			Poster   string `json:"poster_path"`
		} `json:"seasons"`
	}
	if err := tmdbGet("/tv/"+strconv.FormatInt(id, 10), url.Values{"append_to_response": {"credits"}}, &j); err != nil {
		return nil, err
	}
	s := &Show{
		ID: id, Name: j.Name, Year: yearOf(j.First), Overview: j.Overview, PosterPath: j.Poster, BackdropPath: j.Backdrop,
		Rating: j.Vote, Genres: genresOf(j.Genres), Status: j.Status, Cast: castOf(j.Credits.Cast),
		FetchedAt: time.Now().UnixMilli(), Seasons: []Season{}, Episodes: []Episode{},
	}
	if len(j.Networks) > 0 {
		s.Network = j.Networks[0].Name
	}
	for _, x := range j.Seasons {
		s.Seasons = append(s.Seasons, Season{x.Number, x.Name, x.Overview, x.Poster})
	}
	return s, nil
}

func fetchSeason(showID int64, season int) ([]Episode, error) {
	var j struct {
		Episodes []struct {
			Number   int    `json:"episode_number"`
			Name     string `json:"name"`
			Overview string `json:"overview"`
			Still    string `json:"still_path"`
			Air      string `json:"air_date"`
			Runtime  int    `json:"runtime"`
		} `json:"episodes"`
	}
	if err := tmdbGet(fmt.Sprintf("/tv/%d/season/%d", showID, season), nil, &j); err != nil {
		return nil, err
	}
	var out []Episode
	for _, e := range j.Episodes {
		out = append(out, Episode{season, e.Number, e.Name, e.Overview, e.Still, e.Air, e.Runtime})
	}
	return out, nil
}

// matchPending looks up every file not matched yet, one search per title.
func matchPending(l *Library, s *Scanner) {
	if getConfig().TmdbKey == "" {
		return
	}
	type key struct {
		kind  int
		title string
		year  int
	}
	groups := map[key][]string{}
	l.mu.RLock()
	for id, it := range l.Items {
		if it.Match == MatchPending && (it.Kind == KindMovie || it.Kind == KindEpisode) {
			k := key{it.Kind, alnum(it.Title), it.Year}
			groups[k] = append(groups[k], id)
		}
	}
	l.mu.RUnlock()
	if len(groups) == 0 {
		refreshStale(l)
		return
	}
	done, failures := 0, 0
	for k, ids := range groups {
		done++
		s.status.Store(fmt.Sprintf("matching on TMDB %d/%d", done, len(groups)))
		first := l.item(ids[0])
		if first == nil {
			continue
		}
		var id int64
		var err error
		if k.kind == KindEpisode {
			id, err = findShow(first.Title, first.Year)
			if err == nil && id != 0 {
				err = ensureShow(l, id, ids)
			}
		} else {
			id, err = findMovie(first.Title, first.Year)
			if err == nil && id != 0 {
				err = ensureMovie(l, id)
			}
		}
		if err != nil {
			if errors.Is(err, errAuth) {
				s.setErr(err.Error() + " - check it on the settings page")
				return
			}
			log.Printf("tmdb: %s: %v", first.Title, err)
			if failures++; failures >= 5 {
				s.setErr("TMDB unreachable: " + err.Error())
				return
			}
			continue
		}
		failures = 0
		l.mu.Lock()
		for _, iid := range ids {
			it, ok := l.Items[iid]
			if !ok {
				continue
			}
			if id == 0 {
				it.Match = MatchNotFound
			} else {
				it.Match = MatchFound
				if k.kind == KindEpisode {
					it.ShowID = id
				} else {
					it.MovieID = id
				}
			}
			it.Rev = l.bump()
		}
		l.mu.Unlock()
	}
	s.setErr("")
}

const staleAfter = 30 * 24 * time.Hour

func ensureMovie(l *Library, id int64) error {
	l.mu.RLock()
	m, ok := l.Movies[id]
	l.mu.RUnlock()
	if ok && time.Since(time.UnixMilli(m.FetchedAt)) < staleAfter {
		return nil
	}
	m, err := fetchMovie(id)
	if err != nil {
		return err
	}
	prefetchArt("w342", m.PosterPath)
	prefetchArt("w1280", m.BackdropPath)
	l.mu.Lock()
	m.Rev = l.bump()
	l.Movies[id] = m
	l.mu.Unlock()
	return nil
}

// ensureShow fetches the show and the seasons the given files belong to.
func ensureShow(l *Library, id int64, itemIDs []string) error {
	l.mu.RLock()
	s, ok := l.Shows[id]
	var have map[int]bool
	if ok {
		have = map[int]bool{}
		for _, e := range s.Episodes {
			have[e.Season] = true
		}
	}
	need := map[int]bool{}
	for _, iid := range itemIDs {
		if it, ok := l.Items[iid]; ok && it.Season >= 0 {
			need[it.Season] = true
		}
	}
	l.mu.RUnlock()
	fresh := ok && time.Since(time.UnixMilli(s.FetchedAt)) < staleAfter
	missing := false
	for n := range need {
		if !have[n] {
			missing = true
		}
	}
	if fresh && !missing {
		return nil
	}
	var show *Show
	if fresh {
		c := *s
		show = &c
	} else {
		var err error
		if show, err = fetchShow(id); err != nil {
			return err
		}
		prefetchArt("w342", show.PosterPath)
		prefetchArt("w1280", show.BackdropPath)
		if ok {
			show.Episodes = s.Episodes
		}
	}
	got := map[int]bool{}
	for _, e := range show.Episodes {
		got[e.Season] = true
	}
	for n := range need {
		if got[n] {
			continue
		}
		eps, err := fetchSeason(id, n)
		if err != nil {
			continue // e.g. specials missing on TMDB: the files still play
		}
		for _, e := range eps {
			prefetchArt("w300", e.StillPath)
		}
		show.Episodes = append(show.Episodes, eps...)
	}
	l.mu.Lock()
	show.Rev = l.bump()
	l.Shows[id] = show
	l.mu.Unlock()
	return nil
}

// refreshStale re-downloads details older than a month, a few per scan.
func refreshStale(l *Library) {
	var movies, shows []int64
	l.mu.RLock()
	for id, m := range l.Movies {
		if time.Since(time.UnixMilli(m.FetchedAt)) > staleAfter && len(movies) < 20 {
			movies = append(movies, id)
		}
	}
	for id, s := range l.Shows {
		if time.Since(time.UnixMilli(s.FetchedAt)) > staleAfter && len(shows) < 10 {
			shows = append(shows, id)
		}
	}
	l.mu.RUnlock()
	for _, id := range movies {
		if ensureMovie(l, id) != nil {
			return
		}
	}
	for _, id := range shows {
		if ensureShow(l, id, nil) != nil {
			return
		}
	}
}

// rematchAll forgets every match (after a language or key change) and matches again.
func rematchAll(l *Library) {
	l.mu.Lock()
	for _, it := range l.Items {
		it.Match = MatchPending
		it.MovieID, it.ShowID = 0, 0
		it.Rev = l.bump()
	}
	l.Movies = map[int64]*Movie{}
	l.Shows = map[int64]*Show{}
	l.mu.Unlock()
}

// ---- Artwork ----------------------------------------------------------------------------------
// Saved on the drive as <dataDir>/art/<size>/<file>, fetched from TMDB the first time.

var artName = regexp.MustCompile(`^[A-Za-z0-9_-]+\.(jpg|png|svg)$`)
var artSizes = map[string]bool{"w92": true, "w154": true, "w185": true, "w300": true, "w342": true, "w500": true, "w780": true, "w1280": true, "original": true}

func artFile(size, name string) (string, bool) {
	name = strings.TrimPrefix(name, "/")
	if !artSizes[size] || !artName.MatchString(name) {
		return "", false
	}
	return filepath.Join(getConfig().DataDir, "art", size, name), true
}

// fetchArt downloads one image into the cache if it isn't there; returns its path.
func fetchArt(size, name string) (string, error) {
	p, ok := artFile(size, name)
	if !ok {
		return "", errors.New("bad image name")
	}
	if _, err := os.Stat(p); err == nil {
		return p, nil
	}
	if _, err := os.Stat(getConfig().DataDir); err != nil {
		return "", errors.New("data folder not available")
	}
	resp, err := httpClient.Get("https://image.tmdb.org/t/p/" + size + "/" + strings.TrimPrefix(name, "/"))
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return "", fmt.Errorf("image %d", resp.StatusCode)
	}
	if err := os.MkdirAll(filepath.Dir(p), 0755); err != nil {
		return "", err
	}
	tmp := p + ".part"
	f, err := os.Create(tmp)
	if err != nil {
		return "", err
	}
	if _, err := io.Copy(f, resp.Body); err != nil {
		f.Close()
		os.Remove(tmp)
		return "", err
	}
	f.Close()
	return p, os.Rename(tmp, p)
}

func prefetchArt(size, name string) {
	if name != "" {
		if _, err := fetchArt(size, name); err != nil {
			log.Printf("art %s%s: %v", size, name, err)
		}
	}
}
