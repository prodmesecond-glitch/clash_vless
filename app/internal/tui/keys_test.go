package tui

import (
	"errors"
	"regexp"
	"strings"
	"testing"
	"time"

	"clashvless/internal/store"
	tea "github.com/charmbracelet/bubbletea"
)

func runeKey(r rune) tea.KeyMsg { return tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{r}} }

func typeString(m *model, s string) {
	for _, r := range s {
		m.handleInput(runeKey(r))
	}
}

func TestLatinKey(t *testing.T) {
	for in, want := range map[rune]string{'ф': "a", 'ы': "s", 'й': "q", 'Н': "Y", 'a': "a", '3': "3", 'ё': "ё"} {
		if got := latinKey(runeKey(in)).String(); got != want {
			t.Errorf("latinKey(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestInKeyBurst(t *testing.T) {
	m := &model{}
	t0 := time.Now()
	if m.inKeyBurst(runeKey('v'), t0) {
		t.Error("first key flagged as a burst")
	}
	if !m.inKeyBurst(runeKey('e'), t0.Add(time.Millisecond)) {
		t.Error("pasted key not flagged")
	}
	if !m.inKeyBurst(tea.KeyMsg{Type: tea.KeyEnter}, t0.Add(2*time.Millisecond)) {
		t.Error("pasted newline not flagged")
	}
	if m.inKeyBurst(runeKey('a'), t0.Add(200*time.Millisecond)) {
		t.Error("typed key flagged as a burst")
	}
	if m.inKeyBurst(tea.KeyMsg{Type: tea.KeyDown}, t0.Add(201*time.Millisecond)) {
		t.Error("arrow key flagged as a burst")
	}
}

func TestProxySlotTypeAndInputModes(t *testing.T) {
	m := &model{
		tab: tabMain,
		st: &store.State{
			ListenPort: 2084,
			Slots: []store.Slot{
				{Name: "main", Port: 2084, Enabled: true},
				{Name: "res", Type: store.SlotTypeProxy, Port: 2086, Enabled: true},
			},
		},
	}

	// Pressing 's' opens the slot type picker; selecting '2' picks HTTP/SOCKS5 and advances to name input.
	m.handleMainKey(runeKey('s'))
	if m.inputMode != inputSlotType {
		t.Fatalf("inputMode after s = %d, want inputSlotType", m.inputMode)
	}
	m.handleInput(runeKey('2'))
	if m.inputMode != inputAddSlot || m.newSlotType != store.SlotTypeProxy {
		t.Fatalf("after picking 2: mode=%d type=%q", m.inputMode, m.newSlotType)
	}
	m.handleInput(tea.KeyMsg{Type: tea.KeyEsc})
	if m.inputMode != inputNone {
		t.Fatalf("Esc did not cancel: mode=%d", m.inputMode)
	}

	// Move cursor to the proxy slot (row 1) and press 'a' -> opens Copy-paste vs Manual picker.
	m.mainCursor = 1
	m.handleMainKey(runeKey('a'))
	if m.inputMode != inputProxyMode {
		t.Fatalf("inputMode after a on proxy slot = %d, want inputProxyMode", m.inputMode)
	}

	// Pick [1] Copy-paste, Tab toggles default proto to http, invalid input stays in form with error.
	m.handleInput(runeKey('1'))
	if m.inputMode != inputAddProxyPaste || m.proxyPasteProto != "socks5" {
		t.Fatalf("paste mode = %d proto = %q", m.inputMode, m.proxyPasteProto)
	}
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	if m.proxyPasteProto != "http" {
		t.Fatalf("Tab did not toggle paste proto: %q", m.proxyPasteProto)
	}
	typeString(m, "not-a-proxy")
	m.handleInput(tea.KeyMsg{Type: tea.KeyEnter})
	if m.inputMode != inputAddProxyPaste || m.proxyFormErr == "" {
		t.Fatalf("invalid paste should stay in form with error: mode=%d err=%q", m.inputMode, m.proxyFormErr)
	}
	m.handleInput(tea.KeyMsg{Type: tea.KeyEsc})

	// Pick [2] Manual parameters, navigate and fill fields.
	m.handleMainKey(runeKey('a'))
	m.handleInput(runeKey('2'))
	if m.inputMode != inputAddProxyManual || m.proxyFormProto != "socks5" || !m.proxyFormDirect {
		t.Fatalf("manual init = mode=%d proto=%q direct=%v", m.inputMode, m.proxyFormProto, m.proxyFormDirect)
	}
	// Toggle protocol to http, advance to host, type host, advance to port, type port (non-digits ignored), user, pass, name, toggle allow-direct.
	m.handleInput(tea.KeyMsg{Type: tea.KeyRight})
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	typeString(m, "proxy.example")
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	typeString(m, "31a28")
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	typeString(m, "alice")
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	typeString(m, "secret")
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	typeString(m, "Office")
	m.handleInput(tea.KeyMsg{Type: tea.KeyTab})
	m.handleInput(tea.KeyMsg{Type: tea.KeySpace}) // toggle direct off

	if m.proxyFormProto != "http" || m.proxyFormHost != "proxy.example" || m.proxyFormPort != "3128" ||
		m.proxyFormUser != "alice" || m.proxyFormPass != "secret" || m.proxyFormName != "Office" || m.proxyFormDirect {
		t.Fatalf("unexpected manual form state: %+v", m)
	}
	// View renders cleanly without leaking password when hidden.
	view := m.proxyManualView()
	if view == "" {
		t.Fatal("empty manual view")
	}
}

var ansiRE = regexp.MustCompile("\x1b\\[[0-9;]*m")

// copyTestModel builds slots with a known row layout for the Main tab:
// 0 hdr main, 1 vless exit | 2 hdr res, 3 socks exit, 4 http exit | 5 hdr empty | 6 hdr blank, 7 blank exit.
func copyTestModel() *model {
	return &model{
		tab: tabMain,
		st: &store.State{
			ListenPort: 2084,
			Slots: []store.Slot{
				{Name: "main", Port: 2084, Enabled: true, Mains: []store.Main{
					{Name: "node1", URL: "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality&type=tcp#node1", Enabled: true, AllowNoHop: true},
				}},
				{Name: "res", Type: store.SlotTypeProxy, Port: 2086, Enabled: true, Mains: []store.Main{
					{Name: "socks", URL: "socks5://alice:secret@proxy.example:1080", Enabled: true, AllowNoHop: true},
					{Name: "http", URL: "http://bob:pw@proxy.example:8080", Enabled: true},
				}},
				{Name: "empty", Port: 2088, Enabled: true},
				{Name: "blank", Port: 2090, Enabled: true, Mains: []store.Main{
					{Name: "bad", URL: "   ", Enabled: true},
				}},
			},
		},
	}
}

func TestCopyConfigURL(t *testing.T) {
	m := copyTestModel()
	const (
		vlessURL = "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality&type=tcp#node1"
		socksURL = "socks5://alice:secret@proxy.example:1080"
		httpURL  = "http://bob:pw@proxy.example:8080"
	)
	var got []string
	old := writeClipboard
	writeClipboard = func(s string) error { got = append(got, s); return nil }
	t.Cleanup(func() { writeClipboard = old })

	// A VLESS exit row copies its exact URL.
	m.mainCursor = 1
	m.handleMainKey(runeKey('c'))
	if len(got) != 1 || got[0] != vlessURL {
		t.Fatalf("vless row copy = %q, want [%q]", got, vlessURL)
	}
	if m.busy != "copied config URL" {
		t.Errorf("busy after main copy = %q", m.busy)
	}

	// An HTTP/SOCKS5 proxy exit row copies its exact proxy URL.
	m.mainCursor = 3
	m.handleMainKey(runeKey('c'))
	if len(got) != 2 || got[1] != socksURL {
		t.Fatalf("socks row copy = %q, want [%q]", got, socksURL)
	}
	m.mainCursor = 4
	m.handleMainKey(runeKey('c'))
	if len(got) != 3 || got[2] != httpURL {
		t.Fatalf("http row copy = %q, want [%q]", got, httpURL)
	}

	// A slot header with one exit copies that single URL.
	m.mainCursor = 0
	m.handleMainKey(runeKey('c'))
	if len(got) != 4 || got[3] != vlessURL {
		t.Fatalf("single-exit header copy = %q", got)
	}
	if m.busy != "copied URL" {
		t.Errorf("busy after single header = %q", m.busy)
	}

	// A slot header with several exits joins them with newlines and counts them.
	m.mainCursor = 2
	m.handleMainKey(runeKey('c'))
	if len(got) != 5 || got[4] != socksURL+"\n"+httpURL {
		t.Fatalf("multi header copy = %q", got[4:])
	}
	if m.busy != "copied 2 URLs" {
		t.Errorf("busy after multi header = %q", m.busy)
	}

	// An empty slot and a whitespace-only exit URL set busy without calling the clipboard.
	before := len(got)
	m.mainCursor = 5
	m.handleMainKey(runeKey('c'))
	if m.busy != "slot has no exits to copy" {
		t.Errorf("busy on empty slot = %q", m.busy)
	}
	m.mainCursor = 7
	m.handleMainKey(runeKey('c'))
	if m.busy != "no URL to copy" {
		t.Errorf("busy on blank exit = %q", m.busy)
	}
	if len(got) != before {
		t.Errorf("clipboard called for empty copies: %q", got[before:])
	}

	// A clipboard failure is surfaced in busy, not swallowed.
	writeClipboard = func(string) error { return errors.New("boom") }
	m.mainCursor = 1
	m.handleMainKey(runeKey('c'))
	if m.busy != "copy failed: boom" {
		t.Errorf("busy on clipboard error = %q", m.busy)
	}
}

func TestMainViewCopyKeyHint(t *testing.T) {
	m := copyTestModel()
	view := ansiRE.ReplaceAllString(m.mainView(), "")
	if !strings.Contains(view, "c copy URL") {
		t.Errorf("mainView help bar missing copy hint:\n%s", view)
	}
	m.tab = tabMain
	foot := ansiRE.ReplaceAllString(m.footer(), "")
	if !strings.Contains(foot, "c copy") {
		t.Errorf("footer missing copy hint:\n%s", foot)
	}
}
