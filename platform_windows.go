package main

import (
	"errors"
	"fmt"
	"image"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	webview2 "github.com/jchv/go-webview2"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const exeSuffix = ".exe"

func hideWindow(c *exec.Cmd) {
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
}

// ---- window ----

func utf16(s string) *uint16 { p, _ := windows.UTF16PtrFromString(s); return p }

func fatalBox(s string) {
	windows.MessageBox(0, utf16(s), utf16(appTitle), windows.MB_ICONERROR)
	os.Exit(1)
}

var (
	user32      = windows.NewLazySystemDLL("user32.dll")
	findWindow  = user32.NewProc("FindWindowW")
	foreground  = user32.NewProc("SetForegroundWindow")
	showWindow  = user32.NewProc("ShowWindow")
	systemDPI   = user32.NewProc("GetDpiForSystem")
	shell32     = windows.NewLazySystemDLL("shell32.dll")
	shellExecEx = shell32.NewProc("ShellExecuteExW")
)

// focusExisting brings an already running copy to the front.
func focusExisting() bool {
	_, err := windows.CreateMutex(nil, false, utf16("PhoneCam_SingleInstance"))
	if !errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
		return false
	}
	if h, _, _ := findWindow.Call(0, uintptr(unsafe.Pointer(utf16(appTitle)))); h != 0 {
		const swRestore = 9
		showWindow.Call(h, swRestore)
		foreground.Call(h)
	}
	return true
}

func runWindow(a *App) {
	scale := 1.0
	if systemDPI.Find() == nil {
		if dpi, _, _ := systemDPI.Call(); dpi > 0 {
			scale = float64(dpi) / 96
		}
	}
	w := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		DataPath:  filepath.Join(a.dir, "webview"),
		WindowOptions: webview2.WindowOptions{
			Title: appTitle, Width: uint(1060 * scale), Height: uint(690 * scale), IconId: 1, Center: true,
		},
	})
	if w == nil { // WebView2 runtime missing: use the default browser instead
		windows.ShellExecute(0, utf16("open"), utf16(a.uiURL()), nil, nil, windows.SW_SHOWNORMAL)
		windows.MessageBox(0, utf16("操作畫面已在瀏覽器開啟。\n用完之後，按「確定」結束程式。"), utf16(appTitle), windows.MB_ICONINFORMATION)
		return
	}
	defer w.Destroy()
	w.SetSize(int(820*scale), int(560*scale), webview2.HintMin)
	w.Navigate(a.uiURL())
	w.Run()
}

// ---- one-time setup ----

const (
	regPath  = `SOFTWARE\PhoneCam`
	clsid64  = `{8A1F6B2E-47D3-4C59-9B0E-6D21C4F70010}`
	clsid32  = `{8A1F6B2E-47D3-4C59-9B0E-6D21C4F70020}`
	ruleName = "PhoneCam"
)

func systemStatus() System {
	exe, _ := os.Executable()
	return System{Driver: driverFile(clsid64) && driverFile(clsid32), Firewall: strings.EqualFold(firewallExe(), exe)}
}

func driverFile(clsid string) bool {
	access := uint32(registry.QUERY_VALUE)
	if clsid == clsid32 {
		access |= registry.WOW64_32KEY
	}
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `SOFTWARE\Classes\CLSID\`+clsid+`\InprocServer32`, access)
	if err != nil {
		return false
	}
	defer k.Close()
	p, _, err := k.GetStringValue("")
	if err != nil {
		return false
	}
	_, err = os.Stat(p)
	return err == nil
}

func firewallExe() string {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, regPath, registry.QUERY_VALUE)
	if err != nil {
		return ""
	}
	defer k.Close()
	s, _, _ := k.GetStringValue("FirewallExe")
	return s
}

func system(exe string, args ...string) error {
	dir, err := windows.GetSystemDirectory()
	if err != nil {
		return err
	}
	c := exec.Command(filepath.Join(dir, exe), args...)
	hideWindow(c)
	if out, err := c.CombinedOutput(); err != nil {
		return fmt.Errorf("%s: %v %s", exe, err, strings.TrimSpace(string(out)))
	}
	return nil
}

func driverDir() (string, error) {
	pf, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, 0)
	return filepath.Join(pf, "PhoneCam"), err
}

// registrars lists each driver file with the regsvr32 of matching bitness.
var registrars = []struct{ dll, regsvr string }{
	{"PhoneCam64.dll", `regsvr32.exe`},
	{"PhoneCam32.dll", `..\SysWOW64\regsvr32.exe`},
}

// sweep deletes copies that were in use, and so only renamed, during an update.
func sweep(dir string) {
	old, _ := filepath.Glob(filepath.Join(dir, "PhoneCam*.dll.old*"))
	for _, f := range old {
		os.Remove(f)
	}
}

func installSystem() error {
	dir, err := driverDir()
	if err != nil {
		return err
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return fmt.Errorf("無法建立 %s：%w", dir, err)
	}
	defer sweep(dir)
	for _, r := range registrars {
		data, err := files.ReadFile("assets/" + r.dll)
		if err != nil {
			return err
		}
		dst := filepath.Join(dir, r.dll)
		if old, err := os.ReadFile(dst); err != nil || string(old) != string(data) {
			if err == nil { // may be loaded by a running app; a loaded DLL can still be renamed
				os.Rename(dst, fmt.Sprintf("%s.old%d", dst, time.Now().Unix()))
			}
			if err := os.WriteFile(dst, data, 0o644); err != nil {
				return fmt.Errorf("無法寫入虛擬鏡頭：%w", err)
			}
		}
		if err := system(r.regsvr, "/s", dst); err != nil {
			return fmt.Errorf("無法註冊虛擬鏡頭：%w", err)
		}
	}

	exe, err := os.Executable()
	if err != nil {
		return err
	}
	clearRules(exe)
	// USB tethering shows up as a public network, hence every profile; only
	// devices on the same local network get through.
	if err := system("netsh.exe", "advfirewall", "firewall", "add", "rule", "name="+ruleName, "dir=in", "action=allow",
		"program="+exe, "protocol=TCP", fmt.Sprintf("localport=%d", lanPort), "remoteip=localsubnet", "profile=any"); err != nil {
		return fmt.Errorf("無法設定防火牆：%w", err)
	}
	k, _, err := registry.CreateKey(registry.LOCAL_MACHINE, regPath, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	return k.SetStringValue("FirewallExe", exe)
}

func clearRules(exe string) {
	system("netsh.exe", "advfirewall", "firewall", "delete", "rule", "name="+ruleName)
	// Also drops a "block" rule left by an earlier Windows prompt for this file.
	system("netsh.exe", "advfirewall", "firewall", "delete", "rule", "name=all", "dir=in", "program="+exe)
}

func removeSystem() error {
	dir, err := driverDir()
	if err != nil {
		return err
	}
	var first error
	for _, r := range registrars {
		dst := filepath.Join(dir, r.dll)
		if _, err := os.Stat(dst); err != nil {
			continue
		}
		if err := system(r.regsvr, "/s", "/u", dst); err != nil && first == nil {
			first = fmt.Errorf("無法移除虛擬鏡頭：%w", err)
		}
		if os.Remove(dst) != nil { // still loaded by some app: delete at next restart
			windows.MoveFileEx(utf16(dst), nil, windows.MOVEFILE_DELAY_UNTIL_REBOOT)
		}
	}
	sweep(dir)
	os.Remove(dir)
	system("netsh.exe", "advfirewall", "firewall", "delete", "rule", "name="+ruleName)
	registry.DeleteKey(registry.LOCAL_MACHINE, regPath)
	return first
}

type shellExecuteInfo struct {
	size                    uint32
	mask                    uint32
	hwnd                    uintptr
	verb, file, params, dir *uint16
	show                    int32
	inst                    uintptr
	idList                  uintptr
	class                   *uint16
	hkeyClass               uintptr
	hotKey                  uint32
	icon                    uintptr
	process                 windows.Handle
}

// elevate runs this program again as administrator and waits for it.
func elevate(arg, dir string) error {
	errFile := filepath.Join(dir, "setup-error.txt")
	os.Remove(errFile)
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	const noCloseProcess = 0x40
	info := shellExecuteInfo{mask: noCloseProcess, verb: utf16("runas"), file: utf16(exe), params: utf16(arg), show: windows.SW_HIDE}
	info.size = uint32(unsafe.Sizeof(info))
	if r, _, err := shellExecEx.Call(uintptr(unsafe.Pointer(&info))); r == 0 {
		if errors.Is(err, windows.ERROR_CANCELLED) {
			return errors.New("你取消了系統管理員授權，虛擬鏡頭還沒安裝")
		}
		return fmt.Errorf("無法取得系統管理員權限：%w", err)
	}
	defer windows.CloseHandle(info.process)
	windows.WaitForSingleObject(info.process, 120_000)
	var code uint32
	windows.GetExitCodeProcess(info.process, &code)
	if code != 0 {
		if b, err := os.ReadFile(errFile); err == nil {
			return errors.New(string(b))
		}
		return fmt.Errorf("安裝沒有完成（代碼 %d）", code)
	}
	return nil
}

// ---- network addresses ----

var addrCache struct {
	sync.Mutex
	at   time.Time
	list []Address
}

func addresses() []Address {
	addrCache.Lock()
	defer addrCache.Unlock()
	if time.Since(addrCache.at) > 2*time.Second {
		addrCache.list, addrCache.at = readAddresses(), time.Now()
	}
	return addrCache.list
}

func addressKind(ip net.IP) string {
	for _, a := range addresses() {
		if a.IP == ip.String() {
			return a.Kind
		}
	}
	return "wifi"
}

func readAddresses() []Address {
	size := uint32(32 << 10)
	var buf []byte
	for {
		buf = make([]byte, size)
		err := windows.GetAdaptersAddresses(windows.AF_INET, windows.GAA_FLAG_INCLUDE_GATEWAYS, 0,
			(*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0])), &size)
		if err == nil {
			break
		}
		if !errors.Is(err, windows.ERROR_BUFFER_OVERFLOW) {
			return []Address{}
		}
	}
	wifi, usb, lan := []Address{}, []Address{}, []Address{}
	for ad := (*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0])); ad != nil; ad = ad.Next {
		if ad.OperStatus != windows.IfOperStatusUp || ad.IfType == windows.IF_TYPE_SOFTWARE_LOOPBACK {
			continue
		}
		desc := windows.UTF16PtrToString(ad.Description)
		kind := classify(desc, ad.IfType)
		if kind == "" {
			continue
		}
		for u := ad.FirstUnicastAddress; u != nil; u = u.Next {
			ip := u.Address.IP()
			if ip == nil || ip.To4() == nil || ip.IsLinkLocalUnicast() || ip.IsLoopback() {
				continue
			}
			a := Address{IP: ip.String(), Kind: kind, Name: windows.UTF16PtrToString(ad.FriendlyName)}
			switch {
			case kind == "usb":
				usb = append(usb, a)
			case kind == "wifi":
				wifi = append(wifi, a)
			case ad.FirstGatewayAddress != nil:
				lan = append(lan, a)
			}
		}
	}
	return append(append(wifi, lan...), usb...)
}

// ---- virtual camera ----

const (
	camHeader = 32
	camIdle   = 1500 * time.Millisecond
)

// sharedCam writes pictures into the memory block that the driver creates
// when a program opens the camera. See driver/shared.inl for the layout.
type sharedCam struct {
	mu                      sync.Mutex
	mutex, want, sent, data windows.Handle
	view                    []byte
	wanted                  time.Time
	rgba                    []byte
}

func newCam() Cam { return &sharedCam{} }

var (
	kernel32     = windows.NewLazySystemDLL("kernel32.dll")
	openFileMapW = kernel32.NewProc("OpenFileMappingW")
)

func (c *sharedCam) open() bool {
	if c.view != nil {
		return true
	}
	var err error
	if c.mutex == 0 {
		if c.mutex, err = windows.OpenMutex(windows.SYNCHRONIZE, false, utf16("PhoneCam_Mutx")); err != nil {
			c.mutex = 0
			return false
		}
	}
	if c.want == 0 {
		// "Already exists" comes back as an error together with a valid handle.
		if c.want, _ = windows.CreateEvent(nil, 0, 0, utf16("PhoneCam_Want")); c.want == 0 {
			return false
		}
	}
	if c.sent == 0 {
		if c.sent, err = windows.OpenEvent(windows.EVENT_MODIFY_STATE, false, utf16("PhoneCam_Sent")); err != nil {
			c.sent = 0
			return false
		}
	}
	// This handle stays open on purpose: Windows drops the name with the last
	// handle, and the next reader would then get a different memory block.
	if c.data == 0 {
		m, _, _ := openFileMapW.Call(windows.FILE_MAP_WRITE, 0, uintptr(unsafe.Pointer(utf16("PhoneCam_Data"))))
		if m == 0 {
			return false
		}
		c.data = windows.Handle(m)
	}
	p, err := windows.MapViewOfFile(c.data, windows.FILE_MAP_WRITE, 0, 0, 0)
	if err != nil {
		return false
	}
	base := *(*unsafe.Pointer)(unsafe.Pointer(&p))
	size := *(*uint32)(base)
	if size == 0 || size > 3840*2160*8 {
		windows.UnmapViewOfFile(p)
		return false
	}
	c.view = unsafe.Slice((*byte)(base), camHeader+int(size))
	return true
}

func (c *sharedCam) poll() {
	if r, _ := windows.WaitForSingleObject(c.want, 0); r == windows.WAIT_OBJECT_0 {
		c.wanted = time.Now()
	}
}

// InUse reports whether some program is reading the camera right now.
func (c *sharedCam) InUse() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.open() {
		return false
	}
	c.poll()
	// A reader only starts asking for pictures after it has seen the first one.
	if width := *(*int32)(unsafe.Pointer(&c.view[4])); width == 0 {
		return true
	}
	return time.Since(c.wanted) < camIdle
}

func (c *sharedCam) lock() bool {
	r, _ := windows.WaitForSingleObject(c.mutex, 500)
	return r == windows.WAIT_OBJECT_0 || r == windows.WAIT_ABANDONED
}

// Show publishes one picture to every program reading the camera.
func (c *sharedCam) Show(img *image.YCbCr) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.open() {
		return errors.New("camera not open")
	}
	w, h := img.Rect.Dx(), img.Rect.Dy()
	if camHeader+w*h*4 > len(c.view) {
		return errors.New("picture too large")
	}
	if len(c.rgba) != w*h*4 {
		c.rgba = make([]byte, w*h*4)
	}
	toBottomUpRGBA(img, c.rgba) // outside the lock, so readers never wait for it
	// Windows lets only the thread that took a mutex release it, and Go moves work between threads.
	// Without this the mutex can stay taken, and the next program gets no picture at all.
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if !c.lock() {
		return errors.New("camera busy")
	}
	head := unsafe.Slice((*int32)(unsafe.Pointer(&c.view[0])), camHeader/4)
	// head[0] is the capacity set by the driver.
	head[1], head[2], head[3] = int32(w), int32(h), int32(w)
	head[4] = 0    // 8 bits per channel
	head[5] = 1    // let the driver scale to the size the program asked for
	head[6] = 0    // no mirroring, the phone already did it
	head[7] = 4000 // ms without pictures before the driver goes black; longer than staleAfter, so the waiting picture comes first
	copy(c.view[camHeader:], c.rgba)
	windows.ReleaseMutex(c.mutex)
	windows.SetEvent(c.sent)
	c.poll()
	return nil
}
