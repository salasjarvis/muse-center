//go:build windows

package main

import (
	"os"
	"runtime"
	"sync"
	"syscall"
	"time"
	"unsafe"
)

type fileTime struct {
	Low  uint32
	High uint32
}

func (f fileTime) value() uint64 { return uint64(f.High)<<32 | uint64(f.Low) }

type memoryStatusEx struct {
	Length               uint32
	MemoryLoad           uint32
	TotalPhys            uint64
	AvailPhys            uint64
	TotalPageFile        uint64
	AvailPageFile        uint64
	TotalVirtual         uint64
	AvailVirtual         uint64
	AvailExtendedVirtual uint64
}

type processMemoryCountersEx struct {
	CB                         uint32
	PageFaultCount             uint32
	PeakWorkingSetSize         uintptr
	WorkingSetSize             uintptr
	QuotaPeakPagedPoolUsage    uintptr
	QuotaPagedPoolUsage        uintptr
	QuotaPeakNonPagedPoolUsage uintptr
	QuotaNonPagedPoolUsage     uintptr
	PagefileUsage              uintptr
	PeakPagefileUsage          uintptr
	PrivateUsage               uintptr
}

type threadEntry32 struct {
	Size           uint32
	Usage          uint32
	ThreadID       uint32
	OwnerProcessID uint32
	BasePriority   int32
	DeltaPriority  int32
	Flags          uint32
}

var winMetricsMu sync.Mutex
var winLastAt time.Time
var winLastProcessCPU uint64
var winLastSystemTotal uint64
var winLastSystemIdle uint64
var winHasCPUSample bool

func windowsCPUTimes() (processCPU, systemTotal, systemIdle uint64, ok bool) {
	kernel32 := syscall.NewLazyDLL("kernel32.dll")
	var creation, exit, kernel, user fileTime
	r1, _, _ := kernel32.NewProc("GetProcessTimes").Call(^uintptr(0), uintptr(unsafe.Pointer(&creation)), uintptr(unsafe.Pointer(&exit)), uintptr(unsafe.Pointer(&kernel)), uintptr(unsafe.Pointer(&user)))
	if r1 == 0 {
		return 0, 0, 0, false
	}
	var idle, sysKernel, sysUser fileTime
	r2, _, _ := kernel32.NewProc("GetSystemTimes").Call(uintptr(unsafe.Pointer(&idle)), uintptr(unsafe.Pointer(&sysKernel)), uintptr(unsafe.Pointer(&sysUser)))
	if r2 == 0 {
		return 0, 0, 0, false
	}
	// GetSystemTimes 的 kernel 时间包含 idle。
	return kernel.value() + user.value(), sysKernel.value() + sysUser.value(), idle.value(), true
}

func init() {
	if p, total, idle, ok := windowsCPUTimes(); ok {
		winLastAt = time.Now()
		winLastProcessCPU = p
		winLastSystemTotal = total
		winLastSystemIdle = idle
		winHasCPUSample = true
	}
}

func samplePlatformMetrics() platformMetrics {
	out := platformMetrics{}
	kernel32 := syscall.NewLazyDLL("kernel32.dll")

	if p, total, idle, ok := windowsCPUTimes(); ok {
		now := time.Now()
		winMetricsMu.Lock()
		if winHasCPUSample {
			elapsed := now.Sub(winLastAt).Seconds()
			if elapsed >= 0.2 {
				// FILETIME 单位为100纳秒；进程CPU按整机核数归一化为0-100。
				processPercent := float64(p-winLastProcessCPU) / (elapsed * 10000000 * float64(runtime.NumCPU())) * 100
				if processPercent < 0 {
					processPercent = 0
				}
				if processPercent > 100 {
					processPercent = 100
				}
				out.ProcessCPUPercent = &processPercent
				if total > winLastSystemTotal {
					systemPercent := (1 - float64(idle-winLastSystemIdle)/float64(total-winLastSystemTotal)) * 100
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
		winLastAt = now
		winLastProcessCPU = p
		winLastSystemTotal = total
		winLastSystemIdle = idle
		winHasCPUSample = true
		winMetricsMu.Unlock()
	}
	if out.ProcessCPUPercent == nil || out.SystemCPUPercent == nil {
		out.Notes = append(out.Notes, "CPU百分比需两次采样间隔至少0.2秒；首次或采样失败时为null")
	}

	var mem memoryStatusEx
	mem.Length = uint32(unsafe.Sizeof(mem))
	if r, _, _ := kernel32.NewProc("GlobalMemoryStatusEx").Call(uintptr(unsafe.Pointer(&mem))); r != 0 {
		v := float64(mem.MemoryLoad)
		out.SystemMemoryUsedPercent = &v
	} else {
		out.Notes = append(out.Notes, "system_memory_used_percent 采样失败，为null")
	}

	var counters processMemoryCountersEx
	counters.CB = uint32(unsafe.Sizeof(counters))
	psapi := syscall.NewLazyDLL("psapi.dll")
	if r, _, _ := psapi.NewProc("GetProcessMemoryInfo").Call(^uintptr(0), uintptr(unsafe.Pointer(&counters)), uintptr(counters.CB)); r != 0 && counters.WorkingSetSize > 0 {
		v := float64(counters.WorkingSetSize) / 1048576
		out.ProcessMemoryMB = &v
	} else {
		out.Notes = append(out.Notes, "process_memory_mb 使用Go运行时Alloc兜底，Windows工作集采样失败")
	}

	const th32csSnapThread = 0x00000004
	snapshot, _, _ := kernel32.NewProc("CreateToolhelp32Snapshot").Call(th32csSnapThread, 0)
	if snapshot != ^uintptr(0) && snapshot != 0 {
		defer kernel32.NewProc("CloseHandle").Call(snapshot)
		entry := threadEntry32{Size: uint32(unsafe.Sizeof(threadEntry32{}))}
		count := 0
		pid := uint32(os.Getpid())
		if r, _, _ := kernel32.NewProc("Thread32First").Call(snapshot, uintptr(unsafe.Pointer(&entry))); r != 0 {
			for {
				if entry.OwnerProcessID == pid {
					count++
				}
				entry.Size = uint32(unsafe.Sizeof(threadEntry32{}))
				if r, _, _ := kernel32.NewProc("Thread32Next").Call(snapshot, uintptr(unsafe.Pointer(&entry))); r == 0 {
					break
				}
			}
		}
		if count > 0 {
			out.ProcessThreads = &count
		}
	}
	if out.ProcessThreads == nil {
		out.Notes = append(out.Notes, "process_threads 采样失败，为null；goroutines/threads仍为真实运行时/配置值")
	}
	return out
}
