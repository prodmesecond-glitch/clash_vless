package tui

import (
	"errors"
	"runtime"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	user32           = windows.NewLazySystemDLL("user32.dll")
	kernel32         = windows.NewLazySystemDLL("kernel32.dll")
	openClipboard    = user32.NewProc("OpenClipboard")
	closeClipboard   = user32.NewProc("CloseClipboard")
	emptyClipboard   = user32.NewProc("EmptyClipboard")
	getClipboardData = user32.NewProc("GetClipboardData")
	setClipboardData = user32.NewProc("SetClipboardData")
	globalAlloc      = kernel32.NewProc("GlobalAlloc")
	globalFree       = kernel32.NewProc("GlobalFree")
	globalLock       = kernel32.NewProc("GlobalLock")
	globalUnlock     = kernel32.NewProc("GlobalUnlock")
)

const (
	cfUnicodeText = 13
	gmemMoveable  = 0x0002
)

func readClipboard() string {
	runtime.LockOSThread() // the clipboard is opened per thread
	defer runtime.UnlockOSThread()
	if ok, _, _ := openClipboard.Call(0); ok == 0 {
		return ""
	}
	defer closeClipboard.Call()
	handle, _, _ := getClipboardData.Call(cfUnicodeText)
	if handle == 0 {
		return ""
	}
	locked, _, _ := globalLock.Call(handle)
	if locked == 0 {
		return ""
	}
	defer globalUnlock.Call(handle)
	return windows.UTF16PtrToString(*(**uint16)(unsafe.Pointer(&locked)))
}

// systemWriteClipboard puts text on the clipboard as CF_UNICODE_TEXT.
// On success Windows owns the HGLOBAL, so GlobalFree runs only on the error paths.
func systemWriteClipboard(text string) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	utf16, err := windows.UTF16FromString(text)
	if err != nil {
		return err
	}
	if ok, _, _ := openClipboard.Call(0); ok == 0 {
		return errors.New("OpenClipboard failed")
	}
	defer closeClipboard.Call()
	if ok, _, _ := emptyClipboard.Call(); ok == 0 {
		return errors.New("EmptyClipboard failed")
	}
	hMem, _, _ := globalAlloc.Call(gmemMoveable, uintptr(len(utf16)*2))
	if hMem == 0 {
		return errors.New("GlobalAlloc failed")
	}
	dst, _, _ := globalLock.Call(hMem)
	if dst == 0 {
		globalFree.Call(hMem)
		return errors.New("GlobalLock failed")
	}
	copy(unsafe.Slice(*(**uint16)(unsafe.Pointer(&dst)), len(utf16)), utf16)
	globalUnlock.Call(hMem)
	if ok, _, _ := setClipboardData.Call(cfUnicodeText, hMem); ok == 0 {
		globalFree.Call(hMem)
		return errors.New("SetClipboardData failed")
	}
	return nil
}
