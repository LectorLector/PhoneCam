package main

import (
	"bytes"
	"crypto/rand"
	"crypto/subtle"
	"crypto/tls"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

//go:embed web assets
var files embed.FS

func mustJPEG(name string) *image.YCbCr {
	b, err := files.ReadFile(name)
	if err != nil {
		panic(err)
	}
	img, err := jpeg.Decode(bytes.NewReader(b))
	if err != nil {
		panic(err)
	}
	return img.(*image.YCbCr)
}

// Config survives restarts.
type Config struct {
	Key      string   `json:"key"` // pairing key carried in the QR code
	USB      bool     `json:"usb"` // look for phones with adb
	Settings Settings `json:"settings"`
}

type App struct {
	dir   string
	hub   *Hub
	adb   *ADB
	uiKey string
	certs *certStore

	mu     sync.Mutex
	cfg    Config
	lanErr string
	lanOn  bool
	busy   string // long-running action shown in the window
	note   string // last error shown in the window
}

func randomKey(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

func newApp(dir string) (*App, error) {
	a := &App{dir: dir, uiKey: randomKey(16)}
	if b, err := os.ReadFile(filepath.Join(dir, "config.json")); err == nil {
		json.Unmarshal(b, &a.cfg)
	}
	if len(a.cfg.Key) < 16 {
		a.cfg.Key = randomKey(8)
	}
	if a.cfg.Settings.Version == 0 {
		a.cfg.Settings = defaultSettings()
	}
	s := a.cfg.Settings
	s.Paused, s.Torch, s.Device, s.Zoom = false, false, "", 1
	s.Version = int(time.Now().UnixMilli()) // phones ignore versions older than the one they have
	s.sanitize()
	a.hub = newHub(newCam(), s)
	a.save()
	certs, err := openCerts(dir)
	if err != nil {
		return nil, err
	}
	a.certs = certs

	ui, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", uiPort))
	if err != nil {
		return nil, err
	}
	usb, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", usbPort))
	if err != nil {
		return nil, err
	}
	go serve(a.uiHandler()).Serve(ui)
	go serve(a.phoneHandler(true)).Serve(usb)
	go a.hub.idleLoop()

	a.adb = newADB(a)
	go a.adb.loop()
	if st := systemStatus(); st.Driver && st.Firewall {
		a.startLAN()
	}
	return a, nil
}

func serve(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute,
		ErrorLog: log.New(io.Discard, "", 0)}
}

// startLAN opens the port phones use. It waits until the firewall rule exists,
// because Windows would otherwise ask, and a "no" there blocks us for good.
func (a *App) startLAN() {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.lanOn {
		return
	}
	ln, err := net.Listen("tcp4", fmt.Sprintf(":%d", lanPort))
	if err != nil {
		a.lanErr = err.Error()
		return
	}
	a.lanOn, a.lanErr = true, ""
	srv := serve(a.phoneHandler(false))
	srv.TLSConfig = &tls.Config{GetCertificate: a.certs.get, MinVersion: tls.VersionTLS12}
	go srv.ServeTLS(ln, "", "")
}

func (a *App) close() {
	a.save()
	a.adb.stop()
}

func (a *App) save() {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.cfg.Settings = a.hub.status().Settings
	b, _ := json.MarshalIndent(a.cfg, "", "  ")
	if err := os.WriteFile(filepath.Join(a.dir, "config.json"), b, 0o600); err != nil {
		log.Print(err)
	}
}

func (a *App) uiURL() string  { return fmt.Sprintf("http://127.0.0.1:%d/%s/", uiPort, a.uiKey) }
func (a *App) usbURL() string { return fmt.Sprintf("http://127.0.0.1:%d/?k=%s", lanPort, a.cfg.Key) }
func (a *App) lanURL(ip string) string {
	return fmt.Sprintf("https://%s:%d/?k=%s&p=%s", ip, lanPort, a.cfg.Key, a.certs.pin)
}

// appURL is where phones get the app. It is a normal download page, so no certificate warning gets in the way.
const appURL = "https://github.com/LectorLector/PhoneCam/releases/latest/download/PhoneCam.apk"

func sendArt(w http.ResponseWriter, r *http.Request) {
	types := map[string]string{".woff2": "font/woff2", ".webp": "image/webp", ".js": "text/javascript; charset=utf-8"}
	name := r.PathValue("name")
	if t := types[filepath.Ext(name)]; t != "" {
		sendFile(w, "web/a/"+name, t)
		return
	}
	http.NotFound(w, r)
}

// sendQR draws one pixel per module and no margin. The window enlarges it by a whole number of
// screen pixels: uneven modules are what cameras fail on.
func sendQR(w http.ResponseWriter, text string) {
	q, err := qrcode.New(text, qrcode.Low)
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	q.DisableBorder = true
	bits := q.Bitmap()
	img := image.NewNRGBA(image.Rect(0, 0, len(bits), len(bits)))
	for y, row := range bits {
		for x, dark := range row {
			if dark {
				img.SetNRGBA(x, y, color.NRGBA{0x10, 0x18, 0x2c, 0xff})
			}
		}
	}
	w.Header().Set("Content-Type", "image/png")
	png.Encode(w, img)
}

// ---- phone side ----

func (a *App) phoneHandler(usb bool) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		sendFile(w, "web/phone.html", "text/html; charset=utf-8")
	})
	mux.HandleFunc("GET /a/{name}", sendArt)
	mux.HandleFunc("GET /icon.png", func(w http.ResponseWriter, r *http.Request) { sendFile(w, "assets/icon.png", "image/png") })

	api := func(pattern string, limit int64, f func(session string, body []byte, r *http.Request) (Settings, error)) {
		mux.HandleFunc(pattern, func(w http.ResponseWriter, r *http.Request) {
			if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Key")), []byte(a.cfg.Key)) != 1 {
				http.Error(w, "key", http.StatusForbidden)
				return
			}
			session := r.Header.Get("X-Session")
			if len(session) < 8 || len(session) > 64 {
				http.Error(w, "session", http.StatusBadRequest)
				return
			}
			body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
			if err != nil {
				http.Error(w, "body", http.StatusBadRequest)
				return
			}
			s, err := f(session, body, r)
			switch {
			case errors.Is(err, errTaken):
				http.Error(w, "taken", http.StatusConflict)
			case errors.Is(err, errUnknown):
				http.Error(w, "hello", http.StatusGone)
			case err != nil:
				http.Error(w, err.Error(), http.StatusBadRequest)
			default:
				sendJSON(w, s)
			}
		})
	}
	api("POST /hello", 64<<10, func(ses string, body []byte, r *http.Request) (Settings, error) {
		var c Caps
		if err := json.Unmarshal(body, &c); err != nil {
			return Settings{}, err
		}
		via := "usb"
		if !usb {
			via = "wifi"
			if la, ok := r.Context().Value(http.LocalAddrContextKey).(*net.TCPAddr); ok && addressKind(la.IP) == "usb" {
				via = "usb"
			}
		}
		// A page that is only refreshing its details must not take over again.
		if r.Header.Get("X-Update") == "1" {
			if _, err := a.hub.touch(ses); err != nil {
				return Settings{}, err
			}
		}
		a.hub.hello(ses, via, c)
		return a.hub.touch(ses)
	})
	api("POST /poll", 1<<10, func(ses string, _ []byte, _ *http.Request) (Settings, error) { return a.hub.touch(ses) })
	api("POST /visible", 1<<10, func(ses string, body []byte, _ *http.Request) (Settings, error) {
		a.hub.setHidden(ses, string(body) == "0")
		return a.hub.touch(ses)
	})
	api("POST /bye", 1<<10, func(ses string, _ []byte, _ *http.Request) (Settings, error) {
		a.hub.bye(ses)
		return Settings{}, nil
	})
	api("POST /settings", 8<<10, func(ses string, body []byte, _ *http.Request) (Settings, error) {
		if _, err := a.hub.touch(ses); err != nil {
			return Settings{}, err
		}
		return a.patch(body)
	})
	api("POST /frame", 4<<20, func(ses string, body []byte, r *http.Request) (Settings, error) {
		seq, err := strconv.ParseUint(r.Header.Get("X-Seq"), 10, 64)
		if err != nil {
			return Settings{}, errBadFrame
		}
		return a.hub.frame(ses, seq, body)
	})
	return mux
}

func (a *App) patch(body []byte) (Settings, error) {
	var bad error
	s := a.hub.update(func(s *Settings) {
		next := *s
		if bad = json.Unmarshal(body, &next); bad == nil {
			*s = next
		}
	})
	return s, bad
}

func sendJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	json.NewEncoder(w).Encode(v)
}

func sendFile(w http.ResponseWriter, name, ctype string) {
	b, err := files.ReadFile(name)
	if err != nil {
		http.Error(w, "missing", http.StatusNotFound)
		return
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Referrer-Policy", "no-referrer")
	w.Write(b)
}

// ---- desktop window ----

func (a *App) uiHandler() http.Handler {
	mux := http.NewServeMux()
	p := "/" + a.uiKey // unguessable, so other local pages cannot reach the picture
	mux.HandleFunc("GET "+p+"/{$}", func(w http.ResponseWriter, r *http.Request) { sendFile(w, "web/ui.html", "text/html; charset=utf-8") })
	mux.HandleFunc("GET "+p+"/a/{name}", sendArt)
	mux.HandleFunc("GET "+p+"/qr-app", func(w http.ResponseWriter, r *http.Request) { sendQR(w, appURL) })
	mux.HandleFunc("GET "+p+"/state", func(w http.ResponseWriter, r *http.Request) {
		a.mu.Lock()
		m := map[string]any{"lanOn": a.lanOn, "lanErr": a.lanErr, "busy": a.busy, "note": a.note, "usb": a.cfg.USB, "version": version}
		a.mu.Unlock()
		m["hub"] = a.hub.status()
		m["system"] = systemStatus()
		m["addresses"] = addresses()
		m["adb"] = a.adb.status()
		sendJSON(w, m)
	})
	mux.HandleFunc("GET "+p+"/frame", func(w http.ResponseWriter, r *http.Request) {
		after, _ := strconv.ParseUint(r.URL.Query().Get("after"), 10, 64)
		b, no := a.hub.next(after)
		w.Header().Set("X-No", strconv.FormatUint(no, 10))
		w.Header().Set("Cache-Control", "no-store")
		if b == nil {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		w.Header().Set("Content-Type", "image/jpeg")
		w.Write(b)
	})
	mux.HandleFunc("GET "+p+"/qr", func(w http.ResponseWriter, r *http.Request) {
		ip := net.ParseIP(r.URL.Query().Get("ip"))
		if ip == nil {
			http.Error(w, "ip", http.StatusBadRequest)
			return
		}
		sendQR(w, a.lanURL(ip.String()))
	})
	mux.HandleFunc("POST "+p+"/settings", func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(io.LimitReader(r.Body, 8<<10))
		s, err := a.patch(b)
		if err != nil {
			http.Error(w, err.Error(), 400)
			return
		}
		sendJSON(w, s)
	})
	mux.HandleFunc("POST "+p+"/do/{action}", func(w http.ResponseWriter, r *http.Request) {
		switch r.PathValue("action") {
		case "setup":
			a.run("正在安裝，請在跳出的視窗按「是」", func() error {
				if err := elevate("--setup", a.dir); err != nil {
					return err
				}
				a.startLAN()
				return nil
			})
		case "remove":
			a.run("正在移除", func() error { return elevate("--remove", a.dir) })
		case "skip":
			a.startLAN()
		case "usb":
			a.mu.Lock()
			a.cfg.USB = true
			a.mu.Unlock()
			a.save()
		case "get-adb":
			a.run("正在從 Google 下載 USB 工具", a.adb.download)
		case "put-app":
			a.run("正在把 App 裝到手機，手機可能會問你要不要允許", a.adb.install)
		case "usb-open":
			a.run("", a.adb.openPage)
		default:
			http.NotFound(w, r)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	return mux
}

func (a *App) run(busy string, f func() error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.busy != "" {
		return
	}
	a.busy, a.note = busy, ""
	go func() {
		err := f()
		a.mu.Lock()
		defer a.mu.Unlock()
		a.busy = ""
		if err != nil {
			log.Print(err)
			a.note = err.Error()
		}
	}()
}
