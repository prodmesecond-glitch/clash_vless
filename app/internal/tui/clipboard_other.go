//go:build !windows

package tui

import (
	"errors"
	"os"
	"os/exec"
	"runtime"
	"strings"
)

// readClipboard is only needed on Windows: other terminals paste by themselves.
func readClipboard() string { return "" }

// systemWriteClipboard pipes text into the platform clipboard helper.
func systemWriteClipboard(text string) error {
	var cmd *exec.Cmd
	if runtime.GOOS == "darwin" {
		cmd = exec.Command("pbcopy")
	} else {
		name, args := clipboardTool()
		if name == "" {
			return errors.New("no clipboard tool found (install pbcopy, wl-copy, xclip, or xsel)")
		}
		cmd = exec.Command(name, args...)
	}
	cmd.Stdin = strings.NewReader(text)
	return cmd.Run()
}

// clipboardTool picks the first available helper: Wayland gets wl-copy first,
// then X11's xclip/xsel, then either as a fallback on any session.
func clipboardTool() (string, []string) {
	have := func(name string) bool { _, err := exec.LookPath(name); return err == nil }
	switch {
	case os.Getenv("WAYLAND_DISPLAY") != "" && have("wl-copy"):
		return "wl-copy", nil
	case have("xclip"):
		return "xclip", []string{"-selection", "clipboard"}
	case have("xsel"):
		return "xsel", []string{"--clipboard", "--input"}
	case have("wl-copy"):
		return "wl-copy", nil
	case have("pbcopy"):
		return "pbcopy", nil
	}
	return "", nil
}
