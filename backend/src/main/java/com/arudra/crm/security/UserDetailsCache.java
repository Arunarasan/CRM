package com.arudra.crm.security;

import org.springframework.security.core.userdetails.UserDetails;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Short-lived in-memory copy of each signed-in user's {@link UserDetails} (roles + permissions).
 * The JWT filter used to reload these from the database on EVERY request, which cost several queries
 * per call. Entries live a few seconds and are dropped whenever a User or Role row is saved, so a
 * deactivation, lock or role change still takes effect almost immediately.
 */
public final class UserDetailsCache {

    private static final long TTL_MS = 15_000;
    private static final int MAX_ENTRIES = 2_000;

    private record Entry(UserDetails details, long loadedAt) {}

    private static final ConcurrentHashMap<String, Entry> CACHE = new ConcurrentHashMap<>();

    private UserDetailsCache() {}

    /** Cached details for the user, loading (and storing) them with {@code loader} when missing or stale. */
    public static UserDetails get(String email, Function<String, UserDetails> loader) {
        long now = System.currentTimeMillis();
        Entry e = CACHE.get(email);
        if (e != null && now - e.loadedAt() < TTL_MS) return e.details();
        UserDetails fresh = loader.apply(email); // throws UsernameNotFoundException when gone — never cached
        if (CACHE.size() >= MAX_ENTRIES) CACHE.clear();
        CACHE.put(email, new Entry(fresh, now));
        return fresh;
    }

    /** Forget everything — called when any user or role changes. */
    public static void evictAll() {
        CACHE.clear();
    }
}
