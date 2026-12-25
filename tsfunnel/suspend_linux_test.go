package main

import "testing"

// The two clocks are read one after the other; that must never look like sleep.
func TestSuspendedIsZeroWhileAwake(t *testing.T) {
	for range 100000 {
		if d := suspended(); d != 0 {
			t.Fatalf("suspended() = %v on a machine that did not sleep", d)
		}
	}
}
