package main

import (
	"context"
	"errors"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"
)

func TestCertificateIsAskedForOnceADay(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var offline, fails atomic.Bool
		var slept atomic.Int64
		var lookups atomic.Int32
		ctx, cancel := context.WithCancel(t.Context())
		defer cancel()
		go keepCertFresh(ctx, func() time.Time { return time.Now().Add(time.Duration(slept.Load())) }, time.Tick(time.Minute),
			func() bool { return !offline.Load() },
			func(context.Context) error {
				lookups.Add(1)
				if fails.Load() {
					return errors.New("not renewed")
				}
				return nil
			})
		step := func(d time.Duration, want int32, what string) {
			t.Helper()
			time.Sleep(d)
			synctest.Wait()
			if got := lookups.Load(); got != want {
				t.Fatalf("%s: %d lookups, want %d", what, got, want)
			}
		}
		step(24*time.Hour-time.Second, 0, "within the first day")
		step(time.Minute, 1, "after a day")
		slept.Add(int64(23 * time.Hour))
		step(30*time.Minute, 1, "asleep for most of a day")
		slept.Add(int64(time.Hour))
		step(time.Minute, 2, "asleep for a day")
		offline.Store(true)
		step(30*time.Hour, 2, "without a network to renew it over")
		offline.Store(false)
		fails.Store(true)
		step(time.Minute, 3, "the network is back")
		step(23*time.Hour, 3, "a failed lookup is not repeated within the day")
		step(time.Hour+time.Minute, 4, "the day after a failed one")
	})
}
