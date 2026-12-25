//go:build !linux

package main

import "time"

// suspended is only told on the phone (see suspend_linux.go).
func suspended() time.Duration { return 0 }
