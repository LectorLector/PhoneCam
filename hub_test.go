package main

import (
	"bytes"
	"crypto/tls"
	"image"
	"image/color"
	"image/jpeg"
	"net"
	"net/http/httptest"
	"strings"
	"testing"
)

type fakeCam struct {
	use bool
	n   int
}

func (f *fakeCam) InUse() bool             { return f.use }
func (f *fakeCam) Show(*image.YCbCr) error { f.n++; return nil }

func pic(w, h int) []byte {
	var b bytes.Buffer
	img := image.NewYCbCr(image.Rect(0, 0, w, h), image.YCbCrSubsampleRatio420)
	for i := range img.Y {
		img.Y[i] = byte(i)
	}
	jpeg.Encode(&b, img, nil)
	return b.Bytes()
}

func TestConvertMatchesStdlibFlipped(t *testing.T) {
	for _, r := range []image.YCbCrSubsampleRatio{image.YCbCrSubsampleRatio420, image.YCbCrSubsampleRatio444, image.YCbCrSubsampleRatio422} {
		src := image.NewYCbCr(image.Rect(0, 0, 33, 19), r)
		for i := range src.Y {
			src.Y[i] = byte(i * 7)
		}
		for i := range src.Cb {
			src.Cb[i], src.Cr[i] = byte(i*13), byte(i*29)
		}
		dst := make([]byte, 33*19*4)
		toBottomUpRGBA(src, dst)
		for y := range 19 {
			for x := range 33 {
				want := color.RGBAModel.Convert(src.At(x, y)).(color.RGBA)
				p := dst[((18-y)*33+x)*4:]
				for i, v := range []byte{want.R, want.G, want.B} {
					if d := int(p[i]) - int(v); d > 1 || d < -1 {
						t.Fatalf("%v at %d,%d: %v want %v", r, x, y, p[:3], want)
					}
				}
			}
		}
	}
}

func TestFrameRules(t *testing.T) {
	cam := &fakeCam{}
	h := newHub(cam, defaultSettings())
	if _, err := h.frame("one", 1, pic(64, 36)); err != errUnknown {
		t.Fatal(err)
	}
	h.hello("one", "wifi", Caps{})
	h.frame("one", 1, pic(64, 36))
	if cam.n != 0 {
		t.Fatal("decoded although nobody reads the camera")
	}
	cam.use = true
	h.frame("one", 3, pic(64, 36))
	h.frame("one", 2, pic(64, 36)) // late
	if cam.n != 1 {
		t.Fatalf("shown %d", cam.n)
	}
	if _, err := h.frame("one", 4, []byte("junk")); err != errBadFrame {
		t.Fatal(err)
	}
	if _, err := h.frame("one", 5, pic(4000, 100)); err != errBadFrame {
		t.Fatal(err)
	}
	h.hello("two", "usb", Caps{})
	if _, err := h.frame("one", 6, pic(64, 36)); err != errTaken {
		t.Fatal(err)
	}
}

func TestPhoneNeedsKey(t *testing.T) {
	a := &App{cfg: Config{Key: "0123456789abcdef"}, hub: newHub(&fakeCam{}, defaultSettings())}
	for key, want := range map[string]int{"": 403, "wrong": 403, "0123456789abcdef": 200} {
		r := httptest.NewRequest("POST", "/hello", strings.NewReader("{}"))
		r.Header.Set("X-Key", key)
		r.Header.Set("X-Session", "abcdefgh")
		w := httptest.NewRecorder()
		a.phoneHandler(true).ServeHTTP(w, r)
		if w.Code != want {
			t.Errorf("key %q: %d want %d", key, w.Code, want)
		}
	}
}

func TestClassifyAndDevices(t *testing.T) {
	for desc, want := range map[string]string{
		"Remote NDIS Compatible Device": "usb", "UsbNcm Host Device": "usb",
		"Hyper-V Virtual Ethernet Adapter": "", "Microsoft Wi-Fi Direct Virtual Adapter #2": "wifi", "Intel(R) Wi-Fi 6 AX201": "wifi"} {
		if got := classify(desc, 71); got != want {
			t.Errorf("%s: %q", desc, got)
		}
	}
	m := parseDevices("* daemon started\r\nList of devices attached\r\nR5CT\tdevice\r\nABC\tunauthorized\r\n192.168.1.5:5555\tdevice\r\n\r\n")
	if len(m) != 2 || m["R5CT"] != "device" || m["ABC"] != "unauthorized" {
		t.Fatal(m)
	}
}

func TestCertsShareOneKey(t *testing.T) {
	dir := t.TempDir()
	a, err := openCerts(dir)
	if err != nil {
		t.Fatal(err)
	}
	b, err := openCerts(dir)
	if err != nil || a.pin != b.pin || len(a.pin) != 22 {
		t.Fatal("the key must survive a restart", err)
	}
	one, err := selfSigned(net.ParseIP("192.168.1.2"), a.key)
	if err != nil {
		t.Fatal(err)
	}
	crt, err := tls.X509KeyPair(one, one)
	if err != nil || !b.key.PublicKey.Equal(crt.Leaf.PublicKey) {
		t.Fatal("certificate has another key", err)
	}
}

func BenchmarkFrame1080(b *testing.B) {
	data := pic(1920, 1080)
	dst := make([]byte, 1920*1080*4)
	for b.Loop() {
		img, _ := jpeg.Decode(bytes.NewReader(data))
		toBottomUpRGBA(img.(*image.YCbCr), dst)
	}
}
