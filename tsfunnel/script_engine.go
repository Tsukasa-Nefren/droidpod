package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"math"
	"math/big"
	"reflect"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf16"

	"github.com/dlclark/regexp2/v2"
	"github.com/dop251/goja"
	"github.com/dop251/goja/parser"
)

// A script is plain synchronous JavaScript run by goja, a pure-Go engine.
// It sees ECMAScript built-ins and the phone functions below, nothing else:
// no file, network, process, environment or timer. Every phone function is
// one call over the same RPC the MCP tools use, so the phone side applies
// the same guards (Sensitive App Guard, DroidPod's own screen, pause).
//
// Some failures end the script where it stands, and a try/catch in the
// script cannot stop that: the time limit, a cancelled request, pause, an
// input whose delivery is unknown, and the error codes in
// scriptFatalCodes. Anything else a phone function reports is thrown as a JS
// Error with code, outcome, hint and result, which a script may catch.

const (
	// failureReadBudget bounds the one screen read taken after a script
	// fails, when the failing step brought no screen of its own.
	failureReadBudget    = 3 * time.Second
	minFailureReadBudget = time.Second
	failureReadMaxNodes  = 60
	maxScreenSummary     = 8 << 10
	maxScriptSleep       = 5 * time.Second
	maxScriptLogLines    = 200
	maxScriptLogBytes    = 16 << 10
	maxScriptOutputs     = 100
	maxScriptResultBytes = 256 << 10
	maxScriptCallStack   = 256
	maxScriptError       = 1000
	scriptWatchPeriod    = 50 * time.Millisecond
	// scriptStepReserve is kept back from each step's phone budget so the
	// phone can still answer before the script's time is up.
	scriptStepReserve = 500 * time.Millisecond
)

// scriptRegexpTimeout bounds one regular-expression search in a script.
// goja runs every JS RegExp on regexp2, a backtracking engine that by
// default never times out, and a running search does not see vm.Interrupt.
// With this bound a catastrophic pattern ("(a+)+$" on "aaaa…b") throws a
// RangeError after at most this long per search. It is set once, before any
// script compiles a pattern (regexp2 reads it when a pattern is compiled).
const scriptRegexpTimeout = time.Second

// regexpTimedOut is how the message of that RangeError begins.
const regexpTimedOut = "match timeout after "

func init() {
	regexp2.DefaultMatchTimeout = scriptRegexpTimeout
}

// scriptFatalCodes end a script whatever it catches: they mean the phone is
// not in a state where a script should go on acting.
var scriptFatalCodes = map[string]bool{
	"blocked_app":        true,
	"protected_ui":       true,
	"paused":             true,
	"server_paused":      true,
	"device_locked":      true,
	"insufficient_scope": true,
	"revoked":            true,
}

// scriptLogCodes are the error codes tsfunnel itself gives a script's end.
// The log names only these: a code a script set on an Error it threw is the
// script's text and never reaches the log (it is logged as script_error).
var scriptLogCodes = map[string]bool{
	"script_syntax_error": true, "script_error": true, "script_timeout": true,
	"script_interrupted": true, "script_memory_limit": true, "script_action_limit": true,
	"request_cancelled": true, "bridge_bad_response": true, "bridge_error": true,
	"outcome_unknown": true, "wait_timeout": true, "too_many_outputs": true,
	"output_too_large": true,
}

// scriptLogCode is what the log says about how a script ended.
func scriptLogCode(code string) string {
	if code == "" || scriptLogCodes[code] || scriptFatalCodes[code] {
		return code
	}
	return "script_error"
}

// maxScriptMessages is how many toasts a script result reports, the last ones.
const maxScriptMessages = 8

type scriptOptions struct {
	Code    string
	Args    map[string]any
	Timeout time.Duration
	Caller  rpcCaller
	// Window is the call's default window: every step whose action accepts
	// window and did not name one of its own gets this value injected.
	Window     any
	Control    bool
	LeaseTTLMs int64
	// WindowUsed is set once a step found the default window; it may be nil.
	WindowUsed *bool
}

// scriptAbort is the value a script is interrupted with.
type scriptAbort struct {
	Code    string
	Message string
	Call    string
	// Hint is what is known of this very case: of the answer that ended the script, or of the error it threw.
	Hint string
	// Thrown marks an end by an uncaught JS error (a failing step, or the
	// script's own throw), as opposed to a stop a try/catch cannot catch.
	Thrown bool
	// Line is the line of the caller's code that threw, or 0.
	Line int
	// failure is the phone step whose Error ended the script, when the
	// uncaught value is that very Error instance (see classify).
	failure *scriptFailure
}

// scriptFailure is the last error a phone function threw: the Error object
// itself, so an end can be matched to it by identity, and the screen its
// result carried, rendered at throw time. The summary is a Go string the
// script never sees, so what the script does to e.result afterwards
// cannot change it.
type scriptFailure struct {
	err     *goja.Object
	code    string
	summary string
	layout  layoutAnswer
	hint    string
	// busy is what a busy answer says about the client in the way.
	busy map[string]any
	// candidates are what the step could not choose between.
	candidates any
}

type scriptRun struct {
	a      *App
	opts   scriptOptions
	vm     *goja.Runtime
	ctx    context.Context
	parent context.Context
	cancel context.CancelFunc
	start  time.Time
	memory scriptMemory
	// layouts is how the script saw the phone last; seenBefore is its caller's.
	layouts    scriptLayouts
	seenBefore *layoutMemory

	calls      int
	mutating   int
	delivered  int
	uncertain  bool
	darkRead   bool // the last read() found the screen off, and no input went out since
	failure    *scriptFailure
	rejected   []*goja.Promise // nobody handled them, in their order
	editStatus map[string]any

	logs        []string
	logBytes    int
	logCut      bool
	outputs     map[string]any
	outputSizes map[string]int
	outputBytes int
	lastCall    string
	// messages are the toasts its steps reported. read() returns only the
	// screen and a script rarely looks, so the caller gets them too.
	messages []any

	// gopd is the built-in Object.getOwnPropertyDescriptor, taken before
	// the script runs so the script cannot replace it.
	gopd            goja.Callable
	objectPrototype *goja.Object

	mu    sync.Mutex
	abort *scriptAbort
}

// runScript runs one script and returns its structured result. It never
// panics on what the script does.
func (a *App) runScript(parent context.Context, opts scriptOptions) map[string]any {
	s := &scriptRun{a: a, opts: opts, outputs: map[string]any{}, outputSizes: map[string]int{}, start: time.Now()}
	s.parent = parent
	s.seenBefore = a.layoutsOf(opts.Caller)
	s.layouts = newScriptLayouts(s.seenBefore)
	s.opts.Caller.layouts = s.layouts.memory
	if opts.Timeout > 0 {
		s.ctx, s.cancel = context.WithTimeout(parent, opts.Timeout)
	} else {
		s.ctx, s.cancel = context.WithCancel(parent)
	}
	defer s.cancel()

	// Source maps are off for the script and for anything it evaluates:
	// with them on, a "//# sourceMappingURL=" comment makes the parser read
	// that path from the phone's storage.
	ast, err := goja.Parse(scriptSource, scriptOpening+opts.Code+"\n})()", parser.WithDisableSourceMaps)
	var prog *goja.Program
	if err == nil {
		prog, err = goja.CompileAST(ast, false)
	}
	if err != nil {
		return s.finish(nil, &scriptAbort{Code: "script_syntax_error", Message: clipRunes(inScript(err.Error()), 1000)})
	}

	s.vm = goja.New()
	s.vm.SetParserOptions(parser.WithDisableSourceMaps)
	s.vm.SetMaxCallStackSize(maxScriptCallStack)
	s.watchPromises()
	if err := s.install(); err != nil {
		return s.finish(nil, &scriptAbort{Code: "script_error", Message: err.Error()})
	}

	if ab := s.checkCancellation(); ab != nil {
		return s.finish(nil, ab)
	}
	done := make(chan struct{})
	s.memory.start()
	go s.watch(parent, done)
	defer close(done)

	if a.isPaused() {
		s.stop("paused", pausedMessage, "")
	}
	val, runErr := s.runProgram(prog)
	ab := s.classify(runErr)
	if ab == nil {
		val, ab = s.settled(val)
	}
	return s.finish(val, ab)
}

// scriptOpening stands on the first line of the caller's code, so that the
// line numbers in a syntax error are those of the code.
const scriptOpening = "(function(){"

// scriptSource is the file name the engine knows the caller's code by.
const scriptSource = "script.js"

var firstLinePlace = regexp.MustCompile(`\bscript\.js:1:(\d+)`)

// inScript gives a place on the first line as the caller counts it.
func inScript(msg string) string {
	return firstLinePlace.ReplaceAllStringFunc(msg, func(m string) string {
		col, _ := strconv.Atoi(m[strings.LastIndexByte(m, ':')+1:])
		return "script.js:1:" + strconv.Itoa(max(1, col-len(scriptOpening)))
	})
}

func (s *scriptRun) runProgram(prog *goja.Program) (val goja.Value, err error) {
	defer func() {
		// goja turns panics inside the engine into errors; this is for
		// anything that escapes it, so a script can never take the
		// process down.
		if r := recover(); r != nil {
			err = fmt.Errorf("script engine failure: %v", r)
		}
	}()
	return s.vm.RunProgram(prog)
}

// watchPromises notes each rejected promise until something handles it. The
// steps are synchronous, but a step that fails in an async function does not
// end the script: it only rejects the promise of that function.
func (s *scriptRun) watchPromises() {
	s.vm.SetPromiseRejectionTracker(func(p *goja.Promise, op goja.PromiseRejectionOperation) {
		if op == goja.PromiseRejectionReject {
			s.rejected = append(s.rejected, p)
		} else if i := slices.Index(s.rejected, p); i >= 0 {
			s.rejected = slices.Delete(s.rejected, i, i+1)
		}
	})
}

// settled gives what a script with async functions returned, or why it
// failed. RunProgram has run all that waited for a promise by then.
func (s *scriptRun) settled(val goja.Value) (goja.Value, *scriptAbort) {
	if len(s.rejected) > 0 {
		return nil, s.thrown(s.rejected[0].Result(), nil)
	}
	if p := promiseOf(val); p != nil {
		switch p.State() {
		case goja.PromiseStateRejected:
			return nil, s.thrown(p.Result(), nil)
		case goja.PromiseStatePending:
			return nil, &scriptAbort{Code: "script_error", Message: "the script returned a promise that never settles. There are no timers: use sleep(ms)"}
		}
	}
	return val, nil
}

var promiseExportType = reflect.TypeOf((*goja.Promise)(nil))

// promiseOf is v when that is a promise. The type is asked first: Export of
// another object can run code of the script.
func promiseOf(v goja.Value) *goja.Promise {
	if obj, ok := v.(*goja.Object); ok && obj.ExportType() == promiseExportType {
		p, _ := obj.Export().(*goja.Promise)
		return p
	}
	return nil
}

// watch interrupts the script on timeout, cancellation, pause or runaway
// memory of its own. It runs until done is closed.
func (s *scriptRun) watch(parent context.Context, done chan struct{}) {
	t := time.NewTicker(scriptWatchPeriod)
	defer t.Stop()
	for {
		select {
		case <-done:
			return
		case <-s.ctx.Done():
			s.stopForContext("")
			return
		case <-t.C:
			if s.a.isPaused() {
				s.stop("paused", pausedMessage, "")
				return
			}
			if s.a.scriptPolicy().Policy == scriptPolicyOff {
				s.stop("script_policy_blocked", "scripting is switched off on this phone", "")
				return
			}
			if why := s.memory.overLimit(); why != "" {
				s.stop("script_memory_limit", why, "")
				return
			}
		}
	}
}

// stop ends the script with an error a try/catch cannot catch. The first
// reason wins.
func (s *scriptRun) stop(code, msg, call string) {
	s.stopFor(&scriptAbort{Code: code, Message: msg, Call: call})
}

// refuse ends the script with the fatal code of a step's answer m, which can tell more than the code: that a lock
// screen asks for no PIN.
func (s *scriptRun) refuse(code, msg, call string, m map[string]any) {
	ab := &scriptAbort{Code: code, Message: msg, Call: call}
	if h := hintFor(code, m); h != errorHints[code] {
		ab.Hint = h
	}
	s.stopFor(ab)
}

func (s *scriptRun) stopFor(ab *scriptAbort) {
	s.mu.Lock()
	if s.abort == nil {
		s.abort = ab
		if s.vm != nil {
			s.vm.Interrupt(s.abort)
		}
	}
	s.mu.Unlock()
	s.cancel()
}

// Compilation and a short program can finish before the watcher runs.
// Check the deadline itself in case the context timer has yet to fire.
func (s *scriptRun) checkCancellation() *scriptAbort {
	deadline, timed := s.ctx.Deadline()
	if s.ctx.Err() != nil || (timed && !time.Now().Before(deadline)) {
		s.stopForContext("")
	}
	return s.aborted()
}

// stopForContext stops the script once its context is done: access was
// revoked, the request went away, or the time limit passed.
func (s *scriptRun) stopForContext(call string) {
	if revokedContext(s.parent) {
		s.stop("revoked", errAccessRevoked.Error(), call)
	} else if scriptsOffContext(s.parent) {
		s.stop("script_policy_blocked", "scripting is switched off on this phone", call)
	} else if errors.Is(context.Cause(s.parent), errScriptPaused) {
		s.stop("paused", pausedMessage, call)
	} else if errors.Is(context.Cause(s.parent), errOwnerStop) {
		s.stop("script_interrupted", errOwnerStop.Error(), call)
	} else if s.parent.Err() != nil {
		s.stop("request_cancelled", "the request was cancelled", call)
	} else {
		s.stop("script_timeout", fmt.Sprintf("the script ran longer than %s", s.opts.Timeout), call)
	}
}

func (s *scriptRun) aborted() *scriptAbort {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.abort
}

// classify turns what RunProgram returned into the reason the script
// stopped, or nil when it finished.
func (s *scriptRun) classify(err error) *scriptAbort {
	if ab := s.aborted(); ab != nil {
		return ab
	}
	if err == nil {
		return nil
	}
	var intr *goja.InterruptedError
	if errors.As(err, &intr) {
		if ab, ok := intr.Value().(*scriptAbort); ok {
			return ab
		}
		return &scriptAbort{Code: "script_interrupted", Message: "the script was interrupted"}
	}
	var ex *goja.Exception
	if errors.As(err, &ex) {
		return s.thrown(ex.Value(), ex.Stack())
	}
	var deep *goja.StackOverflowError
	if errors.As(err, &deep) {
		return &scriptAbort{Code: "script_error", Message: fmt.Sprintf("functions called each other more than %d deep%s", maxScriptCallStack, lineOf(deep.Stack()))}
	}
	return &scriptAbort{Code: "script_error", Message: clipRunes(err.Error(), 1000)}
}

// thrown is the end of a script by the value v it threw.
func (s *scriptRun) thrown(v goja.Value, stack []goja.StackFrame) *scriptAbort {
	ab := s.safeExceptionAbort(v, stack)
	ab.Thrown = true
	ab.Line = lineIn(stack)
	// Only the exact Error a phone step threw carries that step's
	// screen: a caught one is not reused for a later error, even one
	// with the same code.
	if f := s.failure; f != nil {
		if obj, ok := v.(*goja.Object); ok && obj == f.err {
			ab.failure = f
		}
	}
	return ab
}

// lineIn is the line of the caller's code that is innermost in stack, or 0.
func lineIn(stack []goja.StackFrame) int {
	for i := range stack {
		if line := stack[i].Position().Line; line > 0 && stack[i].SrcName() == scriptSource {
			return line
		}
	}
	return 0
}

// lineOf names that line in a sentence.
func lineOf(stack []goja.StackFrame) string {
	if line := lineIn(stack); line > 0 {
		return fmt.Sprintf(", in line %d", line)
	}
	return ""
}

// safeExceptionAbort extracts code, call and message from a JS exception
// without invoking user-defined getters or toString() methods outside the
// guarded run.
func (s *scriptRun) safeExceptionAbort(v goja.Value, stack []goja.StackFrame) (ab *scriptAbort) {
	ab = &scriptAbort{Code: "script_error", Message: "script threw an error"}
	defer func() {
		if recover() != nil {
			ab = &scriptAbort{Code: "script_error", Message: "script threw an error"}
		}
	}()
	if v == nil || goja.IsUndefined(v) || goja.IsNull(v) {
		return ab
	}
	if obj, ok := v.(*goja.Object); ok && obj != nil {
		e := s.newExporter(0)
		name, _ := e.ownStringProp(obj, "name", 100)
		msg, _ := e.ownStringProp(obj, "message", maxScriptError)
		if strings.HasPrefix(msg, regexpTimedOut) {
			// What follows is the whole text that was searched.
			msg = fmt.Sprintf("a regular expression took longer than %s and was stopped%s. Repeats inside a repeat, as in (a+)+, can try too many ways", scriptRegexpTimeout, lineOf(stack))
		}
		switch {
		case name != "" && msg != "":
			ab.Message = name + ": " + msg
		case msg != "":
			ab.Message = msg
		case name != "":
			ab.Message = name
		}
		if code, ok := e.ownStringProp(obj, "code", 128); ok && code != "" {
			ab.Code = clipRunes(code, 128) // a name: without the mark
		}
		if call, ok := e.ownStringProp(obj, "call", 64); ok && call != "" {
			ab.Call = clipRunes(call, 64)
		}
		if hint, ok := e.ownStringProp(obj, "hint", 500); ok {
			ab.Hint = clipRunes(hint, 500) // without the mark
		}
		return ab
	}
	if str, ok := v.(goja.String); ok {
		if str.Length() > 0 {
			ab.Message = beginning(str, maxScriptError)
		}
	} else if out, err := s.newExporter(2048).export(v); err == nil {
		if b, err := json.Marshal(out); err == nil {
			ab.Message = clipRunes(string(b), 1000)
		}
	}
	return ab
}

// beginning is at most n UTF-16 units of str and a mark when that is not all.
// Only they are converted: a script can throw a text of many megabytes.
func beginning(str goja.String, n int) string {
	if str.Length() <= n {
		return str.String()
	}
	if utf16.IsSurrogate(rune(str.CharAt(n-1))) && str.CharAt(n-1) < 0xDC00 {
		n-- // the first half of a pair
	}
	return str.Substring(0, n).String() + "…"
}

func (s *scriptRun) outcome() string {
	switch {
	case s.uncertain:
		return outcomeUnknown
	case s.delivered > 0:
		return outcomeSent
	}
	return outcomeNotSent
}

func (s *scriptRun) finish(val goja.Value, ab *scriptAbort) map[string]any {
	// The result is converted first, while the watch still runs, and the
	// counts are read only afterwards. The conversion runs no script code
	// (accessors and proxies are skipped), and if anything stopped the
	// script meanwhile, that is what the answer reports.
	var result any
	truncated := ""
	if ab == nil && s.vm != nil {
		r, err := s.newExporter(maxScriptResultBytes).export(val)
		switch {
		case errors.Is(err, errExportShape):
			truncated = err.Error()
		case errors.Is(err, errExportTooLarge):
			truncated = resultTooLarge
		case err != nil:
			ab = &scriptAbort{Code: "script_error", Message: clipRunes(err.Error(), 1000)}
		default:
			result = r
		}
	}
	if stopped := s.checkCancellation(); stopped != nil {
		ab = stopped
	}
	out := map[string]any{
		"ok":             ab == nil,
		"calls":          s.calls,
		"mutating_calls": s.mutating,
		"outputs":        s.outputs,
		"logs":           s.logs,
	}
	if s.logs == nil {
		out["logs"] = []string{}
	}
	out["outcome"] = s.outcome()
	if ab == nil {
		out["result"] = result
		if truncated != "" {
			out["result_truncated"] = true
			out["hint"] = s.truncatedHint(truncated)
		}
		if s.darkRead {
			out["hint"] = "The last read() found the screen off, so no app was in it. " + errorHints["screen_off"]
		}
	} else {
		out["error_code"] = ab.Code
		hint := ab.Hint
		if ab.failure != nil {
			hint = ab.failure.hint
		}
		if hint != "" && s.outcome() != outcomeUnknown {
			out["hint"] = hint
			if s.outcome() == outcomeSent {
				out["hint"] = afterSent(hint)
			}
		} else if s.outcome() == outcomeSent && ab.Code == "invalid_args" {
			out["hint"] = "Earlier inputs in this script were sent. Check screen_summary or phone_get_tree before retrying, and fix the invalid arguments (see droidpod://script-api)."
		}
		if ab.Call == "type" && s.uncertain {
			for k, v := range s.editStatus {
				out[k] = v
			}
		}
		out["error"] = ab.Message
		if ab.failure != nil && ab.Code == "busy" {
			mergeInto(out, ab.failure.busy)
		}
		if ab.Call != "" {
			out["failed_call"] = ab.Call
		}
		if ab.Line > 0 {
			out["line"] = ab.Line
		}
		// A step that failed (no_match, wait_timeout, a script error) is
		// easier to fix with the screen it failed on. A stop (pause,
		// revoke, a protection, the time limit) gets none.
		if ab.Thrown {
			// The script can put any code on an error it throws, so the
			// activity log gets the one the failing step itself gave.
			noteFrom(s.parent).code = "script_error"
			if ab.failure != nil {
				noteFrom(s.parent).code = ab.failure.code
			}
			if sum := s.failureScreen(ab); sum != "" {
				out["screen_summary"] = sum
			}
			// The hint tells to pick one of them.
			if ab.failure != nil && ab.failure.candidates != nil && s.canExposeScreen() {
				out["candidates"] = ab.failure.candidates
			}
		}
	}
	if len(s.messages) > 0 && s.canExposeScreen() {
		out["messages"] = s.messages
	}
	// Measured after the failure read, which is part of the run.
	out["duration_ms"] = time.Since(s.start).Milliseconds()
	// A result too big for a tool answer is dropped, not cut into
	// something that no longer parses. The screen summary goes first, so
	// the outputs and logs stay whenever they fit without it.
	for _, k := range []string{"screen_summary", "candidates"} {
		if !fitsScriptResult(out) {
			delete(out, k)
		}
	}
	if !fitsScriptResult(out) {
		delete(out, "messages")
		out["result"] = nil
		out["result_truncated"] = true
		if ab == nil && out["hint"] == nil {
			out["hint"] = s.truncatedHint(resultTooLarge)
		}
	}
	// output() has refused what is too much, so what it took stays.
	if len(s.logs) > 0 && !fitsScriptResult(out) {
		out["logs"] = []string{logCutMark}
	}
	s.layouts.tell(s.seenBefore, out)
	return out
}

// resultTooLarge is why a result was left out that has nothing wrong but its size.
var resultTooLarge = fmt.Sprintf("an answer can hold at most %d KiB, outputs and logs included", maxScriptResultBytes>>10)

// truncatedHint says why there is no result, and what to do: the inputs of the script were sent all the same.
func (s *scriptRun) truncatedHint(why string) string {
	hint := "The script ran to its end, but its result was left out: " + why + ". "
	if s.outcome() != outcomeNotSent {
		return hint + "Its inputs were sent, so do not run it again as it is: leave out what must not happen twice, " +
			"and return only what you need. A list that it read stands where the reading ended."
	}
	return hint + "Return only what you need of it."
}

func fitsScriptResult(out map[string]any) bool {
	b, err := json.Marshal(out)
	return err == nil && len(b) <= maxScriptResultBytes
}

// canExposeScreen reports whether the script is still allowed to return a
// failure screen summary (neither stopped, cancelled, paused, off, nor revoked).
func (s *scriptRun) canExposeScreen() bool {
	return s.aborted() == nil && s.ctx.Err() == nil && !s.a.isPaused() &&
		s.a.scriptPolicy().Policy != scriptPolicyOff &&
		!revokedContext(s.ctx) && !s.a.callerRevoked(s.opts.Caller)
}

// failureScreen is the screen a failed script ended on, as compact text:
// the screen the failing step's own result carried, or else one read taken
// now, while the script still holds the screen lease. It is "" when the
// script was stopped, the phone is paused, access was revoked, scripting
// was switched off, no time is left, or the read itself was refused (a
// protected app, DroidPod's own screen, a locked phone).
func (s *scriptRun) failureScreen(ab *scriptAbort) string {
	// An invalid first step needs no diagnostic RPC either.
	if ab.Code == "invalid_args" && s.calls == 0 {
		return ""
	}
	// The checks come before any screen is shown, the one the failing step
	// already brought included: a pause or revoke after it hides it too.
	if !s.canExposeScreen() {
		return ""
	}
	// A new tree would take the node_ids of the candidates away.
	if f := ab.failure; f != nil && (f.summary != "" || f.candidates != nil) {
		s.layouts.summary = f.layout
		return f.summary
	}
	if s.vm == nil {
		return ""
	}
	left := s.stepBudget(failureReadBudget)
	if left < minFailureReadBudget {
		return ""
	}
	params := map[string]any{"max_nodes": failureReadMaxNodes, "settle": "fast"}
	if s.opts.Window != nil {
		params["window"] = s.opts.Window // the lease covers nothing else
	}
	res, err := s.callPhone("get_tree", params, s.opts.LeaseTTLMs, left)
	if err != nil || !s.canExposeScreen() {
		return ""
	}
	var m map[string]any
	if json.Unmarshal(res, &m) != nil || m == nil {
		return ""
	}
	if code, _ := m["error_code"].(string); code != "" || nestedFatalCode(m) != "" {
		return ""
	}
	sc, _ := m["screen"].(map[string]any)
	if sc == nil {
		return ""
	}
	s.layouts.summary = s.layouts.shown()
	return summarizeScreen(sc)
}

// summarizeScreen renders a screen the way tool results show it, cut at a
// line boundary to maxScreenSummary bytes. A screen a guard blanked
// (screen.error) carries no tree and is rendered with its note only.
func summarizeScreen(sc map[string]any) string {
	if code, _ := sc["error"].(string); scriptFatalCodes[code] && code != "blocked_app" {
		return ""
	}
	text := renderScreen(sc)
	if len(text) <= maxScreenSummary {
		return text
	}
	cut := strings.LastIndexByte(text[:maxScreenSummary], '\n')
	if cut <= 0 {
		cut = maxScreenSummary
	}
	return strings.ToValidUTF8(text[:cut], "") + "\n…"
}

// ---------------------------------------------------------------- export

// Limits on a value leaving the script (its result, an output, a log line,
// the options of a phone function). They are enforced while the value is
// walked, so a sparse array (a[1e7] = 1) or a deep or wide object is refused
// before it is expanded, not after.
const (
	maxExportDepth   = 16
	maxExportEntries = 4096
	maxExportString  = 64 << 10
)

var (
	errExportTooLarge = errors.New("the value is too large")
	errExportShape    = fmt.Errorf("a value can have at most %d KiB in one string, %d entries in all and %d levels, and no loops: %w", maxExportString>>10, maxExportEntries, maxExportDepth, errExportTooLarge)
	proxyExportType   = reflect.TypeOf(goja.Proxy{})
)

// exporter turns a JS value into plain JSON values (nil, bool, int64,
// float64, string, []any, map[string]any), the way JSON.stringify would,
// within a budget. It never runs script code: accessor properties and
// proxies are skipped, and only an Array's own length is read.
// strictDefinedKeys are option keys whose silent omission on JS undefined
// would retarget an action (e.g. typing into the focused field instead of
// node_id, clicking anywhere instead of within, scrolling down instead of a
// swipe, or submitting without text) or answer for another window or app.
var strictDefinedKeys = keySet(
	"node_id", "target", "within", "text", "editable", "clickable",
	"desc", "hint", "text_regex", "res_id", "class", "index", "exact",
	"package", "text_gone", "wait_package", "until_text", "direction",
	"item_res_id", "group_selector", "stop_on_text", "stop_regex", "replace",
	"from_node_id", "from", "to_node_id", "to",
	"coord_space", "screenshot_id", "window", "beside", "package_filter",
	"x", "y", "x1", "y1", "x2", "y2", "center_x", "center_y", "via",
)

type exporter struct {
	s                   *scriptRun
	entries             int
	bytes               int
	stack               map[*goja.Object]bool
	rejectUndefinedKeys map[string]bool
}

type undefinedPropError struct {
	key string
}

func (e undefinedPropError) Error() string {
	return e.key + " is undefined"
}

func (s *scriptRun) newExporter(maxBytes int) *exporter {
	return &exporter{s: s, entries: maxExportEntries, bytes: maxBytes, stack: map[*goja.Object]bool{}}
}

// exportOmit marks a value JSON.stringify leaves out of an object
// (undefined, a function, an accessor).
type exportOmit struct{}

func (e *exporter) export(v goja.Value) (out any, err error) {
	defer func() {
		if r := recover(); r != nil {
			out, err = nil, fmt.Errorf("the value could not be converted: %v", r)
		}
	}()
	out, err = e.value(v, 0)
	if _, omit := out.(exportOmit); omit {
		out = nil
	}
	return out, err
}

func (e *exporter) spend(n int) error {
	e.bytes -= n
	if e.bytes < 0 {
		return errExportTooLarge
	}
	return nil
}

func (e *exporter) value(v goja.Value, depth int) (any, error) {
	if v == nil || goja.IsUndefined(v) {
		return exportOmit{}, nil
	}
	if goja.IsNull(v) {
		return nil, e.spend(4)
	}
	obj, isObj := v.(*goja.Object)
	if !isObj {
		switch x := v.Export().(type) {
		case bool:
			return x, e.spend(5)
		case int64:
			return x, e.spend(20)
		case float64:
			if math.IsNaN(x) || math.IsInf(x, 0) {
				return nil, e.spend(4)
			}
			return x, e.spend(24)
		case string:
			if len(x) > maxExportString {
				return nil, errExportShape
			}
			return x, e.spend(len(x) + 2)
		case *big.Int:
			if e.rejectUndefinedKeys != nil {
				return nil, errors.New("BigInt is not a JSON option")
			}
			str := x.String()
			return str, e.spend(len(str) + 2)
		}
		return exportOmit{}, nil // a symbol
	}
	if depth >= maxExportDepth || e.stack[obj] {
		return nil, errExportShape
	}
	// When exporting options, never convert a Map, typed array or other
	// exotic object into an empty set of options. Check proxies before
	// inspecting the prototype. Leave result and log conversion unchanged.
	if e.rejectUndefinedKeys != nil {
		// An option can hold a plain array (the points of pixels), but the
		// options themselves are never one.
		list := depth > 0 && obj.ExportType() == reflect.TypeOf([]any{}) && obj.ClassName() == "Array"
		if !list && (obj.ExportType() != reflect.TypeOf(map[string]any{}) || obj.ClassName() != "Object") {
			return nil, errOptionObject
		}
		if proto := obj.Prototype(); !list && proto != nil && proto != e.s.objectPrototype {
			return nil, errOptionObject
		}
	}
	if obj.ExportType() == proxyExportType {
		return exportOmit{}, nil
	}
	if p := promiseOf(obj); p != nil && p.State() == goja.PromiseStateFulfilled {
		e.stack[obj] = true
		defer delete(e.stack, obj)
		return e.value(p.Result(), depth+1)
	}
	switch obj.ClassName() {
	case "Function", "AsyncFunction", "GeneratorFunction":
		return exportOmit{}, nil
	case "Date":
		if t, ok := obj.Export().(time.Time); ok {
			str := t.UTC().Format("2006-01-02T15:04:05.000Z")
			return str, e.spend(len(str) + 2)
		}
		return nil, e.spend(4)
	case "Array":
		e.stack[obj] = true
		defer delete(e.stack, obj)
		return e.array(obj, depth)
	case "Object", "Error":
		// A typed array or an ArrayBuffer also reports Object; its
		// elements are not walked.
		if t := obj.ExportType(); t != nil && t.Kind() != reflect.Map {
			return map[string]any{}, e.spend(2)
		}
		e.stack[obj] = true
		defer delete(e.stack, obj)
		return e.object(obj, depth)
	}
	// Map, Set, RegExp, Promise, wrappers: JSON.stringify gives {} for most.
	return map[string]any{}, e.spend(2)
}

func (e *exporter) array(obj *goja.Object, depth int) (any, error) {
	n := obj.Get("length").ToInteger()
	if n < 0 || n > int64(e.entries) {
		return nil, errExportShape
	}
	e.entries -= int(n)
	if err := e.spend(2 + int(n)); err != nil {
		return nil, err
	}
	out := make([]any, 0, n)
	for i := int64(0); i < n; i++ {
		v, ok := e.prop(obj, strconv.FormatInt(i, 10))
		if !ok {
			out = append(out, nil)
			continue
		}
		x, err := e.value(v, depth+1)
		if err != nil {
			return nil, err
		}
		if _, omit := x.(exportOmit); omit {
			x = nil
		}
		out = append(out, x)
	}
	return out, nil
}

func (e *exporter) object(obj *goja.Object, depth int) (any, error) {
	keys := obj.Keys()
	if len(keys) > e.entries {
		return nil, errExportShape
	}
	if e.rejectUndefinedKeys != nil && (len(obj.GetOwnPropertyNames()) != len(keys) || len(obj.Symbols()) != 0) {
		return nil, errOptionObject
	}
	e.entries -= len(keys)
	if err := e.spend(2); err != nil {
		return nil, err
	}
	out := make(map[string]any, len(keys))
	for _, k := range keys {
		v, ok := e.prop(obj, k)
		if !ok {
			if e.rejectUndefinedKeys != nil {
				return nil, errOptionObject
			}
			continue
		}
		if e.rejectUndefinedKeys[k] && (v == nil || goja.IsUndefined(v)) {
			return nil, undefinedPropError{key: k}
		}
		x, err := e.value(v, depth+1)
		if err != nil {
			return nil, err
		}
		if _, omit := x.(exportOmit); omit {
			if e.rejectUndefinedKeys != nil && !goja.IsUndefined(v) {
				return nil, undefinedPropError{key: k}
			}
			continue
		}
		if err := e.spend(len(k) + 4); err != nil {
			return nil, err
		}
		out[k] = x
	}
	return out, nil
}

// prop reads an own data property through the built-in
// Object.getOwnPropertyDescriptor. An accessor is skipped, so no getter
// runs (and no phone function can be called) while a value is converted.
// Keys on the descriptor itself are checked via desc.Keys() so getters placed
// on Object.prototype cannot fire either.
func (e *exporter) prop(obj *goja.Object, key string) (goja.Value, bool) {
	if e.s.gopd == nil {
		return nil, false
	}
	d, err := e.s.gopd(goja.Undefined(), obj, e.s.vm.ToValue(key))
	if err != nil {
		panic(err)
	}
	desc, ok := d.(*goja.Object)
	if !ok {
		return nil, false
	}
	hasValue := false
	for _, k := range desc.Keys() {
		switch k {
		case "get", "set":
			return nil, false
		case "value":
			hasValue = true
		}
	}
	if !hasValue {
		return nil, false
	}
	return desc.Get("value"), true
}

// ownStringProp is the beginning of an own property that is a string.
func (e *exporter) ownStringProp(obj *goja.Object, key string, n int) (string, bool) {
	v, _ := e.prop(obj, key)
	str, ok := v.(goja.String)
	if !ok {
		return "", false
	}
	return beginning(str, n), true
}

// exportJSON converts v within maxBytes and returns it as plain JSON values.
func (s *scriptRun) exportJSON(v goja.Value, maxBytes int) (any, error) {
	return s.newExporter(maxBytes).export(v)
}

// plain makes an ordinary JS value of what a step answers, as JSON.parse would,
// with the keys always in the same order. A Go map handed to the engine as it
// is lists them in another order each time, so JSON.stringify of two equal
// answers differs. Each look at a part of it is also a new object: indexOf
// finds nothing, push is lost, and JSON.stringify never ends once the script
// has linked it to itself. It would be ours as well, for the script to change.
func (s *scriptRun) plain(v any) goja.Value {
	switch x := v.(type) {
	case map[string]any:
		obj := s.vm.NewObject()
		for _, k := range slices.Sorted(maps.Keys(x)) {
			// Defined, not set: that asks no setter the script put on Object.prototype.
			if err := obj.DefineDataProperty(k, s.plain(x[k]), goja.FLAG_TRUE, goja.FLAG_TRUE, goja.FLAG_TRUE); err != nil {
				panic(err)
			}
		}
		return obj
	case []any:
		items := make([]any, len(x))
		for i, item := range x {
			items[i] = s.plain(item)
		}
		return s.vm.NewArray(items...)
	case nil, bool, string, float64, int, int64:
		return s.vm.ToValue(x)
	}
	// What tsfunnel itself adds, such as its locks, has other types.
	var m any
	if b, err := json.Marshal(v); err != nil || json.Unmarshal(b, &m) != nil {
		return goja.Undefined()
	}
	return s.plain(m)
}

// ---------------------------------------------------------------- the API

func (s *scriptRun) install() error {
	vm := s.vm
	s.objectPrototype = vm.NewObject().Prototype()
	if gopd, ok := goja.AssertFunction(vm.Get("Object").ToObject(vm).Get("getOwnPropertyDescriptor")); ok {
		s.gopd = gopd
	} else {
		return errors.New("Object.getOwnPropertyDescriptor is missing")
	}
	set := func(name string, fn func(goja.FunctionCall) goja.Value) error {
		return vm.Set(name, fn)
	}
	phone := func(name, action string, mutating bool, build func(goja.FunctionCall) map[string]any, post func(map[string]any) goja.Value) func(goja.FunctionCall) goja.Value {
		return func(call goja.FunctionCall) goja.Value {
			if !s.preflight(name, mutating) {
				return goja.Undefined()
			}
			// Reject a stray options argument instead of dropping it.
			maxArgs := 2
			switch action {
			case "status", "get_tree", "drag", "list_apps", "get_notifications", "reply_notification", "notification_action", "read_list", "get_pixels", "ocr":
				maxArgs = 1
			}
			if len(call.Arguments) > maxArgs {
				outcome := ""
				if mutating {
					outcome = outcomeNotSent
				}
				s.throw(name, "invalid_args", outcome, fmt.Sprintf("expected at most %d arguments.", maxArgs), nil)
			}
			params := build(call)
			res := s.call(name, action, mutating, params)
			if res == nil {
				return goja.Undefined()
			}
			if post != nil {
				return post(res)
			}
			return s.plain(res)
		}
	}
	firstObj := func(name string, mutating bool) func(goja.FunctionCall) map[string]any {
		return func(call goja.FunctionCall) map[string]any {
			return s.objArg(name, mutating, call.Argument(0))
		}
	}

	fns := map[string]func(goja.FunctionCall) goja.Value{
		"status": phone("status", "status", false, firstObj("status", false), func(res map[string]any) goja.Value {
			if s.a.lease != nil {
				if snap := s.a.lease.snapshot(s.opts.Caller.agentKey()); snap != nil {
					res["screen_lease"] = snap.toMap()
				}
				res["locks"] = s.a.lease.locksSnapshot(s.opts.Caller.agentKey())
			}
			res["scripts"] = s.a.scriptsStatus()
			res["resources"] = mcpResourceURIs()
			return s.plain(res)
		}),
		"exists": func(call goja.FunctionCall) goja.Value {
			if !s.preflight("exists", false) {
				return goja.Undefined()
			}
			p := s.selectorArg("exists", false, call.Argument(0), "text", false)
			s.mergeOpts("exists", false, p, s.objArg("exists", false, call.Argument(1)))
			if _, ok := p["max"]; !ok {
				p["max"] = 1
			}
			res := s.call("exists", "find", false, p)
			if res == nil {
				return goja.Undefined()
			}
			n := 0
			if f, ok := res["count"].(float64); ok {
				n = int(f)
			} else if arr, ok := res["matches"].([]any); ok {
				n = len(arr)
			}
			return vm.ToValue(n > 0)
		},
		"waitGone": func(call goja.FunctionCall) goja.Value {
			if !s.preflight("waitGone", false) {
				return goja.Undefined()
			}
			p := s.selectorArg("waitGone", false, call.Argument(0), "text", false)
			s.mergeOpts("waitGone", false, p, s.objArg("waitGone", false, call.Argument(1)))
			p["gone"] = true
			p["return_tree"] = false
			res := s.call("waitGone", "wait", false, p)
			if res == nil {
				return goja.Undefined()
			}
			if m, _ := res["matched"].(bool); !m {
				s.throwIfSlow("waitGone", res)
				s.throw("waitGone", "wait_timeout", "", "the condition still held within timeout_ms", res)
				return goja.Undefined()
			}
			return vm.ToValue(true)
		},
		"pixels": phone("pixels", "get_pixels", false, firstObj("pixels", false), nil),
		"ocr":    phone("ocr", "ocr", false, firstObj("ocr", false), nil),
		"pixel": func(call goja.FunctionCall) goja.Value {
			if !s.preflight("pixel", false) {
				return goja.Undefined()
			}
			p := map[string]any{}
			arg0 := call.Argument(0)
			if _, isObj := arg0.(*goja.Object); isObj {
				p = s.objArg("pixel", false, arg0)
				if _, hasX := p["x"]; hasX {
					if _, hasPts := p["points"]; !hasPts {
						q := map[string]any{"points": []any{map[string]any{"x": p["x"], "y": p["y"]}}}
						if v, ok := p["window"]; ok {
							q["window"] = v
						}
						if v, ok := p["coord_space"]; ok {
							q["coord_space"] = v
						}
						p = q
					}
				}
			} else {
				xv, okx := arg0.Export().(int64)
				yv, oky := call.Argument(1).Export().(int64)
				if !okx {
					xf, fx := arg0.Export().(float64)
					if fx && !math.IsNaN(xf) {
						xv, okx = int64(math.Round(xf)), true
					}
				}
				if !oky {
					yf, fy := call.Argument(1).Export().(float64)
					if fy && !math.IsNaN(yf) {
						yv, oky = int64(math.Round(yf)), true
					}
				}
				if !okx || !oky {
					s.throw("pixel", "invalid_args", "", "pixel expects (x, y, opts?) or ({x, y, window?}).", nil)
					return goja.Undefined()
				}
				p["points"] = []any{map[string]any{"x": xv, "y": yv}}
				s.mergeOpts("pixel", false, p, s.objArg("pixel", false, call.Argument(2)))
			}
			res := s.call("pixel", "get_pixels", false, p)
			if res == nil {
				return goja.Undefined()
			}
			colors, _ := res["colors"].([]any)
			if len(colors) == 0 {
				return goja.Null()
			}
			return s.plain(colors[0])
		},
		"read": phone("read", "get_tree", false, func(call goja.FunctionCall) map[string]any {
			p := map[string]any{"format": "json"}
			mergeInto(p, s.objArg("read", false, call.Argument(0)))
			return p
		}, func(res map[string]any) goja.Value {
			if sc, ok := res["screen"].(map[string]any); ok {
				if f, _ := sc["format"].(string); f == "json" {
					delete(sc, "format")
				}
				s.darkRead = sc["screen_on"] == false // as in treeNote: a lock screen or a bar may still be in it
				if sc["error"] == "screen_off" {
					sc["hint"] = errorHints["screen_off"]
				}
				return s.plain(sc)
			}
			return s.plain(res)
		}),
		"find": phone("find", "find", false, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("find", false, call.Argument(0), "text", false)
			s.mergeOpts("find", false, p, s.objArg("find", false, call.Argument(1)))
			return p
		}, nil),
		"click": phone("click", "click", true, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("click", true, call.Argument(0), "text", true)
			s.mergeOpts("click", true, p, s.objArg("click", true, call.Argument(1)))
			if v := p["return_screenshot"]; v != nil && v != false {
				s.throw("click", "invalid_args", outcomeNotSent, "Use phone_click outside a script to return an image.", nil)
			}
			return p
		}, nil),
		"type": phone("type", "type", true, func(call goja.FunctionCall) map[string]any {
			p := map[string]any{}
			arg0 := call.Argument(0)
			if arg0 != nil && !goja.IsUndefined(arg0) {
				if _, isObj := arg0.(*goja.Object); isObj {
					p = s.objArg("type", true, arg0)
				} else if str, ok := arg0.Export().(string); ok {
					p["text"] = str
				} else {
					s.throw("type", "invalid_args", outcomeNotSent, "expected a text string or options object.", nil)
				}
			}
			opts := s.objArg("type", true, call.Argument(1))
			s.mergeOpts("type", true, p, opts)
			return p
		}, nil),
		"scroll": phone("scroll", "scroll", true, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("scroll", true, call.Argument(0), "direction", false)
			s.mergeOpts("scroll", true, p, s.objArg("scroll", true, call.Argument(1)))
			return p
		}, nil),
		"drag": phone("drag", "drag", true, func(call goja.FunctionCall) map[string]any {
			p := s.objArg("drag", true, call.Argument(0))
			if v := p["return_screenshot"]; v != nil && v != false {
				s.throw("drag", "invalid_args", outcomeNotSent, "Use phone_drag outside a script to return an image.", nil)
			}
			return p
		}, nil),
		"pinch": phone("pinch", "pinch", true, func(call goja.FunctionCall) map[string]any {
			p := map[string]any{}
			if arg := call.Argument(0); arg != nil && !goja.IsUndefined(arg) {
				if _, isObj := arg.(*goja.Object); isObj {
					p = s.objArg("pinch", true, arg)
				} else if x, ok := arg.Export().(int64); ok {
					p["scale"] = float64(x)
				} else if x, ok := arg.Export().(float64); ok {
					p["scale"] = x
				} else {
					s.throw("pinch", "invalid_args", outcomeNotSent, "expected a scale number or options object.", nil)
				}
			}
			s.mergeOpts("pinch", true, p, s.objArg("pinch", true, call.Argument(1)))
			if v := p["return_screenshot"]; v != nil && v != false {
				s.throw("pinch", "invalid_args", outcomeNotSent, "Use phone_pinch outside a script to return an image.", nil)
			}
			return p
		}, nil),
		"key": phone("key", "key", true, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("key", true, call.Argument(0), "key", false)
			s.mergeOpts("key", true, p, s.objArg("key", true, call.Argument(1)))
			return p
		}, nil),
		"wait": phone("wait", "wait", false, func(call goja.FunctionCall) map[string]any {
			p := map[string]any{"return_tree": false}
			// wait("Done") is wait({text: "Done"}); an object is a condition
			// or a selector, and a second object adds options (timeout_ms).
			arg0 := s.selectorArg("wait", false, call.Argument(0), "text", false)
			s.mergeOpts("wait", false, arg0, s.objArg("wait", false, call.Argument(1)))
			mergeInto(p, arg0)
			return p
		}, func(res map[string]any) goja.Value {
			if m, _ := res["matched"].(bool); !m {
				s.throwIfSlow("wait", res)
				s.throw("wait", "wait_timeout", "", "the condition did not hold within timeout_ms", res)
			}
			return s.plain(res)
		}),
		"globalAction": phone("globalAction", "global_action", true, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("globalAction", true, call.Argument(0), "action", false)
			s.mergeOpts("globalAction", true, p, s.objArg("globalAction", true, call.Argument(1)))
			return p
		}, nil),
		"openApp": phone("openApp", "open_app", true, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("openApp", true, call.Argument(0), "app", false)
			s.mergeOpts("openApp", true, p, s.objArg("openApp", true, call.Argument(1)))
			return p
		}, nil),
		"openUrl": phone("openUrl", "open_url", true, func(call goja.FunctionCall) map[string]any {
			p := s.selectorArg("openUrl", true, call.Argument(0), "url", false)
			s.mergeOpts("openUrl", true, p, s.objArg("openUrl", true, call.Argument(1)))
			return p
		}, nil),
		"apps": phone("apps", "list_apps", false, func(call goja.FunctionCall) map[string]any {
			return s.selectorArg("apps", false, call.Argument(0), "query", false)
		}, nil),
		"notifications":     phone("notifications", "get_notifications", false, firstObj("notifications", false), nil),
		"replyNotification": phone("replyNotification", "reply_notification", true, firstObj("replyNotification", true), nil),
		"readList":          phone("readList", "read_list", true, firstObj("readList", true), nil),
		// Without the whole screen, as in a script for one window, it opens no app (needs_screen).
		"notificationAction": phone("notificationAction", "notification_action", true, firstObj("notificationAction", true), nil),
		// readField runs in JS. Give it only checked own data properties,
		// without inherited defaults or getters from Object.prototype.
		"__readFieldOptions": func(call goja.FunctionCall) goja.Value {
			opts := s.objArg("readField", false, call.Argument(0))
			out := vm.CreateObject(nil)
			for k, v := range opts {
				switch k {
				case "take", "regex", "flags", "index", "max_chars", "offset", "window", "within", "settle":
					if err := out.Set(k, s.plain(v)); err != nil {
						panic(err)
					}
				default:
					s.throw("readField", "invalid_args", "", "unknown option "+k, nil)
				}
			}
			return out
		},
		"sleep":  s.sleep,
		"log":    s.log,
		"output": s.output,
	}
	for name, fn := range fns {
		if err := set(name, fn); err != nil {
			return err
		}
	}
	// args is a frozen copy: the script can read it but changes nothing.
	argsJSON, err := json.Marshal(s.opts.Args)
	if err != nil || s.opts.Args == nil {
		argsJSON = []byte("{}")
	}
	if err := vm.Set("__argsJSON", string(asWritten(s.ctx, argsJSON))); err != nil {
		return err
	}
	_, err = vm.RunString(scriptPrelude)
	return err
}

// scriptPrelude defines what is easier said in JavaScript.
const scriptPrelude = `
(function (g) {
  function deepFreeze(o) {
    if (o && typeof o === 'object' && !Object.isFrozen(o)) {
      Object.freeze(o);
      Object.keys(o).forEach(function (k) { deepFreeze(o[k]); });
    }
    return o;
  }
  g.args = deepFreeze(JSON.parse(g.__argsJSON));
  delete g.__argsJSON;
  var log = g.log;
  g.console = Object.freeze({ log: log, info: log, warn: log, error: log, debug: log });
  var toldOfCut = false;
  var readFieldOptions = g.__readFieldOptions;
  delete g.__readFieldOptions;
  g.readField = function (selector, opts) {
    if (arguments.length > 2) {
      var extra = new Error('readField: expected at most two arguments');
      extra.code = 'invalid_args'; extra.call = 'readField';
      throw extra;
    }
    opts = readFieldOptions(opts);
    var take = opts.take;
    if (take !== undefined &&
        ['text', 'desc', 'hint', 'res_id', 'class', 'state', 'checked', 'value', 'error'].indexOf(take) < 0) {
      var bad = new Error('readField: take must be one of text, desc, hint, res_id, class, state, checked, value, error');
      bad.code = 'invalid_args'; bad.call = 'readField';
      throw bad;
    }
    if (opts.index !== undefined &&
        (typeof opts.index !== 'number' || opts.index < 0 || opts.index > 2147483647 || Math.floor(opts.index) !== opts.index)) {
      var badIdx = new Error('readField: index must be an integer >= 0');
      badIdx.code = 'invalid_args'; badIdx.call = 'readField';
      throw badIdx;
    }
    if (opts.regex !== undefined && typeof opts.regex !== 'string') {
      var badRe = new Error('readField: regex must be a string');
      badRe.code = 'invalid_args'; badRe.call = 'readField';
      throw badRe;
    }
    if (opts.flags !== undefined && typeof opts.flags !== 'string') {
      var badFl = new Error('readField: flags must be a string');
      badFl.code = 'invalid_args'; badFl.call = 'readField';
      throw badFl;
    }
    var re;
    if (opts.flags !== undefined && opts.regex === undefined) {
      var missing = new Error('readField: flags require regex');
      missing.code = 'invalid_args'; missing.call = 'readField';
      throw missing;
    }
    if (opts.regex !== undefined) {
      try { re = new RegExp(opts.regex, opts.flags); }
      catch (err) {
        var invalid = new Error('readField: invalid regex or flags');
        invalid.code = 'invalid_args'; invalid.call = 'readField';
        throw invalid;
      }
    }
    var part = {};
    ['max_chars', 'offset', 'window', 'within', 'settle'].forEach(function (k) {
      if (opts[k] !== undefined) part[k] = opts[k];
    });
    var r = g.find(selector, part);
    var i = opts.index || 0, one = r && r.matches && r.matches[i];
    // Of a part of the screen nobody knows which match is the first. Of one match only the label can be missing.
    if (r && r.app_slow || one && one.app_slow && (take ? take === 'text' : !one.desc && !one.desc_length)) {
      var slow = new Error('readField: the app was slow to answer, so only part of the screen was read');
      slow.code = 'app_slow'; slow.call = 'readField'; slow.result = r;
      throw slow;
    }
    if (!r || !r.matches || r.matches.length <= i) {
      var said = String(JSON.stringify(selector));
      if (said.length > 120) said = said.slice(0, 119) + '…';
      var e = new Error('no node matches ' + said + (i ? ' at index ' + i : ''));
      e.code = 'no_match'; e.call = 'readField'; e.result = r;
      if (r && r.hint) e.hint = r.hint;
      throw e;
    }
    var m = r.matches[i];
    // What an input holds is its text; only a slider has a value of its own.
    if (take === 'value' && m.value == null && m.editable && !m.password) take = 'text';
    // An offset past the end of a text leaves it empty: that is not a node without one.
    // A button can have its words in it: label is what read() shows of it then.
    var said = m.text || (m.text_length || opts.offset && !m.label_length ? '' : m.label);
    var v = take ? (take === 'text' ? said : m[take]) : (m.text || (m.text_length ? '' : m.desc || (m.desc_length ? '' : said)));
    if (v === undefined || v === null) v = '';
    var key = take || (m.text || m.text_length ? 'text' : 'desc');
    if (m[key + '_may_be_cut'] && !toldOfCut) {
      toldOfCut = true;
      log('readField: Android may have left out the end of this text (' + key + '_may_be_cut)');
    }
    if (re) {
      var mm = re.exec(v);
      if (!mm) return null;
      return mm.length > 1 && mm[1] !== undefined ? mm[1] : mm[0];
    }
    return v;
  };
  var hasOwn = Object.prototype.hasOwnProperty;
  // Hands an option on as it was given: the step refuses one that is undefined.
  function pass(opts, key, step) {
    if (key in Object(opts)) step[key] = opts[key];
    return step;
  }
  function argError(fn, msg) {
    var e = new Error(fn + ': ' + msg);
    e.code = 'invalid_args'; e.call = fn;
    return e;
  }
  g.parseColor = function (fn, color) {
    if (Array.isArray(color)) {
      if (color.length < 3) throw argError(fn, 'color array needs r, g and b');
      return { r: Number(color[0]), g: Number(color[1]), b: Number(color[2]) };
    }
    if (typeof color === 'object' && color !== null) {
      if (typeof color.r === 'number' && typeof color.g === 'number' && typeof color.b === 'number') {
        return { r: color.r, g: color.g, b: color.b };
      }
      if (typeof color.hex === 'string') color = color.hex;
    }
    if (typeof color === 'string') {
      var s = color.replace(/^\s+|\s+$/g, '');
      if (s.charAt(0) === '#') s = s.slice(1);
      if (s.length === 3) s = s[0] + s[0] + s[1] + s[1] + s[2] + s[2];
      if (!/^[0-9a-fA-F]{6}$/.test(s)) throw argError(fn, 'color must be #RRGGBB, [r,g,b] or {r,g,b}');
      return { r: parseInt(s.slice(0, 2), 16), g: parseInt(s.slice(2, 4), 16), b: parseInt(s.slice(4, 6), 16) };
    }
    throw argError(fn, 'color must be #RRGGBB, [r,g,b] or {r,g,b}');
  };
  g.matchPixel = function (x, y, color, opts) {
    opts = opts || {};
    var want = g.parseColor('matchPixel', color);
    var tol = opts.tolerance === undefined ? 16 : Number(opts.tolerance);
    if (!(tol >= 0)) throw argError('matchPixel', 'tolerance must be 0..255');
    if (tol > 255) tol = 255;
    var px = g.pixel(pass(opts, 'coord_space', pass(opts, 'window', { x: x, y: y })));
    if (!px) return false;
    return Math.abs(px.r - want.r) <= tol && Math.abs(px.g - want.g) <= tol && Math.abs(px.b - want.b) <= tol;
  };
  g.waitPixel = function (x, y, color, opts) {
    opts = opts || {};
    var timeout = opts.timeout_ms === undefined ? 5000 : Number(opts.timeout_ms);
    var interval = opts.interval_ms === undefined ? 200 : Number(opts.interval_ms);
    if (!(timeout >= 0) || timeout > 10000 || !(interval >= 1)) {
      throw argError('waitPixel', 'timeout_ms must be 0..10000 and interval_ms >= 1');
    }
    if (interval < 50) interval = 50;
    var wantPresent = opts.present !== false;
    var end = Date.now() + timeout;
    while (true) {
      var hit = g.matchPixel(x, y, color, opts);
      if (wantPresent ? hit : !hit) return { matched: true, present: hit };
      if (Date.now() >= end) {
        var e = new Error('waitPixel: condition did not hold within timeout_ms');
        e.code = 'wait_timeout'; e.call = 'waitPixel';
        throw e;
      }
      g.sleep(Math.ceil(Math.min(interval, 5000, Math.max(1, end - Date.now()))));
    }
  };
  // The window is another client's, its app does not answer, the screen is dark, or the call is wrong. An input of
  // the phone still running is no reason.
  function cannotGoOn(e) {
    return e && (e.code === 'invalid_args' || e.code === 'app_slow' || e.code === 'screen_off' || e.code === 'busy' && e.result && e.result.busy_by);
  }
  g.dismissAd = function (opts) {
    opts = opts || {};
    var maxRounds = opts.max_rounds === undefined ? 3 : Number(opts.max_rounds);
    if (!(maxRounds >= 1) || maxRounds > 10) throw argError('dismissAd', 'max_rounds must be 1..10');
    var attempts = 0;
    // Each pattern names the whole label: a selector's text or desc would also find "Close <title> tab".
    var selectors = [
      { text_regex: '^(?i)\\s*(x|[×✕✖]|close|skip|no thanks|not now|later)\\s*$' },
      { text_regex: '^(?i)\\s*((close|skip|dismiss)( .{1,20})? (ads?|advert|advertisement)|((ad|interstitial) )?close button)\\s*$' },
      { text_regex: '^\\s*(닫기|나중에|건너뛰기|광고 ?(닫기|건너뛰기))\\s*$' },
      { res_id: 'close' }, { res_id: 'btn_close' }, { res_id: 'ad_close' }
    ];
    function look() {
      try { return g.read(pass(opts, 'window', { max_nodes: 300 })) || {}; } catch (e) {
        if (cannotGoOn(e) || e && (e.code === 'window_not_found' || e.code === 'ambiguous_window')) throw e;
        return {};
      }
    }
    function shows(s) {
      return JSON.stringify((s.nodes || []).map(function (n) { return [n['class'], n.text, n.desc, n.bounds]; }));
    }
    function same(a, b) {
      return a['class'] === b['class'] && (a.res_id || '') === (b.res_id || '') && String(a.bounds) === String(b.bounds);
    }
    // Whether something larger to press that comes later in the page, such as the advert itself, lies over part of m.
    function under(m, at, nodes) {
      var b = m.bounds || [];
      return at >= 0 && nodes.slice(at + 1).some(function (n) {
        var c = n.bounds || [];
        return n.clickable && (c[2] - c[0]) * (c[3] - c[1]) > (b[2] - b[0]) * (b[3] - b[1]) &&
          Math.min(b[2], c[2]) - Math.max(b[0], c[0]) > 2 && Math.min(b[3], c[3]) - Math.max(b[1], c[1]) > 2;
      });
    }
    function trySel(sel, nodes) {
      var o = {};
      for (var k in sel) if (hasOwn.call(sel, k)) o[k] = sel[k];
      pass(opts, 'window', o);
      attempts++;
      var best = null, at = -1;
      try {
        g.find(o).matches.forEach(function (m) {
          var i = nodes.length - 1;
          while (i >= 0 && !same(nodes[i], m)) i--;
          if (m.offscreen || i < at || under(m, i, nodes)) return;
          best = m; at = i;
        });
        if (!best) return null;
        g.click(pass(opts, 'window', { node_id: best.node_id, return_tree: false, settle: 'fast' }));
      } catch (e) {
        if (cannotGoOn(e)) throw e;
        return null;
      }
      var gone = false;
      for (var n = 0; n < 5 && !gone; n++) {
        if (n > 0) g.sleep(200);
        try { gone = !g.find(o).matches.some(function (m) { return same(m, best); }); } catch (e) {
          if (cannotGoOn(e)) throw e;
          gone = e.code === 'window_not_found';
        }
      }
      return { dismissed: gone, method: 'node', attempts: attempts, match: best };
    }
    for (var r = 0; r < maxRounds; r++) {
      var sc = look(), w = sc.window || null;
      for (var i = 0; i < selectors.length; i++) {
        var done = trySel(selectors[i], sc.nodes || []);
        if (done) return done;
      }
      if (opts.allow_corner === false) break;
      if (!w) {
        try {
          var st = g.status();
          if (st && st.screen_size && st.screen_size.length === 2) {
            w = { bounds: [0, 0, st.screen_size[0], st.screen_size[1]] };
          }
        } catch (e2) {}
      }
      if (w && w.bounds && w.bounds.length === 4) {
        var ww = w.bounds[2] - w.bounds[0], wh = w.bounds[3] - w.bounds[1];
        var dx = Math.max(18, Math.min(72, Math.round(Math.min(ww, wh) * 0.055)));
        var cx = w.bounds[2] - dx, cy = w.bounds[1];
        var pts = [[cx, cy + dx], [cx, cy + Math.round(dx * 1.7)]];
        for (var j = 0; j < pts.length; j++) {
          var c = pass(opts, 'window', { x: pts[j][0], y: pts[j][1], return_tree: false, settle: 'fast' });
          attempts++;
          try { g.click(c); } catch (e) {
            if (cannotGoOn(e)) throw e;
            continue;
          }
          g.sleep(400);
          // Nobody knows what was there. When something is different now, the caller has to look at what.
          return { dismissed: shows(look()) !== shows(sc) ? null : false, method: 'corner', attempts: attempts, x: c.x, y: c.y };
        }
      }
      g.sleep(150);
    }
    return { dismissed: false, method: null, attempts: attempts };
  };
})(this);
`

func mergeInto(dst, src map[string]any) {
	for k, v := range src {
		dst[k] = v
	}
}

// mergeOpts merges a second options map into dst, throwing invalid_args if any
// key is supplied in both arguments instead of silently overwriting.
func (s *scriptRun) mergeOpts(name string, mutating bool, dst, src map[string]any) {
	if len(src) == 0 {
		return
	}
	var dup []string
	for k := range src {
		if _, exists := dst[k]; exists {
			dup = append(dup, k)
		}
	}
	if len(dup) > 0 {
		sort.Strings(dup)
		outcome := ""
		if mutating {
			outcome = outcomeNotSent
		}
		s.throw(name, "invalid_args", outcome, fmt.Sprintf("duplicate argument %s in both arguments.", strings.Join(dup, ", ")), nil)
	}
	mergeInto(dst, src)
}

var errOptionObject = errors.New("pass a plain options object like {} with enumerable string keys and no getters")

// objArg reads an options object. Anything other than undefined or a
// plain JS object (such as a string, number, boolean or Array), explicit
// undefined on targeting/coordinate/text keys (strictDefinedKeys), or an object
// too large to send is thrown as invalid_args.
func (s *scriptRun) objArg(name string, mutating bool, v goja.Value) map[string]any {
	if v == nil || goja.IsUndefined(v) {
		return map[string]any{}
	}
	outcome := ""
	if mutating {
		outcome = outcomeNotSent
	}
	if _, ok := v.(*goja.Object); !ok {
		s.throw(name, "invalid_args", outcome, errOptionObject.Error(), nil)
	}
	e := s.newExporter(maxScriptResultBytes)
	e.rejectUndefinedKeys = strictDefinedKeys
	x, err := e.export(v)
	if err != nil {
		if errors.Is(err, errOptionObject) {
			s.throw(name, "invalid_args", outcome, err.Error(), nil)
		}
		var ue undefinedPropError
		if errors.As(err, &ue) {
			if ue.key == "node_id" {
				s.throw(name, "invalid_args", outcome, "node_id must not be undefined (read().nodes[] uses node_id, not id).", nil)
			}
			s.throw(name, "invalid_args", outcome, fmt.Sprintf("%s must not be undefined. Verify the intended value before retrying.", ue.key), nil)
		}
		s.throw(name, "invalid_args", outcome, "the options object is too large or cannot be sent", nil)
	}
	// A round trip through JSON gives the phone plain values only.
	b, err := json.Marshal(x)
	if err != nil {
		s.throw(name, "invalid_args", outcome, "options must be an object.", nil)
	}
	var m map[string]any
	if json.Unmarshal(b, &m) != nil || m == nil {
		s.throw(name, "invalid_args", outcome, "options must be an object.", nil)
	}
	return m
}

// selectorArg reads the first argument of a phone function: a plain object is
// taken as it is, a finite integer as node_id when allowNodeID is true, and a
// string as the value of key. Other types (such as booleans, arrays or a number
// where node_id is not accepted) are rejected as invalid_args.
func (s *scriptRun) selectorArg(name string, mutating bool, v goja.Value, key string, allowNodeID bool) map[string]any {
	if v == nil || goja.IsUndefined(v) {
		return map[string]any{}
	}
	outcome := ""
	if mutating {
		outcome = outcomeNotSent
	}
	if _, ok := v.(*goja.Object); ok {
		return s.objArg(name, mutating, v)
	}
	switch x := v.Export().(type) {
	case string:
		return map[string]any{key: x}
	case int64:
		if allowNodeID {
			return map[string]any{"node_id": x}
		}
		s.throw(name, "invalid_args", outcome, fmt.Sprintf("expected a %s string or options object, not a number.", key), nil)
	case float64:
		if allowNodeID && !math.IsNaN(x) && !math.IsInf(x, 0) && math.Trunc(x) == x && x >= math.MinInt32 && x <= math.MaxInt32 {
			return map[string]any{"node_id": int64(x)}
		}
		if allowNodeID {
			s.throw(name, "invalid_args", outcome, "node_id must be an integer.", nil)
		}
		s.throw(name, "invalid_args", outcome, fmt.Sprintf("expected a %s string or options object, not a number.", key), nil)
	}
	s.throw(name, "invalid_args", outcome, fmt.Sprintf("expected a %s string or options object.", key), nil)
	return nil
}

// Keep each RPC bounded even when the script has no deadline.
func (s *scriptRun) stepBudget(limit time.Duration) time.Duration {
	if deadline, ok := s.ctx.Deadline(); ok {
		return min(limit, time.Until(deadline)-scriptStepReserve)
	}
	return limit
}

// preflight checks abort, pause, policy, revocation, and scope
// before evaluating arguments or sending a phone RPC.
func (s *scriptRun) preflight(name string, mutating bool) bool {
	if s.aborted() != nil {
		return false
	}
	if s.ctx.Err() != nil {
		s.stopForContext(name)
		return false
	}
	if s.a.isPaused() {
		s.stop("paused", pausedMessage, name)
		return false
	}
	if s.a.scriptPolicy().Policy == scriptPolicyOff {
		s.stop("script_policy_blocked", "scripting is switched off on this phone", name)
		return false
	}
	// The caller's access is checked again before every step: Revoke on
	// the phone also cancels the run, and this closes the gap in between.
	if revokedContext(s.ctx) || s.a.callerRevoked(s.opts.Caller) {
		s.stop("revoked", errAccessRevoked.Error(), name)
		return false
	}
	if mutating && !s.opts.Control {
		s.stop("insufficient_scope", "this connection was approved for "+scopeRead+" only, so a script cannot call "+name, name)
		return false
	}
	return true
}

// roundCoordinates makes whole pixels of the points in a step's options: a
// script works them out, and half a pixel is never what it means. Every other
// number, and what is no number, is left to the checks.
func roundCoordinates(params map[string]any) {
	at := []any{params, params["region"]}
	for _, k := range []string{"points", "via"} {
		if points, ok := params[k].([]any); ok {
			at = append(at, points...)
		}
	}
	for _, v := range at {
		m, _ := v.(map[string]any)
		for _, k := range []string{"x", "y", "x1", "y1", "x2", "y2", "center_x", "center_y"} {
			if f, ok := m[k].(float64); ok && math.Abs(f) < 1<<31 {
				m[k] = int64(math.Round(f))
			}
		}
	}
}

// callPhone waits for the phone's answer. What the server allocates meanwhile
// is not the script's.
func (s *scriptRun) callPhone(action string, params map[string]any, leaseTTLMs int64, budget time.Duration) (json.RawMessage, error) {
	defer s.memory.wait()()
	return s.a.callPhoneRPCBudget(s.ctx, action, params, s.opts.Caller, leaseTTLMs, budget.Milliseconds())
}

// call runs one phone action for the script. It returns nil after it has
// stopped the script; a non-fatal failure is thrown as a JS error.
func (s *scriptRun) call(name, action string, mutating bool, params map[string]any) map[string]any {
	if !s.preflight(name, mutating) {
		return nil
	}
	// The d-pad moves the focus of the whole screen when no field has it. Of the global actions only back goes to one app.
	dpad, _ := params["key"].(string)
	whole := action == "key" && strings.HasPrefix(dpad, "dpad_") || action == "global_action" && params["action"] != "back"
	inherits := s.opts.Window != nil && params["window"] == nil && takesWindow(action) && !whole
	if inherits {
		params["window"] = s.opts.Window
	}
	roundCoordinates(params)
	if pe := validateActionArgs(action, name, params); pe != nil {
		outcome := ""
		if mutating {
			outcome = outcomeNotSent
		}
		m := map[string]any{"error_code": pe.Code, "error": pe.Msg}
		if mutating {
			m["outcome"] = outcomeNotSent
		}
		s.throw(name, pe.Code, outcome, pe.Msg, m)
		return nil
	}
	release, ok := s.reserve(name, action, mutating, params)
	if !ok {
		return nil
	}
	defer release(true)
	// Until the phone says that the script's window is not there, a step in it counts as a use.
	missing := false
	if s.opts.WindowUsed != nil && actionScreenUse(action) != screenNone && windowScope(s.opts.Window) == scopeFromArgs(params) {
		defer func() { *s.opts.WindowUsed = *s.opts.WindowUsed || !missing }()
	}
	left := s.stepBudget(time.Duration(phoneBudgetFor(action)) * time.Millisecond)
	if left < 200*time.Millisecond {
		s.stop("script_timeout", "too little time remains for another phone call", name)
		return nil
	}
	s.calls++
	if mutating {
		s.mutating++
	}
	// Only count inputs that may have reached the phone.
	notSent := func(outcome string) {
		if mutating && outcome == outcomeNotSent && s.mutating > 0 {
			s.mutating--
		}
	}
	s.lastCall = name
	leaseTTLMs := s.opts.LeaseTTLMs
	if action == "notification_action" && s.opts.Window != nil {
		leaseTTLMs = 0 // The lease covers one window; an app that opens may take any place.
	}
	res, err := s.callPhone(action, params, leaseTTLMs, left)
	if s.ctx.Err() != nil {
		s.stopForContext(name)
	}
	if ab := s.aborted(); ab != nil {
		// Stopped while the step was out: if it was an input, nobody knows
		// whether it landed.
		if mutating {
			s.uncertain = true
		}
		return nil
	}
	if err != nil {
		var pe *phoneError
		if !errors.As(err, &pe) {
			pe = &phoneError{outcomeUnknown, "bridge_error", err.Error()}
		}
		notSent(pe.Outcome)
		if pe.Outcome == outcomeUnknown {
			if mutating {
				s.uncertain = true
			}
			s.stop(pe.Code, pe.Msg, name)
			return nil
		}
		if scriptFatalCodes[pe.Code] {
			s.stop(pe.Code, pe.Msg, name)
			return nil
		}
		m := map[string]any{"error_code": pe.Code, "error": pe.Msg}
		if mutating {
			m["outcome"] = pe.Outcome
		}
		s.throw(name, pe.Code, pe.Outcome, pe.Msg, m)
		return nil
	}
	if mutating {
		res = s.a.withoutOthersTree(s.ctx, s.opts.Caller, "phone_script", scopeFromArgs(params), res)
	}
	var m map[string]any
	if json.Unmarshal(res, &m) != nil || m == nil {
		if mutating {
			s.uncertain = true
		}
		s.stop("bridge_bad_response", "phone bridge sent an unreadable answer", name)
		return nil
	}
	if list, _ := m["messages"].([]any); len(list) > 0 {
		s.messages = append(s.messages, list...)
		if n := len(s.messages) - maxScriptMessages; n > 0 {
			s.messages = s.messages[n:]
		}
	}
	outcome, _ := m["outcome"].(string)
	errorCode, _ := m["error_code"].(string)
	s.layouts.used(!mutating && errorCode == "")
	missing = windowUnseen(errorCode, outcome)
	notSent(outcome)
	// The open shade hides the script's window and belongs to nobody's: that is what a step back closes then.
	if inherits && action == "global_action" && m["shade_open"] == true && outcome == outcomeNotSent {
		closing := maps.Clone(params)
		delete(closing, "window")
		closing["action"] = "dismiss_notifications"
		return s.call(name, action, mutating, closing)
	}
	if mutating {
		switch outcome {
		case outcomeSent:
			s.delivered++
			s.darkRead = false
		case outcomeUnknown:
			s.uncertain = true
		}
	}
	code, _ := m["error_code"].(string)
	// A guard can also answer inside the result: the tree a step returns
	// (screen.error), or the reason a loop stopped (stopped_by). Those end
	// the script the same way as a top-level error_code.
	if fatal := nestedFatalCode(m); fatal != "" {
		msg, _ := m["error"].(string)
		if msg == "" {
			msg = "the phone refused to go on: " + fatal
		}
		s.refuse(fatal, msg, name, m)
		return nil
	}
	if stopped, _ := m["stopped_by"].(string); stopped == outcomeUnknown {
		if mutating {
			s.uncertain = true
		}
		s.stop("outcome_unknown", unknownHint, name)
		return nil
	}
	if outcome == outcomeUnknown {
		// Keep only verification flags from the terminal step, never the draft or its screen.
		if name == "type" && m["method"] == "ime_direct" {
			s.editStatus = map[string]any{}
			for _, k := range []string{"value_matches", "submit_sent"} {
				if v, ok := m[k]; ok && (v == nil || v == false || v == true) {
					s.editStatus[k] = v
				}
			}
		}
		if code == "" {
			code = "outcome_unknown"
		}
		msg, _ := m["error"].(string)
		if msg == "" {
			msg = unknownHint
		}
		s.stop(code, msg, name)
		return nil
	}
	if code != "" {
		msg, _ := m["error"].(string)
		if scriptFatalCodes[code] {
			if msg == "" {
				msg = code
			}
			s.refuse(code, msg, name, m)
			return nil
		}
		s.throw(name, code, outcome, msg, m)
		return nil
	}
	return m
}

// reserve holds the screen scope of a step that leaves the script's window,
// because it names another one or because its action works on whatever is
// active, for as long as the step runs. While another client holds that scope
// the step fails with a busy the script may catch. It returns false after it
// has stopped the script.
func (s *scriptRun) reserve(name, action string, mutating bool, params map[string]any) (func(hold bool), bool) {
	own, scope, use := windowScope(s.opts.Window), scopeFromArgs(params), actionScreenUse(action)
	if own == "" || scope == own || use == screenNone || wakes(action, params) || s.a.lease == nil {
		return func(bool) {}, true
	}
	waited := s.memory.wait()
	release, _, conflict, err := s.a.acquireForCall(s.ctx, s.opts.Caller, "phone_script", action, params, use, scope, true)
	waited()
	if s.ctx.Err() != nil {
		if release != nil {
			release(false)
		}
		s.stopForContext(name)
		return nil, false
	}
	if err == nil && conflict == nil {
		return release, true
	}
	outcome := ""
	if mutating {
		outcome = outcomeNotSent
	}
	var m map[string]any
	if conflict != nil {
		m = busyFields(mutating, conflict)
		if hint, _ := m["hint"].(string); params["action"] == "dismiss_notifications" {
			// A step back ends here as well, and to name its window was no use: the shade hides that.
			m["hint"] = strings.Replace(hint, busyNameWindow, "The notification shade lies over all windows; to close it, wait ", 1)
		}
	} else {
		var pe *phoneError
		errors.As(err, &pe)
		if scriptFatalCodes[pe.Code] {
			s.stop(pe.Code, pe.Msg, name)
			return nil, false
		}
		m = map[string]any{"error_code": pe.Code, "error": pe.Msg}
		if mutating {
			m["outcome"] = outcome
		}
		var epe *extraPhoneError
		if errors.As(err, &epe) {
			mergeInto(m, epe.Extra)
		}
	}
	s.throw(name, m["error_code"].(string), outcome, m["error"].(string), m)
	return nil, false
}

// nestedFatalCode finds a scriptFatalCodes code anywhere a phone answer can
// carry one: error_code, screen.error / screen.error_code, stopped_by.
func nestedFatalCode(m map[string]any) string {
	candidates := []any{m["error_code"], m["stopped_by"], m["screen_skipped"]}
	if sc, ok := m["screen"].(map[string]any); ok {
		candidates = append(candidates, sc["error"], sc["error_code"])
	}
	for _, c := range candidates {
		if code, _ := c.(string); scriptFatalCodes[code] {
			return code
		}
	}
	return ""
}

// throw raises a JS Error the script may catch.
func (s *scriptRun) throw(call, code, outcome, msg string, result map[string]any) {
	if msg == "" {
		msg = code
	}
	obj, err := s.vm.New(s.vm.Get("Error"), s.vm.ToValue(call+": "+msg))
	if err != nil {
		panic(s.vm.ToValue(call + ": " + msg))
	}
	_ = obj.Set("code", code)
	_ = obj.Set("call", call)
	if outcome != "" {
		_ = obj.Set("outcome", outcome)
	}
	f := &scriptFailure{err: obj, code: code}
	// What the phone says about this very case, such as a text that went in without its submit.
	f.hint, _ = result["hint"].(string)
	if f.hint != "" {
		_ = obj.Set("hint", f.hint)
	} else if h := hintFor(code, result); h != "" {
		_ = obj.Set("hint", h)
		if h != errorHints[code] {
			f.hint = h // about this very case as well, such as what covers the point
		}
	}
	if code == "busy" {
		f.busy = map[string]any{}
		for _, k := range []string{"busy_by", "busy_scope", "in_flight", "retry_after_ms"} {
			if v, ok := result[k]; ok {
				f.busy[k] = v
			}
		}
	}
	f.candidates = result["candidates"]
	if sc, ok := result["screen"].(map[string]any); ok {
		f.summary, f.layout = summarizeScreen(sc), s.layouts.shown()
	}
	if result != nil {
		_ = obj.Set("result", s.plain(result))
	}
	s.failure = f
	panic(obj)
}

// throwIfSlow ends a wait whose app did not answer: whether what it waits for is there is not known.
func (s *scriptRun) throwIfSlow(call string, res map[string]any) {
	if res["app_slow"] == true {
		s.throw(call, "app_slow", "", "the app was slow to answer, so only part of the screen was read", res)
	}
}

func (s *scriptRun) sleep(call goja.FunctionCall) goja.Value {
	if revokedContext(s.ctx) || s.a.callerRevoked(s.opts.Caller) {
		s.stop("revoked", errAccessRevoked.Error(), "sleep")
		return goja.Undefined()
	}
	arg := call.Argument(0)
	if _, obj := arg.(*goja.Object); obj || len(call.Arguments) != 1 {
		s.throw("sleep", "invalid_args", "", "expected one integer in milliseconds.", nil)
	}
	ms, ok := asFloat64(arg.Export())
	if !ok || ms < 0 || ms > float64(maxScriptSleep.Milliseconds()) || ms != math.Trunc(ms) {
		s.throw("sleep", "invalid_args", "", "milliseconds must be an integer from 0 to 5000.", nil)
	}
	if ms == 0 {
		return goja.Undefined()
	}
	defer s.memory.wait()()
	d := time.Duration(ms) * time.Millisecond
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
	case <-s.ctx.Done():
		s.stopForContext("sleep")
	}
	return goja.Undefined()
}

const logCutMark = "… (log truncated)"

func (s *scriptRun) log(call goja.FunctionCall) goja.Value {
	if s.logCut {
		return goja.Undefined()
	}
	parts := make([]string, 0, len(call.Arguments))
	for _, v := range call.Arguments {
		parts = append(parts, s.formatLogValue(v))
	}
	line := strings.Join(parts, " ")
	left := maxScriptLogBytes - s.logBytes
	if len(s.logs) >= maxScriptLogLines {
		left = 0
	}
	if len(s.logs) >= maxScriptLogLines || len(line) > left {
		s.logs = append(s.logs, strings.ToValidUTF8(line[:min(left, len(line))], "")+logCutMark)
		s.logCut = true
		return goja.Undefined()
	}
	s.logs = append(s.logs, line)
	s.logBytes += len(line)
	return goja.Undefined()
}

func (s *scriptRun) formatLogValue(v goja.Value) string {
	if v == nil || goja.IsUndefined(v) {
		return "undefined"
	}
	if goja.IsNull(v) {
		return "null"
	}
	if _, ok := v.(*goja.Object); !ok {
		str := v.String()
		if len(str) > maxScriptLogBytes {
			return str[:maxScriptLogBytes+1] // too long still, so log() cuts and marks it
		}
		return str
	}
	x, err := s.exportJSON(v, maxScriptLogBytes)
	if err != nil {
		return "[value too large to log]"
	}
	if b, err := json.Marshal(x); err == nil {
		return string(b)
	}
	return "[value]"
}

func (s *scriptRun) output(call goja.FunctionCall) goja.Value {
	key := call.Argument(0).String()
	if _, exists := s.outputs[key]; !exists && len(s.outputs) >= maxScriptOutputs {
		s.throw("output", "too_many_outputs", "", fmt.Sprintf("at most %d outputs", maxScriptOutputs), nil)
	}
	left := maxScriptResultBytes - s.outputBytes + s.outputSizes[key] // the value it replaces goes
	x, err := s.exportJSON(call.Argument(1), left)
	var size int
	if err == nil {
		b, mErr := json.Marshal(x)
		kb, _ := json.Marshal(key)
		size, err = len(b)+len(kb)-2, mErr // the key as the answer writes it, without its quotes
		if err == nil && size > left {
			err = errExportTooLarge
		}
	}
	if err != nil {
		msg := fmt.Sprintf("outputs are limited to %d bytes in all", maxScriptResultBytes)
		if errors.Is(err, errExportShape) {
			msg = err.Error()
		}
		s.throw("output", "output_too_large", "", msg, nil)
	}
	s.outputs[key] = x
	s.outputBytes += size - s.outputSizes[key]
	s.outputSizes[key] = size
	return goja.Undefined()
}
