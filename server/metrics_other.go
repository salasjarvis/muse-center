//go:build !windows

package main

import (
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

var otherMetricsMu sync.Mutex
var otherLastAt time.Time
var otherLastProcessTicks uint64
var otherLastSystemTotal uint64
var otherLastSystemIdle uint64
var otherHasCPUSample bool

func parseUint(s string) uint64 {
	v, _ := strconv.ParseUint(s, 10, 64)
	return v
}

func linuxCPUTimes() (processTicks, systemTotal, systemIdle uint64, ok bool) {
	stat, err := os.ReadFile("/proc/self/stat")
	if err != nil {
		return 0, 0, 0, false
	}
	// comm 可能含空格/括号，字段从最后一个右括号后开始；其后第12/13项为utime/stime。
	s := string(stat)
	idx := strings.LastIndex(s, ")")
	if idx < 0 {
		return 0, 0, 0, false
	}
	fields := strings.Fields(s[idx+1:])
	if len(fields) < 13 {
		return 0, 0, 0, false
	}
	processTicks = parseUint(fields[11]) + parseUint(fields[12])

	b, err := os.ReadFile("/proc/stat")
	if err != nil {
		return 0, 0, 0, false
	}
	for _, line := range strings.Split(string(b), "\n") {
		f := strings.Fields(line)
		if len(f) >= 6 && f[0] == "cpu" {
			for _, v := range f[1:] {
				systemTotal += parseUint(v)
			}
			systemIdle = parseUint(f[4]) + parseUint(f[5]) // idle+iowait
			return processTicks, systemTotal, systemIdle, true
		}
	}
	return 0, 0, 0, false
}

func init() {
	if p, total, idle, ok := linuxCPUTimes(); ok {
		otherLastAt = time.Now()
		otherLastProcessTicks = p
		otherLastSystemTotal = total
		otherLastSystemIdle = idle
		otherHasCPUSample = true
	}
}

func samplePlatformMetrics() platformMetrics {
	out := platformMetrics{}
	if runtime.GOOS != "linux" {
		out.Notes = append(out.Notes, "当前非Windows/Linux平台无CPU/系统内存采样，相关指标为null")
		return out
	}
	if p, total, idle, ok := linuxCPUTimes(); ok {
		now := time.Now()
		otherMetricsMu.Lock()
		if otherHasCPUSample {
			elapsed := now.Sub(otherLastAt).Seconds()
			if elapsed >= 0.2 {
				// Linux USER_HZ通常为100；进程CPU按整机核数归一化为0-100。
				processPercent := float64(p-otherLastProcessTicks) / (elapsed * 100 * float64(runtime.NumCPU())) * 100
				if processPercent < 0 {
					processPercent = 0
				}
				if processPercent > 100 {
					processPercent = 100
				}
				out.ProcessCPUPercent = &processPercent
				if total > otherLastSystemTotal {
					systemPercent := (1 - float64(idle-otherLastSystemIdle)/float64(total-otherLastSystemTotal)) * 100
					if systemPercent < 0 {
						systemPercent = 0
					}
					if systemPercent > 100 {
						systemPercent = 100
					}
					out.SystemCPUPercent = &systemPercent
				}
			}
		}
		otherLastAt = now
		otherLastProcessTicks = p
		otherLastSystemTotal = total
		otherLastSystemIdle = idle
		otherHasCPUSample = true
		otherMetricsMu.Unlock()
	}
	if out.ProcessCPUPercent == nil || out.SystemCPUPercent == nil {
		out.Notes = append(out.Notes, "CPU百分比需两次采样间隔至少0.2秒；首次或采样失败时为null")
	}

	if b, err := os.ReadFile("/proc/meminfo"); err == nil {
		var totalKB, availableKB float64
		for _, line := range strings.Split(string(b), "\n") {
			f := strings.Fields(line)
			if len(f) >= 2 && f[0] == "MemTotal:" {
				totalKB, _ = strconv.ParseFloat(f[1], 64)
			}
			if len(f) >= 2 && f[0] == "MemAvailable:" {
				availableKB, _ = strconv.ParseFloat(f[1], 64)
			}
		}
		if totalKB > 0 {
			v := (1 - availableKB/totalKB) * 100
			out.SystemMemoryUsedPercent = &v
		}
	}
	if out.SystemMemoryUsedPercent == nil {
		out.Notes = append(out.Notes, "system_memory_used_percent 采样失败，为null")
	}

	if b, err := os.ReadFile("/proc/self/status"); err == nil {
		for _, line := range strings.Split(string(b), "\n") {
			f := strings.Fields(line)
			if len(f) >= 2 && f[0] == "VmRSS:" {
				kb, _ := strconv.ParseFloat(f[1], 64)
				v := kb / 1024
				out.ProcessMemoryMB = &v
			}
			if len(f) >= 2 && f[0] == "Threads:" {
				if n, err := strconv.Atoi(f[1]); err == nil {
					out.ProcessThreads = &n
				}
			}
		}
	}
	if out.ProcessMemoryMB == nil {
		out.Notes = append(out.Notes, "process_memory_mb 使用Go运行时Alloc兜底，RSS采样失败")
	}
	if out.ProcessThreads == nil {
		out.Notes = append(out.Notes, "process_threads 采样失败，为null；goroutines/threads仍为真实运行时/配置值")
	}
	return out
}
