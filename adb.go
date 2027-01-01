package main

import (
	"archive/zip"
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// ADB forwards the phone's own localhost to this program over the USB cable.
// Browsers trust localhost, so this route shows no certificate warning.
type ADB struct {
	app *App

	mu      sync.Mutex
	path    string
	state   string // none | unauthorized | ready | error
	ready   map[string]bool
	hasApp  map[string]bool // phones that have our app, in this version
	started bool            // we launched the adb server, so we also stop it
}

const toolsURL = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"

func newADB(a *App) *ADB {
	return &ADB{app: a, state: "none", ready: map[string]bool{}, hasApp: map[string]bool{}}
}

func (d *ADB) find() string {
	exe := "adb" + exeSuffix
	for _, p := range []string{
		filepath.Join(d.app.dir, "platform-tools", exe),
		filepath.Join(os.Getenv("LOCALAPPDATA"), "Android", "Sdk", "platform-tools", exe),
	} {
		if st, err := os.Stat(p); err == nil && !st.IsDir() {
			return p
		}
	}
	p, _ := exec.LookPath("adb")
	return p
}

func (d *ADB) cmd(args ...string) (string, error) { return d.run(15*time.Second, args...) }

func (d *ADB) run(limit time.Duration, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	c := exec.CommandContext(ctx, d.path, args...)
	c.WaitDelay = 2 * time.Second // the adb server inherits our pipe and would hold it open
	hideWindow(c)
	out, err := c.CombinedOutput()
	if errors.Is(err, exec.ErrWaitDelay) {
		err = nil
	}
	return string(out), err
}

func (d *ADB) loop() {
	for ; ; time.Sleep(2 * time.Second) {
		d.app.mu.Lock()
		on := d.app.cfg.USB
		d.app.mu.Unlock()
		if on {
			d.check()
		}
	}
}

func (d *ADB) check() {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.path = d.find(); d.path == "" {
		d.state = "none"
		return
	}
	if !d.started {
		if c, err := net.DialTimeout("tcp", "127.0.0.1:5037", 300*time.Millisecond); err == nil {
			c.Close()
		} else {
			d.started = true
		}
	}
	out, err := d.cmd("devices")
	if err != nil {
		d.state = "error"
		return
	}
	devs := parseDevices(out)
	d.state = "none"
	for serial := range d.ready {
		if devs[serial] != "device" {
			delete(d.ready, serial)
		}
	}
	for serial, st := range devs {
		if st != "device" {
			if d.state == "none" {
				d.state = "unauthorized"
			}
			continue
		}
		if !d.ready[serial] {
			if _, err := d.cmd("-s", serial, "reverse", fmt.Sprintf("tcp:%d", lanPort), fmt.Sprintf("tcp:%d", usbPort)); err != nil {
				d.state = "error"
				continue
			}
			d.ready[serial] = true
			d.hasApp[serial] = d.installed(serial)
			d.open(serial)
		}
		d.state = "ready"
	}
}

func parseDevices(out string) map[string]string {
	m := map[string]string{}
	for _, l := range strings.Split(out, "\n") {
		f := strings.Fields(l)
		// Wireless debugging devices look like ip:port; only cables count here.
		if len(f) == 2 && !strings.HasPrefix(l, "*") && !strings.Contains(f[0], ":") && !strings.Contains(f[0], "._tcp") {
			m[f[0]] = f[1]
		}
	}
	return m
}

// open shows our app on the phone, or the web page when the app is not there.
func (d *ADB) open(serial string) error {
	args := []string{"-s", serial, "shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", "'" + d.app.usbURL() + "'"}
	if d.hasApp[serial] {
		args = []string{"-s", serial, "shell", "am", "start", "-n", appID + "/.MainActivity", "-d", "'" + d.app.usbURL() + "'"}
	}
	_, err := d.cmd(args...)
	return err
}

const appID = "com.lector.phonecam"

func (d *ADB) installed(serial string) bool {
	out, err := d.cmd("-s", serial, "shell", "dumpsys", "package", appID)
	m := versionCode.FindStringSubmatch(out)
	if err != nil || m == nil {
		return false
	}
	n, _ := strconv.Atoi(m[1])
	return n >= appCode
}

var versionCode = regexp.MustCompile(`versionCode=(\d+)`)

// install puts the bundled app on every connected phone and opens it.
func (d *ADB) install() error {
	d.mu.Lock()
	defer d.mu.Unlock()
	if len(d.ready) == 0 {
		return errors.New("還沒偵測到手機")
	}
	b, err := files.ReadFile("assets/PhoneCam.apk")
	if err != nil {
		return errors.New("這個版本沒有附上 App，請改用「裝 App」那一頁的 QR code")
	}
	file := filepath.Join(d.app.dir, "PhoneCam.apk")
	if err := os.WriteFile(file, b, 0o600); err != nil {
		return err
	}
	defer os.Remove(file)
	for s := range d.ready {
		out, err := d.run(2*time.Minute, "-s", s, "install", "-r", file)
		if err != nil || !strings.Contains(out, "Success") {
			log.Print(out)
			if strings.Contains(out, "UPDATE_INCOMPATIBLE") {
				return errors.New("手機上有另一個來源的「手機鏡頭」，請先在手機上移除它")
			}
			return errors.New("App 沒裝成功。請把手機解鎖，看到詢問時按允許，再試一次")
		}
		d.hasApp[s] = true
		if err := d.open(s); err != nil {
			return errors.New("App 裝好了，請在手機上打開「手機鏡頭」")
		}
	}
	return nil
}

func (d *ADB) openPage() error {
	d.mu.Lock()
	defer d.mu.Unlock()
	if len(d.ready) == 0 {
		return errors.New("還沒偵測到手機")
	}
	for s := range d.ready {
		if err := d.open(s); err != nil {
			return errors.New("無法在手機上開啟頁面，請確認手機已解鎖")
		}
	}
	return nil
}

func (d *ADB) status() map[string]any {
	// check() can hold the lock for seconds, so never make the window wait.
	if !d.mu.TryLock() {
		return map[string]any{"state": "checking"}
	}
	defer d.mu.Unlock()
	if d.path == "" {
		d.path = d.find()
	}
	app := len(d.ready) > 0
	for s := range d.ready {
		app = app && d.hasApp[s]
	}
	return map[string]any{"state": d.state, "tool": d.path != "", "app": app}
}

func (d *ADB) stop() {
	d.mu.Lock()
	defer d.mu.Unlock()
	for s := range d.ready {
		d.cmd("-s", s, "reverse", "--remove", fmt.Sprintf("tcp:%d", lanPort))
	}
	if d.started && d.path != "" {
		d.cmd("kill-server")
	}
}

func (d *ADB) download() error {
	c := http.Client{Timeout: 3 * time.Minute}
	r, err := c.Get(toolsURL)
	if err != nil {
		return errors.New("下載失敗，請檢查網路後再試")
	}
	defer r.Body.Close()
	b, err := io.ReadAll(io.LimitReader(r.Body, 64<<20))
	if err != nil || r.StatusCode != 200 {
		return errors.New("下載失敗，請稍後再試")
	}
	return unpackTools(b, filepath.Join(d.app.dir, "platform-tools"))
}

func unpackTools(b []byte, dir string) error {
	z, err := zip.NewReader(bytes.NewReader(b), int64(len(b)))
	if err != nil {
		return errors.New("下載的檔案不完整，請再試一次")
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	want := map[string]bool{"platform-tools/AdbWinApi.dll": true, "platform-tools/AdbWinUsbApi.dll": true, "platform-tools/NOTICE.txt": true, "platform-tools/adb.exe": true}
	for _, f := range z.File {
		if !want[f.Name] {
			continue
		}
		rc, err := f.Open()
		if err != nil {
			return err
		}
		data, err := io.ReadAll(rc)
		rc.Close()
		if err != nil {
			return err
		}
		if err := os.WriteFile(filepath.Join(dir, filepath.Base(f.Name)), data, 0o700); err != nil {
			return err
		}
		delete(want, f.Name)
	}
	if want["platform-tools/adb.exe"] {
		return errors.New("下載的檔案裡沒有 adb")
	}
	return nil
}
