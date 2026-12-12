package main

import (
	"encoding/binary"
	"errors"
	"io"
	"math"
	"os"
	"strings"
)

// Reads what the app shows on a film's page (resolution, video codec, HDR / Dolby Vision,
// audio and subtitle tracks, length) straight from the file's headers: a few hundred KB at
// most, no ffmpeg. Matroska (mkv, webm) and MP4 (mp4, m4v, mov).

type Track struct {
	Codec    string `json:"codec"`
	Lang     string `json:"lang,omitempty"`
	Name     string `json:"name,omitempty"`
	Channels int    `json:"channels,omitempty"`
	Default  bool   `json:"default,omitempty"`
}

type MediaInfo struct {
	VideoCodec string  `json:"videoCodec,omitempty"`
	Width      int     `json:"width,omitempty"`
	Height     int     `json:"height,omitempty"`
	FPS        float64 `json:"fps,omitempty"`
	BitDepth   int     `json:"bitDepth,omitempty"`
	HDR        string  `json:"hdr,omitempty"` // HDR10, HLG, or "" for SDR
	DVProfile  int     `json:"dvProfile,omitempty"`
	DurationMs int64   `json:"durationMs,omitempty"`
	Audio      []Track `json:"audio,omitempty"`
	Subs       []Track `json:"subs,omitempty"`
}

func probeFile(path string) (*MediaInfo, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	switch extOf(path) {
	case "mkv", "webm", "mk3d":
		return probeMKV(f)
	case "mp4", "m4v", "mov", "3gp":
		return probeMP4(f)
	}
	return nil, nil
}

// ---------------------------------------------------------------------------------------------
// Matroska

const (
	idEBML          = 0x1A45DFA3
	idSegment       = 0x18538067
	idSeekHead      = 0x114D9B74
	idSeek          = 0x4DBB
	idSeekID        = 0x53AB
	idSeekPosition  = 0x53AC
	idInfo          = 0x1549A966
	idTimecodeScale = 0x2AD7B1
	idDuration      = 0x4489
	idTracks        = 0x1654AE6B
	idTrackEntry    = 0xAE
	idTrackType     = 0x83
	idCodecID       = 0x86
	idLanguage      = 0x22B59C
	idLanguageIETF  = 0x22B59D
	idName          = 0x536E
	idFlagDefault   = 0x88
	idDefaultDur    = 0x23E383
	idVideo         = 0xE0
	idPixelWidth    = 0xB0
	idPixelHeight   = 0xBA
	idColour        = 0x55B0
	idBitsPerChan   = 0x55B2
	idTransfer      = 0x55BA
	idAudio         = 0xE1
	idChannels      = 0x9F
	idBlockAddMap   = 0x41E4
	idBlockAddType  = 0x41E7
	idBlockAddExtra = 0x41ED
	idCluster       = 0x1F43B675
)

type ebml struct {
	r   io.ReadSeeker
	pos int64
}

func (e *ebml) readVint(keepMarker bool) (uint64, int, error) {
	var b [1]byte
	if _, err := io.ReadFull(e.r, b[:]); err != nil {
		return 0, 0, err
	}
	first := b[0]
	n := 1
	for mask := byte(0x80); n <= 8 && first&mask == 0; mask >>= 1 {
		n++
	}
	if n > 8 {
		return 0, 0, errors.New("bad vint")
	}
	v := uint64(first)
	if !keepMarker {
		v &= uint64(0xFF >> n)
	}
	rest := make([]byte, n-1)
	if _, err := io.ReadFull(e.r, rest); err != nil {
		return 0, 0, err
	}
	for _, c := range rest {
		v = v<<8 | uint64(c)
	}
	e.pos += int64(n)
	return v, n, nil
}

// header reads an element ID and size; size -1 = unknown.
func (e *ebml) header() (id uint64, size int64, err error) {
	id, _, err = e.readVint(true)
	if err != nil {
		return
	}
	s, n, err := e.readVint(false)
	if err != nil {
		return
	}
	if s == (uint64(1)<<(7*uint(n)))-1 {
		return id, -1, nil
	}
	return id, int64(s), nil
}

func (e *ebml) bytes(size int64) ([]byte, error) {
	if size < 0 || size > 1<<20 {
		return nil, errors.New("element too big")
	}
	b := make([]byte, size)
	if _, err := io.ReadFull(e.r, b); err != nil {
		return nil, err
	}
	e.pos += size
	return b, nil
}

func (e *ebml) skip(size int64) error {
	p, err := e.r.Seek(size, io.SeekCurrent)
	e.pos = p
	return err
}

func (e *ebml) seek(to int64) error {
	p, err := e.r.Seek(to, io.SeekStart)
	e.pos = p
	return err
}

func beUint(b []byte) uint64 {
	var v uint64
	for _, c := range b {
		v = v<<8 | uint64(c)
	}
	return v
}

func beFloat(b []byte) float64 {
	switch len(b) {
	case 4:
		return float64(math.Float32frombits(binary.BigEndian.Uint32(b)))
	case 8:
		return math.Float64frombits(binary.BigEndian.Uint64(b))
	}
	return 0
}

func probeMKV(f *os.File) (*MediaInfo, error) {
	e := &ebml{r: f}
	id, size, err := e.header()
	if err != nil || id != idEBML {
		return nil, errors.New("not matroska")
	}
	if err := e.skip(size); err != nil {
		return nil, err
	}
	id, size, err = e.header()
	if err != nil || id != idSegment {
		return nil, errors.New("no segment")
	}
	segStart := e.pos
	segEnd := int64(math.MaxInt64)
	if size >= 0 {
		segEnd = segStart + size
	}
	mi := &MediaInfo{}
	scale := 1_000_000.0
	var duration float64
	gotInfo, gotTracks := false, false
	var tracksPos, infoPos int64 = -1, -1

	readInfo := func(end int64) {
		for e.pos < end {
			cid, csize, err := e.header()
			if err != nil || csize < 0 {
				return
			}
			switch cid {
			case idTimecodeScale:
				if b, err := e.bytes(csize); err == nil {
					scale = float64(beUint(b))
				}
			case idDuration:
				if b, err := e.bytes(csize); err == nil {
					duration = beFloat(b)
				}
			default:
				e.skip(csize)
			}
		}
		gotInfo = true
	}

	// Walk the top level until both Info and Tracks are read, or the first Cluster.
	for e.pos < segEnd && !(gotInfo && gotTracks) {
		eid, esize, err := e.header()
		if err != nil {
			break
		}
		start := e.pos
		switch eid {
		case idSeekHead:
			end := start + esize
			for e.pos < end {
				sid, ssize, err := e.header()
				if err != nil || sid != idSeek || ssize < 0 {
					break
				}
				send := e.pos + ssize
				var target uint64
				var p int64 = -1
				for e.pos < send {
					cid, csize, err := e.header()
					if err != nil {
						break
					}
					b, err := e.bytes(csize)
					if err != nil {
						break
					}
					if cid == idSeekID {
						target = beUint(b)
					} else if cid == idSeekPosition {
						p = int64(beUint(b))
					}
				}
				switch target {
				case idTracks:
					tracksPos = segStart + p
				case idInfo:
					infoPos = segStart + p
				}
				e.seek(send)
			}
			e.seek(end)
		case idInfo:
			readInfo(start + esize)
			e.seek(start + esize)
		case idTracks:
			readTracks(e, start+esize, mi)
			gotTracks = true
			e.seek(start + esize)
		case idCluster:
			// Media data starts: anything still missing is elsewhere (SeekHead tells where).
			if !gotTracks && tracksPos > 0 {
				e.seek(tracksPos)
				if tid, tsize, err := e.header(); err == nil && tid == idTracks && tsize > 0 {
					readTracks(e, e.pos+tsize, mi)
					gotTracks = true
				}
			}
			if !gotInfo && infoPos > 0 {
				e.seek(infoPos)
				if iid, isize, err := e.header(); err == nil && iid == idInfo && isize > 0 {
					readInfo(e.pos + isize)
				}
			}
			segEnd = 0
		default:
			if esize < 0 {
				segEnd = 0
				break
			}
			e.seek(start + esize)
		}
	}
	if duration > 0 {
		mi.DurationMs = int64(duration * scale / 1e6)
	}
	return mi, nil
}

func readTracks(e *ebml, end int64, mi *MediaInfo) {
	for e.pos < end {
		id, size, err := e.header()
		if err != nil || size < 0 {
			return
		}
		if id != idTrackEntry {
			e.skip(size)
			continue
		}
		tEnd := e.pos + size
		var ttype int
		var codec, lang, ietf, name string
		def := true
		var w, h, bits, transfer, channels, dv int
		var defDur uint64
		for e.pos < tEnd {
			cid, csize, err := e.header()
			if err != nil || csize < 0 {
				break
			}
			cStart := e.pos
			switch cid {
			case idTrackType, idFlagDefault, idDefaultDur:
				b, _ := e.bytes(csize)
				v := beUint(b)
				switch cid {
				case idTrackType:
					ttype = int(v)
				case idFlagDefault:
					def = v != 0
				default:
					defDur = v
				}
			case idCodecID, idLanguage, idLanguageIETF, idName:
				b, _ := e.bytes(csize)
				s := strings.TrimRight(string(b), "\x00")
				switch cid {
				case idCodecID:
					codec = s
				case idLanguage:
					lang = s
				case idLanguageIETF:
					ietf = s
				default:
					name = s
				}
			case idVideo:
				vEnd := cStart + csize
				for e.pos < vEnd {
					vid, vsize, err := e.header()
					if err != nil || vsize < 0 {
						break
					}
					vStart := e.pos
					switch vid {
					case idPixelWidth:
						b, _ := e.bytes(vsize)
						w = int(beUint(b))
					case idPixelHeight:
						b, _ := e.bytes(vsize)
						h = int(beUint(b))
					case idColour:
						colEnd := vStart + vsize
						for e.pos < colEnd {
							kid, ksize, err := e.header()
							if err != nil || ksize < 0 {
								break
							}
							b, _ := e.bytes(ksize)
							switch kid {
							case idTransfer:
								transfer = int(beUint(b))
							case idBitsPerChan:
								bits = int(beUint(b))
							}
						}
					}
					e.seek(vStart + vsize)
				}
			case idAudio:
				aEnd := cStart + csize
				for e.pos < aEnd {
					aid, asize, err := e.header()
					if err != nil || asize < 0 {
						break
					}
					b, _ := e.bytes(asize)
					if aid == idChannels {
						channels = int(beUint(b))
					}
				}
			case idBlockAddMap:
				mEnd := cStart + csize
				var typ uint64
				var extra []byte
				for e.pos < mEnd {
					mid, msize, err := e.header()
					if err != nil || msize < 0 {
						break
					}
					b, _ := e.bytes(msize)
					if mid == idBlockAddType {
						typ = beUint(b)
					} else if mid == idBlockAddExtra {
						extra = b
					}
				}
				// "dvcC" / "dvvC" / "dvwC": Dolby Vision configuration record.
				if (typ == 0x64766343 || typ == 0x64767643 || typ == 0x64767743) && len(extra) >= 4 {
					dv = int(extra[2]>>1) & 0x7F
				}
			}
			e.seek(cStart + csize)
		}
		if ietf != "" {
			lang = ietf
		}
		if lang == "und" {
			lang = ""
		}
		switch ttype {
		case 1:
			if mi.VideoCodec == "" {
				mi.VideoCodec = mkvVideoCodec(codec)
				mi.Width, mi.Height, mi.BitDepth = w, h, bits
				mi.HDR = transferName(transfer)
				if defDur > 0 {
					mi.FPS = math.Round(1e9/float64(defDur)*1000) / 1000
				}
			}
			if dv > 0 {
				mi.DVProfile = dv
			}
		case 2:
			mi.Audio = append(mi.Audio, Track{Codec: mkvAudioCodec(codec), Lang: lang, Name: name, Channels: channels, Default: def})
		case 17:
			mi.Subs = append(mi.Subs, Track{Codec: mkvSubCodec(codec), Lang: lang, Name: name, Default: def})
		}
		e.seek(tEnd)
	}
}

func transferName(t int) string {
	switch t {
	case 16:
		return "HDR10"
	case 18:
		return "HLG"
	}
	return ""
}

func mkvVideoCodec(c string) string {
	switch {
	case strings.HasPrefix(c, "V_MPEGH/ISO/HEVC"):
		return "HEVC"
	case strings.HasPrefix(c, "V_MPEG4/ISO/AVC"):
		return "H.264"
	case c == "V_AV1":
		return "AV1"
	case c == "V_VP9":
		return "VP9"
	case c == "V_VP8":
		return "VP8"
	case strings.HasPrefix(c, "V_MPEG2"):
		return "MPEG-2"
	case strings.HasPrefix(c, "V_MPEG4"):
		return "MPEG-4"
	}
	return strings.TrimPrefix(c, "V_")
}

func mkvAudioCodec(c string) string {
	switch {
	case c == "A_EAC3":
		return "E-AC3"
	case c == "A_AC3":
		return "AC3"
	case c == "A_TRUEHD":
		return "TrueHD"
	case strings.HasPrefix(c, "A_DTS"):
		return "DTS"
	case strings.HasPrefix(c, "A_AAC"):
		return "AAC"
	case c == "A_OPUS":
		return "Opus"
	case c == "A_FLAC":
		return "FLAC"
	case c == "A_VORBIS":
		return "Vorbis"
	case strings.HasPrefix(c, "A_MPEG/L3"):
		return "MP3"
	case strings.HasPrefix(c, "A_PCM"):
		return "PCM"
	}
	return strings.TrimPrefix(c, "A_")
}

func mkvSubCodec(c string) string {
	switch c {
	case "S_TEXT/UTF8":
		return "SRT"
	case "S_TEXT/ASS", "S_TEXT/SSA", "S_ASS", "S_SSA":
		return "ASS"
	case "S_HDMV/PGS":
		return "PGS"
	case "S_VOBSUB":
		return "VobSub"
	case "S_TEXT/WEBVTT":
		return "WebVTT"
	}
	return strings.TrimPrefix(c, "S_")
}

// ---------------------------------------------------------------------------------------------
// MP4 / MOV

func probeMP4(f *os.File) (*MediaInfo, error) {
	st, err := f.Stat()
	if err != nil {
		return nil, err
	}
	// Find the top-level moov box (at the start, or at the end of files not made "fast start").
	var pos int64
	var moov []byte
	hdr := make([]byte, 16)
	for pos+8 <= st.Size() {
		if _, err := f.ReadAt(hdr[:8], pos); err != nil {
			return nil, err
		}
		size := int64(binary.BigEndian.Uint32(hdr[:4]))
		typ := string(hdr[4:8])
		hl := int64(8)
		if size == 1 {
			if _, err := f.ReadAt(hdr[8:16], pos+8); err != nil {
				return nil, err
			}
			size = int64(binary.BigEndian.Uint64(hdr[8:16]))
			hl = 16
		} else if size == 0 {
			size = st.Size() - pos
		}
		if size < hl {
			return nil, errors.New("bad box")
		}
		if typ == "moov" {
			if size > 32<<20 {
				return nil, errors.New("moov too big")
			}
			moov = make([]byte, size-hl)
			if _, err := f.ReadAt(moov, pos+hl); err != nil {
				return nil, err
			}
			break
		}
		pos += size
	}
	if moov == nil {
		return nil, errors.New("no moov")
	}
	mi := &MediaInfo{}
	eachBox(moov, func(typ string, body []byte) {
		switch typ {
		case "mvhd":
			if len(body) >= 32 {
				if body[0] == 1 {
					ts := binary.BigEndian.Uint32(body[20:24])
					d := binary.BigEndian.Uint64(body[24:32])
					if ts > 0 {
						mi.DurationMs = int64(d * 1000 / uint64(ts))
					}
				} else if len(body) >= 20 {
					ts := binary.BigEndian.Uint32(body[12:16])
					d := binary.BigEndian.Uint32(body[16:20])
					if ts > 0 {
						mi.DurationMs = int64(uint64(d) * 1000 / uint64(ts))
					}
				}
			}
		case "trak":
			mp4Track(body, mi)
		}
	})
	return mi, nil
}

func eachBox(b []byte, fn func(typ string, body []byte)) {
	for len(b) >= 8 {
		size := int(binary.BigEndian.Uint32(b[:4]))
		typ := string(b[4:8])
		hl := 8
		if size == 1 && len(b) >= 16 {
			size = int(binary.BigEndian.Uint64(b[8:16]))
			hl = 16
		} else if size == 0 {
			size = len(b)
		}
		if size < hl || size > len(b) {
			return
		}
		fn(typ, b[hl:size])
		b = b[size:]
	}
}

func findBox(b []byte, path ...string) []byte {
	for _, want := range path {
		var next []byte
		eachBox(b, func(typ string, body []byte) {
			if next == nil && typ == want {
				next = body
			}
		})
		if next == nil {
			return nil
		}
		b = next
	}
	return b
}

func mp4Track(trak []byte, mi *MediaInfo) {
	mdia := findBox(trak, "mdia")
	if mdia == nil {
		return
	}
	hdlr := findBox(mdia, "hdlr")
	if len(hdlr) < 12 {
		return
	}
	handler := string(hdlr[8:12])
	lang := ""
	if mdhd := findBox(mdia, "mdhd"); len(mdhd) >= 24 {
		off := 20
		if mdhd[0] == 1 {
			off = 32
		}
		if len(mdhd) >= off+2 {
			l := binary.BigEndian.Uint16(mdhd[off : off+2])
			code := []byte{byte(l>>10&0x1F) + 0x60, byte(l>>5&0x1F) + 0x60, byte(l&0x1F) + 0x60}
			if s := string(code); s != "und" && code[0] >= 'a' && code[0] <= 'z' {
				lang = s
			}
		}
	}
	stsd := findBox(mdia, "minf", "stbl", "stsd")
	if len(stsd) < 16 {
		return
	}
	// stsd: version/flags (4), entry count (4), then sample entries (boxes).
	var entryType string
	var entry []byte
	eachBox(stsd[8:], func(typ string, body []byte) {
		if entry == nil {
			entryType, entry = typ, body
		}
	})
	if entry == nil {
		return
	}
	switch handler {
	case "vide":
		if mi.VideoCodec != "" || len(entry) < 78 {
			return
		}
		mi.VideoCodec = mp4VideoCodec(entryType)
		mi.Width = int(binary.BigEndian.Uint16(entry[24:26]))
		mi.Height = int(binary.BigEndian.Uint16(entry[26:28]))
		eachBox(entry[78:], func(typ string, body []byte) {
			switch typ {
			case "colr":
				if len(body) >= 10 && string(body[0:4]) == "nclx" {
					mi.HDR = transferName(int(binary.BigEndian.Uint16(body[6:8])))
				}
			case "dvcC", "dvvC", "dvwC":
				if len(body) >= 4 {
					mi.DVProfile = int(body[2]>>1) & 0x7F
				}
			case "hvcC":
				// General profile 2 = Main 10.
				if len(body) >= 2 && body[1]&0x1F == 2 {
					mi.BitDepth = 10
				}
			}
		})
		if entryType == "dvh1" || entryType == "dvhe" || entryType == "dvav" || entryType == "dva1" {
			if mi.DVProfile == 0 {
				mi.DVProfile = 5
			}
		}
	case "soun":
		ch := 0
		if len(entry) >= 18 {
			ch = int(binary.BigEndian.Uint16(entry[16:18]))
		}
		mi.Audio = append(mi.Audio, Track{Codec: mp4AudioCodec(entryType), Lang: lang, Channels: ch})
	case "sbtl", "text", "subt":
		mi.Subs = append(mi.Subs, Track{Codec: mp4SubCodec(entryType), Lang: lang})
	}
}

func mp4VideoCodec(t string) string {
	switch t {
	case "hvc1", "hev1", "dvh1", "dvhe":
		return "HEVC"
	case "avc1", "avc3", "dvav", "dva1":
		return "H.264"
	case "av01":
		return "AV1"
	case "vp09":
		return "VP9"
	case "mp4v":
		return "MPEG-4"
	}
	return t
}

func mp4AudioCodec(t string) string {
	switch t {
	case "mp4a":
		return "AAC"
	case "ac-3":
		return "AC3"
	case "ec-3":
		return "E-AC3"
	case "Opus":
		return "Opus"
	case "fLaC":
		return "FLAC"
	case "dtsc", "dtsh", "dtsl", "dtse":
		return "DTS"
	case "mlpa":
		return "TrueHD"
	case ".mp3":
		return "MP3"
	}
	return t
}

func mp4SubCodec(t string) string {
	switch t {
	case "tx3g":
		return "TX3G"
	case "wvtt":
		return "WebVTT"
	case "stpp":
		return "TTML"
	}
	return t
}

// techFromMedia rebuilds the app's tech tags ("4K|DV|HEVC|ATMOS") from what the headers say,
// keeping what only the file name can tell (HDR10+, Atmos, DTS:X, REMUX).
func techFromMedia(nameTech string, m *MediaInfo) string {
	if m == nil || m.VideoCodec == "" {
		return nameTech
	}
	has := map[string]bool{}
	for _, t := range strings.Split(nameTech, "|") {
		has[t] = true
	}
	var tags []string
	switch {
	case m.Width >= 3200 || m.Height >= 2000:
		tags = append(tags, "4K")
	case m.Width >= 1800 || m.Height >= 1000:
		tags = append(tags, "1080p")
	case m.Width >= 1200 || m.Height >= 700:
		tags = append(tags, "720p")
	}
	switch {
	// Older muxers leave out the Dolby Vision record, so the name counts too.
	case m.DVProfile > 0 || has["DV"]:
		tags = append(tags, "DV")
	case m.HDR == "HDR10" && has["HDR10+"]:
		tags = append(tags, "HDR10+")
	case m.HDR != "":
		tags = append(tags, m.HDR)
	}
	switch m.VideoCodec {
	case "AV1":
		tags = append(tags, "AV1")
	case "HEVC":
		tags = append(tags, "HEVC")
	}
	audio := ""
	for _, a := range m.Audio {
		if a.Codec == "TrueHD" || a.Codec == "DTS" {
			audio = a.Codec
			break
		}
	}
	switch {
	case has["ATMOS"]:
		tags = append(tags, "ATMOS")
	case has["DTS:X"]:
		tags = append(tags, "DTS:X")
	case audio != "":
		tags = append(tags, audio)
	case has["TrueHD"]:
		tags = append(tags, "TrueHD")
	case has["DTS"]:
		tags = append(tags, "DTS")
	}
	if has["REMUX"] {
		tags = append(tags, "REMUX")
	}
	return strings.Join(tags, "|")
}
