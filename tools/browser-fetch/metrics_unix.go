//go:build darwin || linux

package main

import (
	"runtime"
	"syscall"
)

func peakRSSBytes() int64 {
	var usage syscall.Rusage
	if err := syscall.Getrusage(syscall.RUSAGE_SELF, &usage); err != nil {
		return 0
	}
	peak := int64(usage.Maxrss)
	if runtime.GOOS == "linux" {
		return peak * 1024
	}
	return peak
}
