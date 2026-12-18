//! Diagnostic worker only. No allocation, locking or logging in allocator callbacks.
use std::alloc::{GlobalAlloc, Layout, System};
use std::cell::Cell;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};

#[derive(Clone, Copy)]
#[repr(usize)]
pub enum Stage {
    Other,
    Csv,
    Payload,
    String,
    Integer,
    Float,
    Boolean,
    Date,
    Json,
    Vector,
    KeyClone,
    KeyInsert,
    Store,
    Encode,
    Release,
}

impl Stage {
    pub fn field(kind: &str) -> Self {
        match kind {
            "string" => Self::String,
            "integer" => Self::Integer,
            "float" => Self::Float,
            "boolean" => Self::Boolean,
            "date" => Self::Date,
            "json" => Self::Json,
            "vector" => Self::Vector,
            _ => Self::Other,
        }
    }
}

const NAMES: [&str; Stage::Release as usize + 1] = [
    "other",
    "csv",
    "payload",
    "string",
    "integer",
    "float",
    "boolean",
    "date",
    "json",
    "vector",
    "keyClone",
    "keyInsert",
    "store",
    "encode",
    "release",
];
thread_local! { static CURRENT: Cell<Stage> = const { Cell::new(Stage::Other) }; }
pub struct Guard(Stage);
pub fn enter(stage: Stage) -> Guard {
    Guard(CURRENT.with(|s| s.replace(stage)))
}
impl Drop for Guard {
    fn drop(&mut self) {
        CURRENT.with(|s| s.set(self.0));
    }
}

#[repr(align(64))]
struct Counts {
    calls: AtomicU64,
    bytes: AtomicU64,
    frees: AtomicU64,
    freed: AtomicU64,
    resizes: AtomicU64,
    growth: AtomicU64,
    shrink: AtomicU64,
}
static STATS: [Counts; NAMES.len()] = [const {
    Counts {
        calls: AtomicU64::new(0),
        bytes: AtomicU64::new(0),
        frees: AtomicU64::new(0),
        freed: AtomicU64::new(0),
        resizes: AtomicU64::new(0),
        growth: AtomicU64::new(0),
        shrink: AtomicU64::new(0),
    }
}; NAMES.len()];
static LIVE: AtomicU64 = AtomicU64::new(0);
static PEAK: AtomicU64 = AtomicU64::new(0);

fn current() -> &'static Counts {
    &STATS[CURRENT.try_with(Cell::get).unwrap_or(Stage::Other) as usize]
}
fn grow(bytes: u64) {
    let live = LIVE.fetch_add(bytes, Relaxed) + bytes;
    if live > PEAK.load(Relaxed) {
        PEAK.fetch_max(live, Relaxed);
    }
}
fn allocated(ptr: *mut u8, layout: Layout) -> *mut u8 {
    if !ptr.is_null() {
        let stats = current();
        stats.calls.fetch_add(1, Relaxed);
        stats.bytes.fetch_add(layout.size() as u64, Relaxed);
        grow(layout.size() as u64);
    }
    ptr
}

pub struct Tracked;
// SAFETY: Forward arguments and ownership unchanged to System. Only account
// for successful calls. All callback state is const-initialized and nonallocating.
unsafe impl GlobalAlloc for Tracked {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        allocated(unsafe { System.alloc(layout) }, layout)
    }
    unsafe fn alloc_zeroed(&self, layout: Layout) -> *mut u8 {
        allocated(unsafe { System.alloc_zeroed(layout) }, layout)
    }
    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        let stats = current();
        stats.frees.fetch_add(1, Relaxed);
        stats.freed.fetch_add(layout.size() as u64, Relaxed);
        LIVE.fetch_sub(layout.size() as u64, Relaxed);
        unsafe { System.dealloc(ptr, layout) }
    }
    unsafe fn realloc(&self, ptr: *mut u8, layout: Layout, size: usize) -> *mut u8 {
        let result = unsafe { System.realloc(ptr, layout, size) };
        if !result.is_null() {
            let stats = current();
            stats.resizes.fetch_add(1, Relaxed);
            if size >= layout.size() {
                let bytes = (size - layout.size()) as u64;
                stats.growth.fetch_add(bytes, Relaxed);
                grow(bytes);
            } else {
                let bytes = (layout.size() - size) as u64;
                stats.shrink.fetch_add(bytes, Relaxed);
                LIVE.fetch_sub(bytes, Relaxed);
            }
        }
        result
    }
}

// Freeze counters on the stack before building the JSON report.
pub fn snapshot() -> serde_json::Value {
    let live = LIVE.load(Relaxed);
    let peak = PEAK.load(Relaxed);
    let frozen = STATS.each_ref().map(|s| {
        [
            s.calls.load(Relaxed),
            s.bytes.load(Relaxed),
            s.frees.load(Relaxed),
            s.freed.load(Relaxed),
            s.resizes.load(Relaxed),
            s.growth.load(Relaxed),
            s.shrink.load(Relaxed),
        ]
    });
    let mut result = serde_json::json!({"liveBytes":live,"peakBytes":peak,"stages":{}});
    for (key, [allocs, bytes, frees, freed, resizes, growth, shrink]) in NAMES.iter().zip(frozen) {
        result["stages"][*key] = serde_json::json!({"allocs":allocs,"bytes":bytes,
            "frees":frees,"freed":freed,"resizes":resizes,"growth":growth,"shrink":shrink});
    }
    result
}
