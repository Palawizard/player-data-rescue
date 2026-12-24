package fr.palawi.playerdatarescue.core.drops;

import fr.palawi.playerdatarescue.core.attribution.Attribution;
import fr.palawi.playerdatarescue.core.attribution.ModResolver;
import fr.palawi.playerdatarescue.core.attribution.Suspect;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The units of a player's data that the game dropped while loading it, without failing the join
 * (trigger T4, SPEC.md section 2). Runs only when the cheap check of the band found something odd.
 */
public final class SilentDrops {
    private final DropProbe probe;
    private final ModResolver mods;
    private final Optional<Integer> dataVersion;
    private final Set<String> knownWrittenBack;
    private final List<Drop> drops = new ArrayList<>();
    private final Set<String> writtenBack = new LinkedHashSet<>();
    private Set<String> savedIds;

    /** @param inPart the game kept this stack without some of its content: what it kept must leave the slot */
    public record Drop(RescueResult.SetAside aside, boolean inPart) {}

    /**
     * @param writtenBack ids of mod data whose namespace is no installed mod, but that the game
     *     writes back, so a mod reads it under another name
     */
    public record Found(List<Drop> drops, Set<String> writtenBack) {}

    private SilentDrops(DropProbe probe, ModResolver mods, int dataVersion, Set<String> knownWrittenBack) {
        this.probe = probe;
        this.mods = mods;
        this.dataVersion = Optional.of(dataVersion);
        this.knownWrittenBack = knownWrittenBack;
    }

    /**
     * @param data what the game loaded the player from, after its data fixes
     * @param dataVersion the version those fixes brought it to
     * @param knownWrittenBack {@link Found#writtenBack} of earlier calls, not checked again
     */
    public static Found find(
            NbtCompound data, int dataVersion, DropProbe probe, ModResolver mods, Set<String> knownWrittenBack) {
        SilentDrops search = new SilentDrops(probe, mods, dataVersion, knownWrittenBack);
        PlayerData.of(data).units().forEach(search::check);
        return new Found(List.copyOf(search.drops), Set.copyOf(search.writtenBack));
    }

    /**
     * True when this key of mod data names a mod that is not installed. Cheap enough for every
     * join: the band asks it for each key the game does not know.
     */
    public static boolean ofMissingMod(String key, ModResolver mods) {
        return PlayerData.keyNamespace(key)
                .filter(mod -> !mods.isInstalled(mod))
                .isPresent();
    }

    private void check(Unit unit) {
        switch (unit.section()) {
            case INVENTORY, EQUIPMENT, ENDER_CHEST -> stack(unit);
            case EFFECTS -> {
                if (unit.payload() instanceof NbtCompound effect) {
                    probe.effectProblem(effect).ifPresent(problem -> add(unit, new DroppedException(problem)));
                }
            }
            case VEHICLE -> vehicle(unit);
            case ATTACHMENTS -> {
                Optional<Throwable> failure = probe.attachmentFailure(key(unit, "attachment."));
                if (failure.isPresent()) {
                    add(unit, failure.get());
                } else {
                    modKey(unit, key(unit, "attachment."));
                }
            }
            case UNKNOWN_KEY -> modKey(unit, key(unit, "key."));
            case RECIPE_BOOK, CORE -> {}
        }
    }

    private void stack(Unit unit) {
        if (!(unit.payload() instanceof NbtCompound payload) || !vanillaSlot(unit) || saysEmpty(payload)) {
            return;
        }
        DropProbe.Stack stack = probe.stack(unit);
        if (stack.fate() == DropProbe.Fate.KEPT) {
            return;
        }
        Set<String> missing = new LinkedHashSet<>(NestedItems.ids(payload));
        missing.removeIf(probe::itemExists);
        boolean inPart = stack.fate() == DropProbe.Fate.KEPT_IN_PART;
        if (inPart && missing.isEmpty()) {
            return;
        }
        String reason = inPart
                ? "the game lost " + String.join(", ", missing) + " inside this stack: " + stack.problem()
                : stack.problem();
        payload.string("id").filter(id -> !probe.itemExists(id)).ifPresent(missing::add);
        Set<String> namespaces = new LinkedHashSet<>();
        missing.forEach(id -> PlayerData.namespace(id).ifPresent(namespaces::add));
        if (namespaces.isEmpty()) {
            unit.namespace().ifPresent(namespaces::add);
        }
        drops.add(new Drop(setAside(unit, new DroppedException(reason), List.copyOf(namespaces)), inPart));
    }

    private void vehicle(Unit unit) {
        if (unit.payload() instanceof NbtCompound vehicle) {
            vehicle.compound("Entity")
                    .flatMap(entity -> entity.string("id"))
                    .filter(id -> !probe.entityTypeExists(id))
                    .ifPresent(id -> add(unit, new DroppedException("unknown entity type " + id)));
        }
    }

    private void modKey(Unit unit, String key) {
        if (!ofMissingMod(key, mods) || knownWrittenBack.contains(unit.id())) {
            return;
        }
        if (savedIds == null) {
            savedIds = new LinkedHashSet<>();
            PlayerData.of(probe.saved()).units().forEach(saved -> savedIds.add(saved.id()));
        }
        if (savedIds.contains(unit.id())) {
            writtenBack.add(unit.id());
        } else {
            add(unit, new DroppedException("no installed mod reads the key " + key));
        }
    }

    private void add(Unit unit, Throwable failure) {
        drops.add(new Drop(setAside(unit, failure, unit.namespace().stream().toList()), false));
    }

    private RescueResult.SetAside setAside(Unit unit, Throwable failure, List<String> namespaces) {
        List<Suspect> suspects = Attribution.rank(namespaces, Attribution.frames(failure, mods), mods);
        return new RescueResult.SetAside(unit, failure, suspects, dataVersion);
    }

    /** Slots the game itself loads; a mod that adds others loads them its own way. */
    private static boolean vanillaSlot(Unit unit) {
        if (unit.slot().isEmpty()) {
            return false;
        }
        return switch (unit.section()) {
            case EQUIPMENT -> true;
            case ENDER_CHEST -> Integer.parseInt(unit.slot().get()) < 27;
            default -> {
                int slot = Integer.parseInt(unit.slot().get());
                yield slot < 36 || (slot >= 100 && slot < 104) || slot == 150;
            }
        };
    }

    private static boolean saysEmpty(NbtCompound stack) {
        return stack.string("id").filter("minecraft:air"::equals).isPresent()
                || stack.number("Count")
                        .or(() -> stack.number("count"))
                        .filter(count -> count.intValue() <= 0)
                        .isPresent();
    }

    private static String key(Unit unit, String prefix) {
        return unit.id().substring(prefix.length());
    }
}
