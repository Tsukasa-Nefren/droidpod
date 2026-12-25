package main

import (
	"time"

	"golang.org/x/sys/unix"
)

// suspended is how long the phone has slept since this process started.
// time.Now measures durations with CLOCK_MONOTONIC, which stands still while
// the phone sleeps: a lease that is minutes long would otherwise last for
// hours of a phone that wakes only now and then. Whole seconds, because the
// two clocks are read one after the other.
func suspended() time.Duration {
	return (bootAhead() - bootAheadAtStart).Truncate(time.Second)
}

var bootAheadAtStart = bootAhead()

// bootAhead is how far CLOCK_BOOTTIME, which counts sleep, is ahead of CLOCK_MONOTONIC.
func bootAhead() time.Duration {
	var boot, mono unix.Timespec
	if unix.ClockGettime(unix.CLOCK_BOOTTIME, &boot) != nil || unix.ClockGettime(unix.CLOCK_MONOTONIC, &mono) != nil {
		return 0
	}
	return time.Duration(boot.Nano() - mono.Nano())
}
