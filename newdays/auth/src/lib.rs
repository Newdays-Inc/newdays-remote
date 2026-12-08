// NEWDAYS: rotation grace (spec PHASE5 s4.4, wave 5.3; timeline PHASE4 s6.4). Licence: AGPL-3.0, as the rest of this
// repository (newdays/MODIFICATIONS.md).
//
// RustDesk has one permanent password. During a rotation the device must keep accepting the PREVIOUS password from
// `commitRotation` until `finishRotation`, and at most 24 hours after the commit (owner decision Q4). The Android app
// (ca.newdays.remote.control) owns the persisted rotation state and installs the previous password here at commit and
// at every service start, as its HASH only (h1 = SHA256(password || salt), what RustDesk itself stores; s4.4); src/server/connection.rs `validate_password` asks [RotationGrace::accepts] (one
// `// NEWDAYS: rotation-grace` line applied by newdays/apply-config.sh) after the stock checks failed.
//
// This file is compiled twice: as the crate `newdays_auth` for `cargo test` (std only, no dependency) and as the
// module `crate::newdays::auth` of librustdesk.so (`#[path]` in src/newdays.rs). Keep it free of crate-level
// attributes and dependencies. No plaintext is kept; h1 is never logged, printed or formatted (Debug shows only
// whether a grace is active) and is zeroed when dropped.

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

/// Length of RustDesk's h1 = SHA256(password || salt) (`hbb_common::config::PERMANENT_PASSWORD_H1_LEN`).
pub const H1_LEN: usize = 32;

#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub enum GraceError {
    /// No salt: the core has no usable permanent password storage (nothing could be checked).
    EmptySalt,
    /// The commit is already past the cap: nothing is installed.
    Expired,
}

/// The previous password as RustDesk's h1 (never the plaintext, s4.4), the salt it was computed with, the commit time.
struct Previous {
    h1: [u8; H1_LEN],
    salt: String,
    committed_at_ms: u64,
}

impl Drop for Previous {
    fn drop(&mut self) {
        wipe_bytes(&mut self.h1);
    }
}

/// Overwrite secret bytes before the memory is freed.
pub fn wipe_bytes(bytes: &mut [u8]) {
    for b in bytes.iter_mut() {
        // SAFETY: a valid, aligned &mut u8; volatile so the store is not optimised away before the free.
        unsafe { std::ptr::write_volatile(b, 0) };
    }
    std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
}

/// Overwrite a String's bytes, then clear it (zero bytes stay valid UTF-8). Used on JNI-side plaintext copies.
pub fn wipe_string(s: &mut String) {
    // SAFETY: every byte becomes 0, which is valid UTF-8; the String is cleared right after.
    wipe_bytes(unsafe { s.as_mut_vec() });
    s.clear();
}

/// The previous password of the committed rotation (as h1), if any, and its commit time.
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

    /// Install (or replace) the previous password, as `h1` over `salt`, of a rotation committed at `committed_at_ms`.
    /// Refused (and any older grace removed) when the salt is empty or the cap has passed.
    pub fn set(&mut self, h1: [u8; H1_LEN], salt: &str, committed_at_ms: u64, now_ms: u64) -> Result<(), GraceError> {
        let mut h1 = h1;
        self.clear();
        let result = if salt.is_empty() {
            Err(GraceError::EmptySalt)
        } else if grace_expired(committed_at_ms, now_ms) {
            Err(GraceError::Expired)
        } else {
            self.previous = Some(Previous { h1, salt: salt.to_owned(), committed_at_ms });
            Ok(())
        };
        wipe_bytes(&mut h1);
        result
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
    /// active, only when the connection's `salt` is the one h1 was computed with (else fail closed), and only if
    /// `verify` (the stock challenge check of an h1, `Connection::verify_h1`) says it matches. `verify` is not called
    /// otherwise.
    pub fn accepts<F: FnOnce(&[u8]) -> bool>(&mut self, now_ms: u64, salt: &str, verify: F) -> bool {
        self.check(now_ms, salt, verify) == GraceCheck::Accepted
    }

    /// [Self::accepts] with the reason of a refusal (for a log line; never the hash).
    pub fn check<F: FnOnce(&[u8]) -> bool>(&mut self, now_ms: u64, salt: &str, verify: F) -> GraceCheck {
        if !self.is_active(now_ms) {
            return GraceCheck::Inactive;
        }
        match &self.previous {
            Some(p) if !salt.is_empty() && p.salt == salt => {
                if verify(&p.h1[..]) {
                    GraceCheck::Accepted
                } else {
                    GraceCheck::NoMatch
                }
            }
            Some(_) => GraceCheck::SaltDiffers,
            None => GraceCheck::Inactive,
        }
    }
}

/// The outcome of one grace check ([RotationGrace::check]).
#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub enum GraceCheck {
    /// No grace installed, or the clock is outside its window.
    Inactive,
    /// A grace is active but the connection's salt is not the one the previous password was hashed with (or empty):
    /// refused without checking (fail closed). Expected only if the core's salt changed after the grace was installed.
    SaltDiffers,
    /// Checked: the login is not the previous password.
    NoMatch,
    /// The login is the previous password.
    Accepted,
}

/// At most one log line per `interval_ms` (wall clock; a clock that steps back allows a line again). Used for the
/// warning when the grace is skipped because the salt differs, which every login attempt would otherwise repeat.
#[derive(Debug)]
pub struct LogThrottle {
    interval_ms: u64,
    last_ms: Option<u64>,
}

impl LogThrottle {
    pub const fn new(interval_ms: u64) -> Self {
        Self { interval_ms, last_ms: None }
    }

    /// True when a line may be logged at `now_ms` (then the next one waits `interval_ms`).
    pub fn allow(&mut self, now_ms: u64) -> bool {
        let ok = match self.last_ms {
            None => true,
            Some(last) => now_ms < last || now_ms - last >= self.interval_ms,
        };
        if ok {
            self.last_ms = Some(now_ms);
        }
        ok
    }
}

/// Interval of the "grace skipped: salt differs" warning (src/newdays.rs).
pub const SALT_WARN_INTERVAL_MS: u64 = 60_000;

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    const T0: u64 = 1_765_000_000_000; // a wall-clock time in 2025
    const SALT: &str = "salt12";
    const OLD: [u8; H1_LEN] = [7u8; H1_LEN];
    const OTHER: [u8; H1_LEN] = [9u8; H1_LEN];

    fn any(_: &[u8]) -> bool {
        true
    }

    #[test]
    fn constants_match_the_spec() {
        assert_eq!(GRACE_CAP_MS, 24 * 60 * 60 * 1000);
        assert_eq!(CLOCK_BACK_TOLERANCE_MS, 10 * 60 * 1000);
        assert_eq!(H1_LEN, 32);
    }

    #[test]
    fn nothing_installed_accepts_nothing_and_never_verifies() {
        let mut g = RotationGrace::new();
        let called = Cell::new(false);
        assert!(!g.accepts(T0, SALT, |_| {
            called.set(true);
            true
        }));
        assert!(!called.get());
        assert!(!g.is_active(T0));
    }

    #[test]
    fn installed_grace_asks_verify_with_the_previous_h1() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        assert!(g.accepts(T0 + 1, SALT, |h| h == &OLD[..]));
        assert!(!g.accepts(T0 + 1, SALT, |h| h == &OTHER[..]));
        // verify returning false does not remove the grace
        assert!(g.is_active(T0 + 2));
    }

    #[test]
    fn another_salt_fails_closed_without_verifying() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        let called = Cell::new(false);
        assert!(!g.accepts(T0 + 1, "salt99", |_| {
            called.set(true);
            true
        }));
        assert!(!g.accepts(T0 + 1, "", |_| {
            called.set(true);
            true
        }));
        assert!(!called.get());
        assert!(g.accepts(T0 + 1, SALT, any));
    }

    #[test]
    fn check_tells_why_a_login_was_not_accepted() {
        let mut g = RotationGrace::new();
        assert_eq!(g.check(T0, SALT, any), GraceCheck::Inactive);
        g.set(OLD, SALT, T0, T0).unwrap();
        assert_eq!(g.check(T0 + 1, "salt99", any), GraceCheck::SaltDiffers);
        assert_eq!(g.check(T0 + 1, "", any), GraceCheck::SaltDiffers);
        assert_eq!(g.check(T0 + 1, SALT, |h| h == &OTHER[..]), GraceCheck::NoMatch);
        assert_eq!(g.check(T0 + 1, SALT, |h| h == &OLD[..]), GraceCheck::Accepted);
        // outside the window (cap passed): inactive, not a salt problem
        assert_eq!(g.check(T0 + GRACE_CAP_MS, "salt99", any), GraceCheck::Inactive);
    }

    #[test]
    fn log_throttle_allows_one_line_per_interval() {
        let mut t = LogThrottle::new(SALT_WARN_INTERVAL_MS);
        assert!(t.allow(T0));
        assert!(!t.allow(T0));
        assert!(!t.allow(T0 + SALT_WARN_INTERVAL_MS - 1));
        assert!(t.allow(T0 + SALT_WARN_INTERVAL_MS));
        assert!(!t.allow(T0 + SALT_WARN_INTERVAL_MS + 1));
        // a clock that stepped back does not silence the warning for good
        assert!(t.allow(T0 - 5));
        assert_eq!(SALT_WARN_INTERVAL_MS, 60_000);
    }

    #[test]
    fn cap_boundary_is_exactly_24_hours_after_the_commit() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        assert!(g.accepts(T0 + GRACE_CAP_MS - 1, SALT, any));
        assert!(!g.accepts(T0 + GRACE_CAP_MS, SALT, any));
        // dropped for good: a clock going back afterwards does not revive it
        assert!(!g.accepts(T0, SALT, any));
    }

    #[test]
    fn clock_step_back_within_tolerance_keeps_the_grace() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        assert!(g.accepts(T0 - CLOCK_BACK_TOLERANCE_MS, SALT, any));
    }

    #[test]
    fn clock_step_back_beyond_tolerance_refuses_but_keeps_it_installed() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        assert!(!g.accepts(T0 - CLOCK_BACK_TOLERANCE_MS - 1, SALT, any));
        // the clock corrects itself: accepted again (still inside the cap)
        assert!(g.accepts(T0 + 5, SALT, any));
    }

    #[test]
    fn set_refuses_an_expired_commit_and_removes_the_old_grace() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        assert_eq!(g.set(OTHER, SALT, T0, T0 + GRACE_CAP_MS), Err(GraceError::Expired));
        assert!(!g.accepts(T0 + 1, SALT, any));
    }

    #[test]
    fn set_refuses_an_empty_salt() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        assert_eq!(g.set(OLD, "", T0, T0), Err(GraceError::EmptySalt));
        assert!(!g.is_active(T0));
    }

    #[test]
    fn set_replaces_the_previous_grace() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        g.set(OTHER, SALT, T0 + 1000, T0 + 1000).unwrap();
        assert!(!g.accepts(T0 + 2000, SALT, |h| h == &OLD[..]));
        assert!(g.accepts(T0 + 2000, SALT, |h| h == &OTHER[..]));
        // the cap follows the newer commit
        assert!(g.accepts(T0 + 1000 + GRACE_CAP_MS - 1, SALT, any));
    }

    #[test]
    fn clear_ends_the_grace_at_once() {
        let mut g = RotationGrace::new();
        g.set(OLD, SALT, T0, T0).unwrap();
        g.clear();
        assert!(!g.accepts(T0 + 1, SALT, any));
        g.clear(); // idempotent
    }

    #[test]
    fn restart_reinstalls_with_the_original_commit_time() {
        // A service restart 23 h after the commit installs the same commit time: one hour of grace is left.
        let mut g = RotationGrace::new();
        let now = T0 + 23 * 3_600_000;
        g.set(OLD, SALT, T0, now).unwrap();
        assert!(g.accepts(now, SALT, any));
        assert!(!g.accepts(T0 + GRACE_CAP_MS, SALT, any));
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
    fn debug_never_shows_the_hash() {
        let mut g = RotationGrace::new();
        g.set([0xABu8; H1_LEN], SALT, T0, T0).unwrap();
        let shown = format!("{:?}", g);
        assert!(!shown.contains("171")); // 0xAB
        assert!(!shown.to_lowercase().contains("ab, ab"));
        assert!(shown.contains("installed: true"));
    }

    #[test]
    fn wipe_helpers_zero_the_bytes() {
        let mut b = [5u8; 8];
        wipe_bytes(&mut b);
        assert_eq!(b, [0u8; 8]);
        let mut s = String::from("Secret1");
        wipe_string(&mut s);
        assert!(s.is_empty());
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
