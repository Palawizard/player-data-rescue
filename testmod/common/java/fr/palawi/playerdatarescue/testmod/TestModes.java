package fr.palawi.playerdatarescue.testmod;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Failure modes of the dev-only test mod, per player name, read from {@code pdrtest.properties}
 * in the server folder. The file is read again on every call, so the smoke harness can switch
 * modes between two joins without restarting the server.
 *
 * <p>Example line: {@code S2Bot=attach,attachment-throws}.
 */
public final class TestModes {
    public static final String LOG_PREFIX = "[pdrtest] ";

    /** After each save, rename every stack of bricks of the player to an id from a mod that is not installed. */
    public static final String RENAME_ITEM = "rename-item";
    /** After each save, rename every active effect to an id from a mod that is not installed. */
    public static final String RENAME_EFFECT = "rename-effect";
    /** After each save, rename the root vehicle's entity type to one from a mod that is not installed. */
    public static final String RENAME_VEHICLE = "rename-vehicle";
    /** After each save, rename the first item inside the container in slot 17 the same way. */
    public static final String RENAME_NESTED_ITEM = "rename-nested-item";
    /** After each save, add mod data under a key of a mod that is not installed. */
    public static final String REMOVED_KEY = "removed-key";
    /** At the next save, make {@link #REMOVED_ITEM} exist, until the server stops. */
    public static final String REINSTALL_ITEM = "reinstall-item";
    /** After each save, cut the player file in half. */
    public static final String TRUNCATE = "truncate";
    /** After each save, cut both the player file and its {@code _old} copy in half. */
    public static final String TRUNCATE_BOTH = "truncate-both";
    /** On login, give the player the test attachment so it is saved. */
    public static final String ATTACH = "attach";
    /** Like {@link #ATTACH}, but saved as {@link #MARK}, which later saves keep as long as the player reads it. */
    public static final String ATTACH_MARKED = "attach-marked";

    public static final int MARK = 77;
    /** The test attachment's reader throws for this player. */
    public static final String ATTACHMENT_THROWS = "attachment-throws";
    /** The test attachment is saved in a form its own reader rejects. */
    public static final String UNREADABLE_ATTACHMENT = "unreadable-attachment";
    /** Placement throws for this player, whatever the saved data. */
    public static final String THROW_ON_PLACEMENT = "throw-on-placement";
    /**
     * Placement throws for this player only when the player instance read the test attachment
     * from its saved data: a placement failure caused by the data (trigger T3), which a placement
     * without that attachment gets past.
     */
    public static final String PLACEMENT_REJECTS_ATTACHMENT = "placement-rejects-attachment";
    /**
     * While this player is online, the dedicated server writes their data into {@code level.dat}
     * as {@code Data.Player} at each world save, as the integrated server does for its host
     * (Fabric 1.20.1 and 1.21.1, for the SPEC.md scenario S8 fixture).
     */
    public static final String HOST_DATA = "host-data";

    public static final String REMOVED_NAMESPACE = "pdrtest_removed";
    public static final String REMOVED_ITEM = REMOVED_NAMESPACE + ":brass_ingot";
    public static final String REMOVED_EFFECT = REMOVED_NAMESPACE + ":poison_cloud";
    public static final String REMOVED_VEHICLE = REMOVED_NAMESPACE + ":cart";
    public static final String REMOVED_DATA = REMOVED_NAMESPACE + ":energy";
    public static final String ATTACHMENT_ID = "pdrtest:broken";
    /** Fabric: a key this mod writes with every player although no mod has its namespace as an id. */
    public static final String KEPT_KEY = "pdrtest_alias:kept";
    /** Where Fabric API keeps its attachments; on Fabric, {@link #REMOVED_KEY} fills it too. */
    public static final String FABRIC_ATTACHMENTS = "fabric:attachments";

    public static final int INVENTORY_SLOT = 17;

    /** The compound where this loader keeps the data of mods; empty when they write to the root. */
    public static volatile String modDataKey = "";

    private static final Set<Object> READ_ATTACHMENT = Collections.newSetFromMap(new WeakHashMap<>());

    private TestModes() {}

    /** The test attachment's reader ran on this player instance. */
    public static synchronized void attachmentRead(Object player) {
        READ_ATTACHMENT.add(player);
    }

    /**
     * Throws at the end of placement for {@link #THROW_ON_PLACEMENT}, and for {@link
     * #PLACEMENT_REJECTS_ATTACHMENT} when this player instance read the test attachment.
     */
    public static void checkPlacement(String playerName, Object player) {
        if (has(playerName, THROW_ON_PLACEMENT)) {
            throw failure("placement of " + playerName);
        }
        boolean read;
        synchronized (TestModes.class) {
            read = READ_ATTACHMENT.contains(player);
        }
        if (read && has(playerName, PLACEMENT_REJECTS_ATTACHMENT)) {
            throw failure("placement of " + playerName + " with attachment " + ATTACHMENT_ID);
        }
    }

    /** The value to save the test attachment with. */
    public static int attachmentValue(String playerName, int value) {
        return has(playerName, ATTACH_MARKED) ? MARK : value;
    }

    public static boolean has(String playerName, String mode) {
        Properties properties = new Properties();
        Path file = Path.of("pdrtest.properties");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            throw new IllegalStateException("pdrtest: cannot read " + file.toAbsolutePath(), e);
        }
        String modes = properties.getProperty(playerName, "");
        return Arrays.stream(modes.split(",")).map(String::trim).anyMatch(mode::equals);
    }

    /** Thrown on purpose, so the failure is easy to find in a log. */
    public static RuntimeException failure(String what) {
        return new IllegalStateException("pdrtest: deliberate failure: " + what);
    }
}
