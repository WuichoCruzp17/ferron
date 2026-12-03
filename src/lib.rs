pub mod bindings;

#[napi_derive::napi]
pub fn batch_version() -> String {
    env!("CARGO_PKG_VERSION").to_owned()
}

use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering::Relaxed};

struct BatchAllocator(AtomicUsize);

#[global_allocator]
static BATCH_ALLOCATOR: BatchAllocator = BatchAllocator(AtomicUsize::new(0));

unsafe impl GlobalAlloc for BatchAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        // Forward the caller's valid layout to the system allocator.
        let pointer = unsafe { System.alloc(layout) };
        if !pointer.is_null() {
            self.0.fetch_add(layout.size(), Relaxed);
        }
        pointer
    }

    unsafe fn dealloc(&self, pointer: *mut u8, layout: Layout) {
        self.0.fetch_sub(layout.size(), Relaxed);
        // The pointer and layout come from a successful allocation.
        unsafe { System.dealloc(pointer, layout) };
    }

    unsafe fn realloc(&self, pointer: *mut u8, layout: Layout, size: usize) -> *mut u8 {
        // The pointer, layout and requested size retain the system allocator contract.
        let resized = unsafe { System.realloc(pointer, layout, size) };
        if !resized.is_null() {
            if size >= layout.size() {
                self.0.fetch_add(size - layout.size(), Relaxed);
            } else {
                self.0.fetch_sub(layout.size() - size, Relaxed);
            }
        }
        resized
    }
}

#[napi_derive::napi]
pub fn batch_native_allocated_bytes() -> f64 {
    BATCH_ALLOCATOR.0.load(Relaxed) as f64
}

#[cfg(test)]
mod memory_tests {
    use super::*;

    #[test]
    fn accounts_for_allocation_resize_and_release() {
        let allocator = BatchAllocator(AtomicUsize::new(0));
        let layout = Layout::from_size_align(64, 8).unwrap();
        let pointer = unsafe { allocator.alloc(layout) };
        assert!(!pointer.is_null());
        assert_eq!(allocator.0.load(Relaxed), 64);

        let resized = unsafe { allocator.realloc(pointer, layout, 128) };
        assert!(!resized.is_null());
        assert_eq!(allocator.0.load(Relaxed), 128);

        let shrunk =
            unsafe { allocator.realloc(resized, Layout::from_size_align(128, 8).unwrap(), 32) };
        assert!(!shrunk.is_null());
        assert_eq!(allocator.0.load(Relaxed), 32);
        unsafe { allocator.dealloc(shrunk, Layout::from_size_align(32, 8).unwrap()) };
        assert_eq!(allocator.0.load(Relaxed), 0);
    }
}
