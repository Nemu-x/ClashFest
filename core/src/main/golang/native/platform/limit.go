// +build linux

package platform

import "syscall"

var nullFd int
var maxFdCount int

func init() {
	fd, err := syscall.Open("/dev/null", syscall.O_WRONLY, 0644)
	if err != nil {
		panic(err.Error())
	}

	nullFd = fd

	var limit syscall.Rlimit

	if err := syscall.Getrlimit(syscall.RLIMIT_NOFILE, &limit); err != nil {
		maxFdCount = 1024
	} else {
		maxFdCount = int(limit.Cur)
	}

	maxFdCount = maxFdCount / 4 * 3
}

// UDPSessionLimit is tun.udp-session-limit for a profile without one: a quarter
// of the descriptors this process may have, at most max. Each UDP session holds
// a socket, and ShouldBlockConnection refuses new ones at three quarters. The
// limit is read here and not in init: Go raises the soft limit at start.
func UDPSessionLimit(max int) int {
	var limit syscall.Rlimit
	if err := syscall.Getrlimit(syscall.RLIMIT_NOFILE, &limit); err != nil {
		limit.Cur = 1024
	}
	if quarter := uint64(limit.Cur) / 4; quarter < uint64(max) {
		return int(quarter)
	}
	return max
}

func ShouldBlockConnection() bool {
	fd, err := syscall.Dup(nullFd)
	if err != nil {
		return true
	}

	_ = syscall.Close(fd)

	if fd > maxFdCount {
		return true
	}

	return false
}
