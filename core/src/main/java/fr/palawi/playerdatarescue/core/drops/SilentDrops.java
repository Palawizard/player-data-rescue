package fr.palawi.playerdatarescue.core.drops;

import fr.palawi.playerdatarescue.core.attribution.Attribution;
import fr.palawi.playerdatarescue.core.attribution.ModResolver;
import fr.palawi.playerdatarescue.core.attribution.Suspect;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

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
    private final List<Drop> moved = new ArrayList<>();
    private final Map<Unit, Throwable> unchecked = new LinkedHashMap<>();
    private final Set<String> writtenBack = new LinkedHashSet<>();
    private Set<String> savedIds;

    /** @param inPart the game kept this stack without some of its content: what it kept must leave the slot */
    public record Drop(RescueResult.SetAside aside, boolean inPart) {}

    /**
     * @param drops what to set aside
     * @param moved stacks that lost some of their content, but that something moved out of their
     *     slot since the load: setting their data aside would make a second copy of what they kept
     * @param unchecked units whose check failed, with the failure
     * @param writtenBack ids of mod data whose namespace is no installed mod, but that the game
     *     writes back, so a mod reads it under another name
     */
    public record Found(List<Drop> drops, List<Drop> moved, Map<Unit, Throwable> unchecked, Set<String> writtenBack) {}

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
        for (Unit unit : PlayerData.of(data).units()) {
            try {
                search.check(unit);
            } catch (RuntimeException | LinkageError e) {
                search.unchecked.put(unit, e);
            }
        }
        return new Found(
                List.copyOf(search.drops),
                List.copyOf(search.moved),
                Collections.unmodifiableMap(search.unchecked),
                Set.copyOf(search.writtenBack));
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
        boolean inPart = stack.fate() == DropProbe.Fate.KEPT_IN_PART;
        Set<String> missing = inPart && stack.kept().isPresent()
                ? NestedItems.lost(payload, stack.kept().get())
                : unknownItems(payload);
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
        Drop drop = new Drop(setAside(unit, new DroppedException(reason), List.copyOf(namespaces)), inPart);
        (inPart && !probe.stillInSlot(unit) ? moved : drops).add(drop);
    }

    private Set<String> unknownItems(NbtCompound stack) {
        Set<String> ids = new LinkedHashSet<>(NestedItems.counts(stack).keySet());
        ids.removeIf(probe::itemExists);
        return ids;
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
            savedIds =
                    PlayerData.of(probe.saved()).units().stream().map(Unit::id).collect(Collectors.toSet());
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
