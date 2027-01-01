//go:build !windows

package main

// Stand-ins so the server and pages can be developed and tested off Windows.

import (
	"errors"
	"fmt"
	"image"
	"net"
	"os"
	"os/exec"
)

const exeSuffix = ""

type noCam struct{}

func newCam() Cam                     { return noCam{} }
func (noCam) InUse() bool             { return false }
func (noCam) Show(*image.YCbCr) error { return nil }
func hideWindow(*exec.Cmd)            {}
func focusExisting() bool             { return false }
func installSystem() error            { return errors.New("Windows only") }
func removeSystem() error             { return errors.New("Windows only") }
func elevate(string, string) error    { return errors.New("Windows only") }
func systemStatus() System            { return System{Driver: os.Getenv("PHONECAM_FRESH") == ""} }
func addressKind(net.IP) string       { return "wifi" }
func addresses() []Address            { return []Address{{IP: "127.0.0.1", Kind: "wifi", Name: "Wi-Fi"}} }
func fatalBox(s string)               { fmt.Fprintln(os.Stderr, s); os.Exit(1) }
func runWindow(a *App)                { fmt.Println(a.uiURL()); select {} }
