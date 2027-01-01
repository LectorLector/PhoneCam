package main

import (
	"bytes"
	"errors"
	"image"
	"image/jpeg"
	"math"
	"sync"
	"time"
)

// Settings are owned by the computer and mirrored to the phone in every reply.
type Settings struct {
	Version int     `json:"version"`
	Facing  string  `json:"facing"` // environment | user
	Device  string  `json:"device"` // specific lens, empty = by facing
	Height  int     `json:"height"` // 720 | 1080
	FPS     int     `json:"fps"`
	Quality int     `json:"quality"` // 40..95
	Zoom    float64 `json:"zoom"`
	Rotate  int     `json:"rotate"` // 0, 90, 180, 270
	Mirror  bool    `json:"mirror"`
	Fill    bool    `json:"fill"` // crop to fill 16:9 instead of black bars
	Torch   bool    `json:"torch"`
	Paused  bool    `json:"paused"`
}

func defaultSettings() Settings {
	return Settings{Version: 1, Facing: "environment", Height: 720, FPS: 30, Quality: 80, Zoom: 1}
}

func (s *Settings) sanitize() {
	if s.Facing != "user" {
		s.Facing = "environment"
	}
	if s.Height != 1080 {
		s.Height = 720
	}
	if s.FPS != 60 && s.FPS != 15 {
		s.FPS = 30
	}
	s.Quality = min(max(s.Quality, 40), 95)
	if !(s.Zoom >= 0.1 && s.Zoom <= 100) { // also catches NaN
		s.Zoom = 1
	}
	s.Rotate = ((s.Rotate/90)%4 + 4) % 4 * 90
	if len(s.Device) > 300 {
		s.Device = ""
	}
}

// Caps describes what the connected phone can do.
type Caps struct {
	Name    string   `json:"name"`
	Cameras []Camera `json:"cameras"`
	ZoomMin float64  `json:"zoomMin"`
	ZoomMax float64  `json:"zoomMax"`
	Torch   bool     `json:"torch"`
	Hidden  bool     `json:"hidden"`
	Current string   `json:"current"`
}

type Camera struct {
	ID     string `json:"id"`
	Label  string `json:"label"`
	Facing string `json:"facing"`
}

var errTaken = errors.New("another phone is connected")
var errUnknown = errors.New("say hello first")
var errBadFrame = errors.New("bad frame")

const staleAfter = 2500 * time.Millisecond

// Hub holds the one active phone session and the newest picture.
type Hub struct {
	cam Cam

	mu       sync.Mutex
	settings Settings
	session  string
	via      string
	caps     Caps
	seen     time.Time // last contact of any kind
	frameAt  time.Time // last picture
	jpg      []byte
	jpgNo    uint64
	notify   chan struct{}
	stamps   []time.Time
	sizes    []int

	showMu  sync.Mutex // orders writes to the virtual camera
	shown   uint64
	shownBy string

	waiting, paused *image.YCbCr
}

// Cam is the virtual camera output.
type Cam interface {
	InUse() bool
	Show(*image.YCbCr) error
}

func newHub(cam Cam, s Settings) *Hub {
	h := &Hub{cam: cam, settings: s, notify: make(chan struct{})}
	h.waiting = mustJPEG("assets/waiting.jpg")
	h.paused = mustJPEG("assets/paused.jpg")
	return h
}

func (h *Hub) hello(session, via string, caps Caps) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.session != session {
		h.settings.Device = "" // lens ids belong to one phone
		h.settings.Zoom = 1
		h.settings.Torch = false
		h.settings.Paused = false
		h.settings.Version++
		h.stamps, h.sizes = nil, nil
	}
	h.session, h.via, h.caps = session, via, caps
	h.seen = time.Now()
}

func (h *Hub) bye(session string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.session == session {
		h.session, h.seen, h.frameAt = "", time.Time{}, time.Time{}
	}
}

func (h *Hub) setHidden(session string, hidden bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.session == session {
		h.caps.Hidden = hidden
	}
}

func (h *Hub) touch(session string) (Settings, error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.session == "" { // we restarted, or this phone said goodbye
		return h.settings, errUnknown
	}
	if h.session != session {
		return h.settings, errTaken
	}
	h.seen = time.Now()
	return h.settings, nil
}

func (h *Hub) update(f func(*Settings)) Settings {
	h.mu.Lock()
	defer h.mu.Unlock()
	v := h.settings.Version
	f(&h.settings)
	h.settings.sanitize()
	h.settings.Version = v + 1
	return h.settings
}

// frame takes one JPEG from the phone. It returns once the picture has been
// delivered, which is what paces the phone.
func (h *Hub) frame(session string, seq uint64, data []byte) (Settings, error) {
	s, err := h.touch(session)
	if err != nil {
		return s, err
	}
	cfg, err := jpeg.DecodeConfig(bytes.NewReader(data))
	if err != nil || cfg.Width > 1920 || cfg.Height > 1080 || cfg.Width < 16 || cfg.Height < 16 {
		return s, errBadFrame
	}
	if s.Paused {
		return s, nil
	}

	now := time.Now()
	h.mu.Lock()
	h.frameAt = now
	h.jpg = data
	h.jpgNo++
	close(h.notify)
	h.notify = make(chan struct{})
	h.stamps = append(h.stamps, now)
	h.sizes = append(h.sizes, len(data))
	for len(h.stamps) > 0 && now.Sub(h.stamps[0]) > 2*time.Second {
		h.stamps, h.sizes = h.stamps[1:], h.sizes[1:]
	}
	h.mu.Unlock()

	if !h.cam.InUse() {
		return s, nil // nobody is watching, so skip the decoding work
	}
	img, err := jpeg.Decode(bytes.NewReader(data))
	if err != nil {
		return s, errBadFrame
	}
	ycc, ok := img.(*image.YCbCr)
	if !ok {
		return s, errBadFrame
	}
	h.showMu.Lock()
	defer h.showMu.Unlock()
	if h.shownBy == session && seq <= h.shown {
		return s, nil // a newer picture overtook this one
	}
	h.shownBy, h.shown = session, seq
	h.cam.Show(ycc)
	return s, nil
}

// idleLoop keeps a still picture on the camera while no phone is sending.
func (h *Hub) idleLoop() {
	for range time.Tick(300 * time.Millisecond) {
		if !h.cam.InUse() {
			continue
		}
		h.mu.Lock()
		paused := h.settings.Paused && time.Since(h.seen) < staleAfter
		live := time.Since(h.frameAt) < staleAfter && !paused
		h.mu.Unlock()
		if live {
			continue
		}
		img := h.waiting
		if paused {
			img = h.paused
		}
		h.showMu.Lock()
		h.cam.Show(img)
		h.showMu.Unlock()
	}
}

type Status struct {
	Connected bool     `json:"connected"`
	Live      bool     `json:"live"`
	Via       string   `json:"via"`
	Caps      Caps     `json:"caps"`
	FPS       float64  `json:"fps"`
	Mbps      float64  `json:"mbps"`
	InUse     bool     `json:"inUse"`
	Settings  Settings `json:"settings"`
}

func (h *Hub) status() Status {
	inUse := h.cam.InUse()
	h.mu.Lock()
	defer h.mu.Unlock()
	st := Status{InUse: inUse, Settings: h.settings, Via: h.via, Caps: h.caps}
	st.Connected = h.session != "" && time.Since(h.seen) < 2*staleAfter
	st.Live = st.Connected && !h.settings.Paused && time.Since(h.frameAt) < staleAfter
	if n := len(h.stamps); st.Live && n > 1 {
		if d := h.stamps[n-1].Sub(h.stamps[0]).Seconds(); d > 0 {
			total := 0
			for _, b := range h.sizes[1:] {
				total += b
			}
			st.FPS = math.Round(float64(n-1)/d*10) / 10
			st.Mbps = math.Round(float64(total)*8/d/1e5) / 10
		}
	}
	return st
}

// next waits up to a second for a picture newer than after.
func (h *Hub) next(after uint64) ([]byte, uint64) {
	deadline := time.After(time.Second)
	for {
		h.mu.Lock()
		data, no, ch := h.jpg, h.jpgNo, h.notify
		h.mu.Unlock()
		if no > after {
			return data, no
		}
		select {
		case <-ch:
		case <-deadline:
			return nil, no
		}
	}
}
