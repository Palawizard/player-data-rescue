package fr.palawi.playerdatarescue.mc;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Problems the game or the loader reported while decoding, seen where they log them. The count
 * covers every thread and everything the game decodes, so a change during a player's load only
 * means that the load is worth a closer look.
 */
public final class DecodeProblems {
    private static final AtomicInteger COUNT = new AtomicInteger();
    /** By player instance, then attachment key (NeoForge). */
    private static final Map<Object, Map<String, Throwable>> ATTACHMENTS = new WeakHashMap<>();

    private DecodeProblems() {}

    public static void reported() {
        COUNT.incrementAndGet();
    }

    static int count() {
        return COUNT.get();
    }

    public static void attachment(Object player, String key, Throwable failure) {
        synchronized (ATTACHMENTS) {
            ATTACHMENTS.computeIfAbsent(player, p -> new HashMap<>()).put(key, failure);
        }
        reported();
    }

    static Map<String, Throwable> attachments(Object player) {
        synchronized (ATTACHMENTS) {
            return Map.copyOf(ATTACHMENTS.getOrDefault(player, Map.of()));
        }
    }
}
