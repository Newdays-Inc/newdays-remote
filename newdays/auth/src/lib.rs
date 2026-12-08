// NEWDAYS: rotation grace (spec PHASE5 s4.4, wave 5.3; timeline PHASE4 s6.4). Licence: AGPL-3.0, as the rest of this
// repository (newdays/MODIFICATIONS.md).
//
// RustDesk has one permanent password. During a rotation the device must keep accepting the PREVIOUS password from
// `commitRotation` until `finishRotation`, and at most 24 hours after the commit (owner decision Q4). The Android app
// (ca.newdays.remote.control) owns the persisted rotation state and installs the previous password here at commit and
// at every service start; src/server/connection.rs `validate_password` asks [RotationGrace::accepts] (one
// `// NEWDAYS: rotation-grace` line applied by newdays/apply-config.sh) after the stock checks failed.
//
// This file is compiled twice: as the crate `newdays_auth` for `cargo test` (std only, no dependency) and as the
// module `crate::newdays::auth` of librustdesk.so (`#[path]` in src/newdays.rs). Keep it free of crate-level
// attributes and dependencies. The password is never logged, printed or formatted (Debug shows only whether a grace
// is active).

/// Safety cap: the previous password is refused 24 h after the commit, even without `finishRotation` (Q4).
/// Mirrored by `ca.newdays.remote.control.RotationRules.GRACE_CAP_MS` (a JUnit test reads this line).
pub const GRACE_CAP_MS: u64 = 86_400_000;

/// The wall clock may step back a little after the commit (NTP); the grace survives a step of up to 10 minutes.
/// A larger step back refuses the previous password until the clock is past the commit again (fail closed).
/// Mirrored by `ca.newdays.remote.control.RotationRules.CLOCK_BACK_TOLERANCE_MS`.
pub const CLOCK_BACK_TOLERANCE_MS: u64 = 600_000;

/// Whether `now_ms` (wall clock, ms since the epoch) lies in the grace window of a commit at `committed_at_ms`:
/// `committed - tolerance <= now < committed + cap`.
pub fn in_grace_window(committed_at_ms: u64, now_ms: u64) -> bool {
    now_ms.saturating_add(CLOCK_BACK_TOLERANCE_MS) >= committed_at_ms
        && now_ms < committed_at_ms.saturating_add(GRACE_CAP_MS)
}

/// Whether the cap has passed for good (the clock is at or after commit + cap). A clock that stepped back is not
/// "expired": the grace is only paused (see [in_grace_window]).
pub fn grace_expired(committed_at_ms: u64, now_ms: u64) -> bool {
    now_ms >= committed_at_ms.saturating_add(GRACE_CAP_MS)
}

/// Comparison without an early exit on the first different byte (lengths are not secret).
pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub enum GraceError {
    /// The previous password is empty (nothing to accept).
    EmptyPassword,
    /// The commit is already past the cap: nothing is installed.
    Expired,
}

struct Previous {
    password: String,
    committed_at_ms: u64,
}

impl Drop for Previous {
    fn drop(&mut self) {
        wipe(&mut self.password);
    }
}

/// Overwrite the bytes before the memory is freed (zero bytes stay valid UTF-8).
fn wipe(s: &mut String) {
    // SAFETY: every byte becomes 0, which is valid UTF-8; the String is cleared right after.
    let bytes = unsafe { s.as_mut_vec() };
    for b in bytes.iter_mut() {
        *b = 0;
    }
    std::hint::black_box(&bytes);
    s.clear();
}

/// The previous password of the committed rotation, if any, and its commit time.
pub struct RotationGrace {
    previous: Option<Previous>,
}

impl std::fmt::Debug for RotationGrace {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("RotationGrace").field("installed", &self.previous.is_some()).finish()
    }
}

impl Default for RotationGrace {
    fn default() -> Self {
        Self::new()
    }
}

impl RotationGrace {
    pub const fn new() -> Self {
        Self { previous: None }
    }

    /// Install (or replace) the previous password of a rotation committed at `committed_at_ms`.
    /// Refused (and any older grace removed) when the password is empty or the cap has passed.
    pub fn set(&mut self, previous: &str, committed_at_ms: u64, now_ms: u64) -> Result<(), GraceError> {
        self.clear();
        if previous.is_empty() {
            return Err(GraceError::EmptyPassword);
        }
        if grace_expired(committed_at_ms, now_ms) {
            return Err(GraceError::Expired);
        }
        self.previous = Some(Previous { password: previous.to_owned(), committed_at_ms });
        Ok(())
    }

    /// `finishRotation`, an aborted commit, or the cap seen by the app: the previous password is refused from now on.
    pub fn clear(&mut self) {
        self.previous = None;
    }

    /// True while a previous password is installed and the clock is in its window. Drops it once the cap passed.
    pub fn is_active(&mut self, now_ms: u64) -> bool {
        let committed = match &self.previous {
            Some(p) => p.committed_at_ms,
            None => return false,
        };
        if grace_expired(committed, now_ms) {
            self.clear();
            return false;
        }
        in_grace_window(committed, now_ms)
    }

    /// Whether a login that the stock checks refused is accepted with the previous password: only while the grace is
    /// active, and only if `verify` (the stock challenge check of the password) says it matches. `verify` is not
    /// called when no grace is active.
    pub fn accepts<F: FnOnce(&str) -> bool>(&mut self, now_ms: u64, verify: F) -> bool {
        if !self.is_active(now_ms) {
            return false;
        }
        match &self.previous {
            Some(p) => verify(&p.password),
            None => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    const T0: u64 = 1_765_000_000_000; // a wall-clock time in 2025

    #[test]
    fn constants_match_the_spec() {
        assert_eq!(GRACE_CAP_MS, 24 * 60 * 60 * 1000);
        assert_eq!(CLOCK_BACK_TOLERANCE_MS, 10 * 60 * 1000);
    }

    #[test]
    fn nothing_installed_accepts_nothing_and_never_verifies() {
        let mut g = RotationGrace::new();
        let called = Cell::new(false);
        assert!(!g.accepts(T0, |_| {
            called.set(true);
            true
        }));
        assert!(!called.get());
        assert!(!g.is_active(T0));
    }

    #[test]
    fn installed_grace_asks_verify_with_the_previous_password() {
        let mut g = RotationGrace::new();
        g.set("OldPassword123456789", T0, T0).unwrap();
        assert!(g.accepts(T0 + 1, |p| p == "OldPassword123456789"));
        assert!(!g.accepts(T0 + 1, |p| p == "SomethingElse"));
        // verify returning false does not remove the grace
        assert!(g.is_active(T0 + 2));
    }

    #[test]
    fn cap_boundary_is_exactly_24_hours_after_the_commit() {
        let mut g = RotationGrace::new();
        g.set("old", T0, T0).unwrap();
        assert!(g.accepts(T0 + GRACE_CAP_MS - 1, |_| true));
        assert!(!g.accepts(T0 + GRACE_CAP_MS, |_| true));
        // dropped for good: a clock going back afterwards does not revive it
        assert!(!g.accepts(T0, |_| true));
    }

    #[test]
    fn clock_step_back_within_tolerance_keeps_the_grace() {
        let mut g = RotationGrace::new();
        g.set("old", T0, T0).unwrap();
        assert!(g.accepts(T0 - CLOCK_BACK_TOLERANCE_MS, |_| true));
    }

    #[test]
    fn clock_step_back_beyond_tolerance_refuses_but_keeps_it_installed() {
        let mut g = RotationGrace::new();
        g.set("old", T0, T0).unwrap();
        assert!(!g.accepts(T0 - CLOCK_BACK_TOLERANCE_MS - 1, |_| true));
        // the clock corrects itself: accepted again (still inside the cap)
        assert!(g.accepts(T0 + 5, |_| true));
    }

    #[test]
    fn set_refuses_an_expired_commit_and_removes_the_old_grace() {
        let mut g = RotationGrace::new();
        g.set("old", T0, T0).unwrap();
        assert_eq!(g.set("older", T0, T0 + GRACE_CAP_MS), Err(GraceError::Expired));
        assert!(!g.accepts(T0 + 1, |_| true));
    }

    #[test]
    fn set_refuses_an_empty_password() {
        let mut g = RotationGrace::new();
        g.set("old", T0, T0).unwrap();
        assert_eq!(g.set("", T0, T0), Err(GraceError::EmptyPassword));
        assert!(!g.is_active(T0));
    }

    #[test]
    fn set_replaces_the_previous_grace() {
        let mut g = RotationGrace::new();
        g.set("first", T0, T0).unwrap();
        g.set("second", T0 + 1000, T0 + 1000).unwrap();
        assert!(!g.accepts(T0 + 2000, |p| p == "first"));
        assert!(g.accepts(T0 + 2000, |p| p == "second"));
        // the cap follows the newer commit
        assert!(g.accepts(T0 + 1000 + GRACE_CAP_MS - 1, |_| true));
    }

    #[test]
    fn clear_ends_the_grace_at_once() {
        let mut g = RotationGrace::new();
        g.set("old", T0, T0).unwrap();
        g.clear();
        assert!(!g.accepts(T0 + 1, |_| true));
        g.clear(); // idempotent
    }

    #[test]
    fn restart_reinstalls_with_the_original_commit_time() {
        // A service restart 23 h after the commit installs the same commit time: one hour of grace is left.
        let mut g = RotationGrace::new();
        let now = T0 + 23 * 3_600_000;
        g.set("old", T0, now).unwrap();
        assert!(g.accepts(now, |_| true));
        assert!(!g.accepts(T0 + GRACE_CAP_MS, |_| true));
    }

    #[test]
    fn window_helpers() {
        assert!(in_grace_window(T0, T0));
        assert!(!in_grace_window(T0, T0 + GRACE_CAP_MS));
        assert!(in_grace_window(T0, T0 - CLOCK_BACK_TOLERANCE_MS));
        assert!(!in_grace_window(T0, T0 - CLOCK_BACK_TOLERANCE_MS - 1));
        assert!(!grace_expired(T0, T0 + GRACE_CAP_MS - 1));
        assert!(grace_expired(T0, T0 + GRACE_CAP_MS));
        // no overflow at the ends of the range
        assert!(!in_grace_window(u64::MAX, 0));
        assert!(!grace_expired(u64::MAX, u64::MAX - 1));
    }

    #[test]
    fn debug_never_shows_the_password() {
        let mut g = RotationGrace::new();
        g.set("SecretPw", T0, T0).unwrap();
        let shown = format!("{:?}", g);
        assert!(!shown.contains("SecretPw"));
        assert!(shown.contains("installed: true"));
    }

    #[test]
    fn constant_time_eq_basics() {
        assert!(constant_time_eq(b"", b""));
        assert!(constant_time_eq(b"abc", b"abc"));
        assert!(!constant_time_eq(b"abc", b"abd"));
        assert!(!constant_time_eq(b"abc", b"ab"));
        assert!(!constant_time_eq(&[0u8; 32], &[1u8; 32]));
    }
}
