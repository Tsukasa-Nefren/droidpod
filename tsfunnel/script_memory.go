package main

import (
	"runtime"
	"runtime/metrics"
	"sync"
	"time"
)

const (
	// scriptHeapGrowth is how much memory a script may hold before it is
	// stopped. The check samples, so a single huge allocation can still get
	// through; it is there for the loop that builds up.
	scriptHeapGrowth = 96 << 20
	// Many scripts at once could each stay below that. When the whole process
	// holds more than processHeapLimit, those with scriptHeapShare or more end.
	processHeapLimit = 3 * scriptHeapGrowth
	scriptHeapShare  = scriptHeapGrowth / 4
	// scriptShortagePause is the time a stopped script has to give its memory
	// back before another one ends for the same shortage.
	scriptShortagePause = 500 * time.Millisecond

	serverShortOfMemory = "the phone's server ran short of memory"
)

// scriptMemory estimates how much memory one script holds. Go does not say
// whose memory is whose, so this counts what the process allocates while the
// script's own code runs, and leaves out what comes while it sleeps or waits
// for the phone: that is the work of others. Garbage goes out again because
// the script never holds more than the heap has grown by since its start.
type scriptMemory struct {
	mu        sync.Mutex
	base      uint64 // the smallest heap since the script started
	allocated uint64 // what the process had allocated at the last look
	own       uint64
	waiting   bool
}

func readHeap() (heap, allocated uint64) {
	sample := []metrics.Sample{{Name: "/memory/classes/heap/objects:bytes"}, {Name: "/gc/heap/allocs:bytes"}}
	metrics.Read(sample)
	for _, s := range sample {
		if s.Value.Kind() != metrics.KindUint64 {
			return 0, 0
		}
	}
	return sample[0].Value.Uint64(), sample[1].Value.Uint64()
}

func (m *scriptMemory) start() {
	m.base, m.allocated = readHeap()
}

func (m *scriptMemory) lookLocked() (own, heap uint64) {
	heap, allocated := readHeap()
	if !m.waiting {
		m.own += allocated - m.allocated
	}
	m.allocated = allocated
	m.base = min(m.base, heap)
	m.own = min(m.own, heap-m.base)
	return m.own, heap
}

func (m *scriptMemory) look() (own, heap uint64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.lookLocked()
}

func (m *scriptMemory) setWaiting(waiting bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.lookLocked()
	m.waiting = waiting
}

// wait marks a time in which the script does nothing itself. The returned func
// ends it.
func (m *scriptMemory) wait() func() {
	m.setWaiting(true)
	return func() { m.setWaiting(false) }
}

// overLimit says why the script has to stop, or "".
func (m *scriptMemory) overLimit() string {
	why := memoryLimit(m.look())
	if why == "" || why == serverShortOfMemory && shortage.eased(time.Now()) {
		return ""
	}
	runtime.GC() // garbage is no reason
	why = memoryLimit(m.look())
	if why == serverShortOfMemory && !shortage.turn(time.Now()) {
		return ""
	}
	return why
}

// shortage lets the scripts that share a shortage end one after the other.
// Each has a watcher of its own, and without it all of them would go at once.
var shortage memoryShortage

type memoryShortage struct {
	mu   sync.Mutex
	last time.Time
}

// eased says that a script has just been stopped: see first what that gives
// back.
func (s *memoryShortage) eased(now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return now.Sub(s.last) < scriptShortagePause
}

// turn is true for one script and starts the pause for the others.
func (s *memoryShortage) turn(now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if now.Sub(s.last) < scriptShortagePause {
		return false
	}
	s.last = now
	return true
}

func memoryLimit(own, heap uint64) string {
	switch {
	case own > scriptHeapGrowth:
		return "the script used too much memory"
	case heap > processHeapLimit && own >= scriptHeapShare:
		return serverShortOfMemory
	}
	return ""
}
