// PhoneCam turns a phone into a webcam for this computer. The phone opens a
// web page served from here, so nothing has to be installed on it.
package main

import (
	"flag"
	"fmt"
	"log"
	"os"
	"path/filepath"
)

const (
	appTitle = "手機鏡頭"
	version  = "1.1.1"
	appCode  = 2     // versionCode of the bundled Android app
	lanPort  = 47810 // HTTPS, phones on Wi-Fi or USB tethering
	uiPort   = 47811 // HTTP, loopback only, desktop window
	usbPort  = 47812 // HTTP, loopback only, target of "adb reverse"
)

func dataDir() string {
	base, err := os.UserCacheDir() // %LocalAppData% on Windows
	if err != nil {
		base = os.TempDir()
	}
	d := filepath.Join(base, "PhoneCam")
	os.MkdirAll(d, 0o700)
	return d
}

func main() {
	setup := flag.Bool("setup", false, "install the virtual camera and firewall rule (needs administrator)")
	remove := flag.Bool("remove", false, "remove the virtual camera and firewall rule (needs administrator)")
	headless := flag.Bool("headless", false, "run without a window and print the addresses")
	flag.Parse()

	if *setup || *remove {
		var err error
		if *setup {
			err = installSystem()
		} else {
			err = removeSystem()
		}
		if err != nil {
			os.WriteFile(filepath.Join(dataDir(), "setup-error.txt"), []byte(err.Error()), 0o600)
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}

	if !*headless && focusExisting() {
		return
	}
	if f, err := os.Create(filepath.Join(dataDir(), "log.txt")); err == nil {
		if !*headless {
			log.SetOutput(f)
		}
		defer f.Close()
	}

	app, err := newApp(dataDir())
	if err != nil {
		fatalBox("無法啟動：" + err.Error())
	}
	defer app.close()
	if *headless {
		app.startLAN()
		fmt.Println("UI ", app.uiURL())
		fmt.Println("USB", app.usbURL())
		fmt.Println("LAN", app.lanURL("127.0.0.1"))
		select {}
	}
	runWindow(app)
}
