"""Windows process counters for the isolated PDI benchmark. Python 3.12."""
import ctypes as c
from ctypes import wintypes as w
import csv
from pathlib import Path
import sys
import time


class Entry(c.Structure):
    _fields_ = [(name, w.DWORD) for name in ("size", "usage", "pid")] + [
        ("heap", c.c_size_t), ("module", w.DWORD), ("threads", w.DWORD),
        ("parent", w.DWORD), ("priority", w.LONG), ("flags", w.DWORD),
        ("name", w.WCHAR * 260)]


class Memory(c.Structure):
    _fields_ = [("size", w.DWORD), ("faults", w.DWORD), ("peak", c.c_size_t),
                ("rss", c.c_size_t), ("other", c.c_size_t * 6)]


kernel = c.WinDLL("kernel32", use_last_error=True)
kernel.CreateToolhelp32Snapshot.restype = kernel.OpenProcess.restype = w.HANDLE
kernel.CloseHandle.argtypes = [w.HANDLE]


def children(java, pg):
    handle = w.HANDLE(kernel.CreateToolhelp32Snapshot(2, 0))
    entry = Entry()
    entry.size = c.sizeof(entry)
    result = {java: "java", pg: "postgres"}
    try:
        ok = kernel.Process32FirstW(handle, c.byref(entry))
        if not ok:
            raise c.WinError(c.get_last_error())
        while ok:
            if entry.parent == pg and entry.name.lower() == "postgres.exe":
                result[entry.pid] = "postgres"
            if entry.parent == java and entry.name.lower() == "ferron-worker.exe":
                result[entry.pid] = "rust"
            ok = kernel.Process32NextW(handle, c.byref(entry))
    finally:
        kernel.CloseHandle(handle)
    return result


def counters(pid):
    handle = w.HANDLE(kernel.OpenProcess(0x410, False, pid))
    if not handle:
        return None
    try:
        io = (c.c_ulonglong * 6)()
        created, end, system, user = [c.c_ulonglong() for _ in range(4)]
        mem = Memory()
        if (kernel.GetProcessTimes(handle, c.byref(created), c.byref(end),
                                   c.byref(system), c.byref(user))
                and kernel.GetProcessIoCounters(handle, c.byref(io))
                and kernel.K32GetProcessMemoryInfo(handle, c.byref(mem), c.sizeof(mem))):
            return created.value, system.value + user.value, mem.rss, io[3], io[4]
    finally:
        kernel.CloseHandle(handle)


class Raw(c.Structure):
    _fields_ = [("status", w.DWORD), ("stamp", w.FILETIME), ("first", c.c_longlong),
                ("second", c.c_longlong), ("count", w.DWORD)]


class Volume:
    def __init__(self, drive):
        self.api = c.WinDLL("pdh")
        self.query = w.HANDLE()
        self.check(self.api.PdhOpenQueryW(None, 0, c.byref(self.query)))
        self.handles = []
        for operation in ("Read", "Write"):
            name = rf"\LogicalDisk({drive})\Disk {operation} Bytes/sec"
            handle = w.HANDLE()
            self.check(self.api.PdhAddEnglishCounterW(self.query, name, 0, c.byref(handle)))
            self.handles.append(handle)

    @staticmethod
    def check(code):
        if code:
            raise RuntimeError(f"PDH error {code}")

    def sample(self):
        self.check(self.api.PdhCollectQueryData(self.query))
        values = []
        for handle in self.handles:
            raw = Raw()
            self.check(self.api.PdhGetRawCounterValue(handle, None, c.byref(raw)))
            if raw.status not in (0, 1):
                raise RuntimeError(f"Volume unavailable: {raw.status}")
            values.append(raw.first)
        return values


def record(folder, run, java):
    disk = Volume(folder.resolve().drive)
    pg = int((folder / "data/postmaster.pid").read_text().splitlines()[0])
    with (folder / f"process-{run}.csv").open("w", newline="") as handle:
        writer = csv.writer(handle)
        writer.writerow(("ms", "role", "pid", "created", "cpu_ticks", "rss", "reads", "writes"))
        while counters(java) and not (folder / f"done-{run}").exists():
            processes = children(java, pg)
            now = time.time_ns() // 1000000
            writer.writerow((now, "volume", 0, 0, 0, 0, *disk.sample()))
            for pid, role in processes.items():
                values = counters(pid)
                if values:
                    writer.writerow((now, role, pid, *values))
            time.sleep(0.1)


if __name__ == "__main__":
    record(Path(sys.argv[1]), sys.argv[2], int(sys.argv[3]))
