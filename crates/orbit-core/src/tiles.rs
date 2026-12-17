//! Map tile requests from the map view arrive one tile per call, from several
//! threads at once. Sent one by one, each would wait for its own trip through
//! Tor. This batcher gathers the tiles asked for within a few milliseconds and
//! sends them together, pipelined on a few streams, so a whole screen of
//! tiles costs about one round trip.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{mpsc, Mutex};
use std::time::Duration;

use crate::error::OrbitError;
use crate::transport::Transport;

type Reply = mpsc::Sender<Result<Vec<u8>, String>>;

/// Batches running at once (each on its own Tor stream).
const STREAMS: usize = 6;
/// Tiles per batch. The relay fetches a stream's tiles one after another, so
/// smaller batches on more streams finish sooner.
const BATCH: usize = 8;
/// How long the first request waits for the rest of the screen to join it.
const GATHER: Duration = Duration::from_millis(15);

#[derive(Default)]
pub(crate) struct TileBatcher {
    /// Waiting tiles, oldest first. The same tile asked twice waits once.
    pending: Mutex<Vec<(String, Vec<Reply>)>>,
    running: AtomicUsize,
    /// When the map last asked for a tile that wasn't on the phone.
    last_ask: Mutex<Option<std::time::Instant>>,
}

impl TileBatcher {
    /// Look-ahead loading waits for this: tiles on screen go first, and they
    /// get the whole connection instead of sharing it.
    pub(crate) fn wait_until_idle(&self, max: Duration) {
        let start = std::time::Instant::now();
        while start.elapsed() < max {
            let busy = self.running.load(Ordering::SeqCst) > 0
                || self.last_ask.lock().unwrap().is_some_and(|t| t.elapsed() < Duration::from_millis(700));
            if !busy {
                return;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
    }

    pub(crate) fn fetch(&self, transport: &dyn Transport, path: String) -> Result<Vec<u8>, OrbitError> {
        *self.last_ask.lock().unwrap() = Some(std::time::Instant::now());
        let (tx, rx) = mpsc::channel();
        {
            let mut p = self.pending.lock().unwrap();
            match p.iter_mut().find(|(q, _)| *q == path) {
                Some((_, waiters)) => waiters.push(tx),
                None => p.push((path, vec![tx])),
            }
        }
        self.run(transport);
        match rx.recv_timeout(Duration::from_secs(60)) {
            Ok(r) => r.map_err(OrbitError::Network),
            Err(_) => Err(OrbitError::Network("timed out".into())),
        }
    }

    /// Become one of the senders if a stream is free, and send batches until
    /// nothing is waiting. Newest requests go first: when the map moves on,
    /// the tiles now on screen matter more than the ones scrolled away.
    fn run(&self, transport: &dyn Transport) {
        loop {
            if self.running.fetch_update(Ordering::SeqCst, Ordering::SeqCst, |n| (n < STREAMS).then_some(n + 1)).is_err() {
                return; // every stream is busy; a running sender picks this up
            }
            std::thread::sleep(GATHER);
            loop {
                let batch: Vec<(String, Vec<Reply>)> = {
                    let mut p = self.pending.lock().unwrap();
                    let from = p.len().saturating_sub(BATCH);
                    p.drain(from..).collect()
                };
                if batch.is_empty() {
                    break;
                }
                let paths: Vec<String> = batch.iter().map(|(p, _)| p.clone()).collect();
                let results = transport.get_many(&paths);
                for ((_, waiters), r) in batch.into_iter().zip(results) {
                    let r = r.map_err(|e| e.to_string());
                    for w in waiters {
                        let _ = w.send(r.clone());
                    }
                }
            }
            self.running.fetch_sub(1, Ordering::SeqCst);
            // A tile may have arrived just as this sender finished.
            if self.pending.lock().unwrap().is_empty() {
                return;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wire::{SyncRequest, SyncResponse};
    use std::sync::Arc;

    #[derive(Default)]
    struct Counting {
        calls: AtomicUsize,
    }

    impl Transport for Counting {
        fn sync(&self, _: &SyncRequest) -> Result<SyncResponse, OrbitError> {
            unreachable!()
        }
        fn get_many(&self, paths: &[String]) -> Vec<Result<Vec<u8>, OrbitError>> {
            self.calls.fetch_add(1, Ordering::SeqCst);
            std::thread::sleep(Duration::from_millis(50));
            paths.iter().map(|p| Ok(p.as_bytes().to_vec())).collect()
        }
    }

    #[test]
    fn a_screen_of_tiles_goes_out_in_a_few_batches() {
        let t = Arc::new(Counting::default());
        let b = Arc::new(TileBatcher::default());
        let handles: Vec<_> = (0..24)
            .map(|i| {
                let (t, b) = (t.clone(), b.clone());
                std::thread::spawn(move || b.fetch(t.as_ref(), format!("/t/{}", i % 20)).unwrap())
            })
            .collect();
        for (i, h) in handles.into_iter().enumerate() {
            assert_eq!(h.join().unwrap(), format!("/t/{}", i % 20).into_bytes());
        }
        let calls = t.calls.load(Ordering::SeqCst);
        assert!(calls <= 6, "24 requests took {calls} round trips");
    }
}
