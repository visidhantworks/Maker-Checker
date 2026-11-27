package com.lcode.makerchecker.security;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Local session admission for a single application instance. Never restores sessions after restart. */
@Component
public class SessionRegistry {
    public enum Status { ACTIVE, INVALID, REPLACED }

    private record AccountChannel(String user, String channel) { }
    private record Entry(long id, AccountChannel account, byte[] tokenHash, Instant created, Instant lastActivity,
                         Instant idleExpiry, Instant absoluteExpiry, Status status) {
        boolean expired(Instant now) {
            return !idleExpiry.isAfter(now) || !absoluteExpiry.isAfter(now);
        }
        Entry with(Status state, Instant activity, Instant idle) {
            return new Entry(id, account, tokenHash, created, activity, idle, absoluteExpiry, state);
        }
    }

    private final Clock clock;
    private final Map<Long, Entry> sessions = new HashMap<>();
    private final Map<AccountChannel, Long> current = new HashMap<>();
    private final Map<String, Instant> revokedThrough = new HashMap<>();

    public SessionRegistry() { this(Clock.systemUTC()); }
    SessionRegistry(Clock clock) { this.clock = clock; }

    public synchronized Status validate(long id, String token) {
        Entry entry = sessions.get(id);
        Instant now = clock.instant();
        if (entry == null || entry.expired(now) || entry.status() == Status.INVALID) return Status.INVALID;
        byte[] tokenHash = hash(token);
        if (MessageDigest.isEqual(entry.tokenHash(), tokenHash)) return entry.status();
        // Browser tabs share the newest cookie, but the old tab still sends its original session ID.
        Entry latest = sessions.get(current.get(entry.account()));
        if (entry.status() == Status.REPLACED && latest != null && latest.id() > id
                && latest.status() == Status.ACTIVE && !latest.expired(now)
                && MessageDigest.isEqual(latest.tokenHash(), tokenHash)) {
            return Status.REPLACED;
        }
        return Status.INVALID;
    }

    public void registerAfterCommit(long id, String user, String channel, String token, Instant created,
                                    Instant idleExpiry, Instant absoluteExpiry, Long replacedId) {
        var entry = new Entry(id, new AccountChannel(user, channel), hash(token), created, created,
                idleExpiry, absoluteExpiry, Status.ACTIVE);
        afterCommit(() -> register(entry, replacedId));
    }

    private synchronized void register(Entry entry, Long replacedId) {
        Instant now = clock.instant();
        Instant fence = revokedThrough.get(entry.account().user());
        if (entry.expired(now) || (fence != null && !entry.created().isAfter(fence))) return;
        Long previous = current.get(entry.account());
        if (previous != null && previous >= entry.id()) return;
        if (previous != null) {
            sessions.computeIfPresent(previous, (id, row) -> row.with(
                    id.equals(replacedId) && row.status() == Status.ACTIVE ? Status.REPLACED : Status.INVALID,
                    row.lastActivity(), row.idleExpiry()));
        }
        current.put(entry.account(), entry.id());
        sessions.put(entry.id(), entry);
    }

    public void refreshAfterCommit(long id, Instant activity, Instant idleExpiry) {
        afterCommit(() -> refresh(id, activity, idleExpiry));
    }

    private synchronized void refresh(long id, Instant activity, Instant idleExpiry) {
        sessions.computeIfPresent(id, (key, row) -> row.status() == Status.ACTIVE && activity.isAfter(row.lastActivity())
                ? row.with(Status.ACTIVE, activity, idleExpiry) : row);
    }

    public void endAfterCommit(long id) { afterCommit(() -> invalidate(id)); }

    public synchronized void invalidate(long id) {
        // Keep a tombstone until expiry to prevent a delayed same-channel update from restoring it.
        sessions.computeIfPresent(id, (key, row) -> row.with(Status.INVALID, row.lastActivity(), row.idleExpiry()));
    }

    public void endUserAfterCommit(String user) { afterCommit(() -> endUser(user)); }

    private synchronized void endUser(String user) {
        revokedThrough.put(user, clock.instant());
        sessions.values().removeIf(row -> row.account().user().equals(user));
        current.keySet().removeIf(account -> account.user().equals(user));
    }

    public synchronized void prune() {
        Instant now = clock.instant();
        sessions.values().removeIf(row -> row.expired(now));
        current.values().removeIf(id -> !sessions.containsKey(id));
        revokedThrough.values().removeIf(at -> at.isBefore(now.minusSeconds(3600)));
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
        } else {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { action.run(); }
            });
        }
    }

    private static byte[] hash(String token) {
        return PinProofCrypto.hash(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
