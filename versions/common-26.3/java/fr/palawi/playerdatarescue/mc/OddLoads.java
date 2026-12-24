package fr.palawi.playerdatarescue.mc;

import com.mojang.serialization.DataResult;
import fr.palawi.playerdatarescue.core.ModInfo;
import fr.palawi.playerdatarescue.core.data.Section;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.TagValueOutput;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Looks at each player the game loads for signs that it dropped something (ADR-PDR-015). */
public final class OddLoads {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);
    private static @Nullable Read lastRead;

    private record Read(UUID id, CompoundTag tag, int problemsBefore) {}

    private OddLoads() {}

    /**
     * The game read the data of this player. The read that matters is the one of {@code
     * PrepareSpawnTask$Ready#spawn}, right before the player is loaded and placed on the server
     * thread; the earlier one of the configuration phase is replaced by it.
     */
    public static void read(MinecraftServer server, UUID id, Optional<CompoundTag> data) {
        if (server.isSameThread()) {
            lastRead =
                    data.map(tag -> new Read(id, tag, DecodeProblems.count())).orElse(null);
        }
    }

    /** The player is loaded, and about to be placed. */
    public static void loaded(ServerPlayer player) {
        UUID id = player.getUUID();
        long start = Timing.start();
        try {
            Read read = lastRead;
            lastRead = null;
            if (RescueService.active()) {
                DropService.loaded(
                        id,
                        Optional.ofNullable(read)
                                .filter(r -> r.id().equals(id) && odd(player, r))
                                .map(r -> new Loaded(player, r.tag())));
            }
        } catch (RuntimeException | LinkageError e) {
            DropService.unchecked(id);
            LOGGER.error(
                    "[{}] could not check what the game loaded for {} ({}); anything it dropped is lost at the next"
                            + " save, as without this mod",
                    ModInfo.MOD_ID,
                    player.getGameProfile().name(),
                    id,
                    e);
        } finally {
            Timing.stop(id, start);
        }
    }

    private static boolean odd(ServerPlayer player, Read read) {
        CompoundTag tag = read.tag();
        return DecodeProblems.count() != read.problemsBefore()
                || tag.getListOrEmpty("active_effects").size()
                        > player.getActiveEffects().size()
                || unknownVehicle(tag)
                || DropService.anyOfMissingMod(
                        tag.keySet(),
                        container -> tag.getCompoundOrEmpty(container).keySet());
    }

    private static boolean unknownVehicle(CompoundTag tag) {
        return tag.getCompoundOrEmpty("RootVehicle")
                .getCompoundOrEmpty("Entity")
                .getString("id")
                .filter(id -> !entityExists(id))
                .isPresent();
    }

    private static boolean entityExists(String id) {
        Identifier location = Identifier.tryParse(id);
        return location != null
                && BuiltInRegistries.ENTITY_TYPE.getOptional(location).isPresent();
    }

    private static final class Loaded implements LoadedPlayer {
        private final ServerPlayer player;
        private final CompoundTag tag;
        private final List<ItemStack> inventory;
        private final List<ItemStack> enderChest;
        private final Map<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);

        Loaded(ServerPlayer player, CompoundTag tag) {
            this.player = player;
            this.tag = tag;
            this.inventory = stacks(player.getInventory(), Inventory.INVENTORY_SIZE);
            this.enderChest = stacks(
                    player.getEnderChestInventory(),
                    player.getEnderChestInventory().getContainerSize());
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                equipment.put(slot, player.getItemBySlot(slot));
            }
        }

        private static List<ItemStack> stacks(Container container, int size) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                stacks.add(container.getItem(i));
            }
            return stacks;
        }

        @Override
        public boolean inWorld() {
            return player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
        }

        @Override
        public NbtCompound data() {
            return GameNbt.toCore(tag);
        }

        @Override
        public int dataVersion() {
            return SharedConstants.getCurrentVersion().dataVersion().version();
        }

        @Override
        public Stack stack(Unit unit) {
            DataResult<ItemStack> decoded = ItemStack.CODEC.parse(
                    player.registryAccess().createSerializationContext(NbtOps.INSTANCE),
                    GameNbt.toGame((NbtCompound) unit.payload()));
            ItemStack loaded = loaded(unit);
            if (loaded == null || decoded.error().isEmpty()) {
                return Stack.KEPT;
            }
            String problem = decoded.error().get().message();
            if (loaded.isEmpty()) {
                return Stack.dropped(problem);
            }
            ItemStack part = decoded.resultOrPartial().orElse(ItemStack.EMPTY);
            return ItemStack.isSameItem(loaded, part) ? Stack.keptInPart(problem, encoded(loaded)) : Stack.KEPT;
        }

        /** Empty when the game cannot save this stack either; its unknown item ids are looked for instead. */
        private Optional<NbtCompound> encoded(ItemStack stack) {
            return ItemStack.CODEC
                    .encodeStart(player.registryAccess().createSerializationContext(NbtOps.INSTANCE), stack)
                    .result()
                    .map(tag -> GameNbt.toCore((CompoundTag) tag));
        }

        @Override
        public boolean itemExists(String id) {
            Identifier location = Identifier.tryParse(id);
            return location != null
                    && BuiltInRegistries.ITEM.getOptional(location).isPresent();
        }

        @Override
        public Optional<String> effectProblem(NbtCompound effect) {
            DataResult<MobEffectInstance> decoded = MobEffectInstance.CODEC.parse(
                    player.registryAccess().createSerializationContext(NbtOps.INSTANCE), GameNbt.toGame(effect));
            return decoded.resultOrPartial().isPresent()
                    ? Optional.empty()
                    : decoded.error().map(DataResult.Error::message);
        }

        @Override
        public boolean entityTypeExists(String id) {
            return entityExists(id);
        }

        @Override
        public Optional<Throwable> attachmentFailure(String key) {
            return Optional.ofNullable(DecodeProblems.attachments(player).get(key));
        }

        @Override
        public NbtCompound saved() {
            TagValueOutput output =
                    TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.saveWithoutId(output);
            return GameNbt.toCore(output.buildResult());
        }

        @Override
        public boolean stillInSlot(Unit unit) {
            if (unit.section() == Section.EQUIPMENT) {
                return slot(unit).map(player::getItemBySlot).orElse(null) == loaded(unit);
            }
            return container(unit).getItem(index(unit)) == loaded(unit);
        }

        @Override
        public void clearSlot(Unit unit) {
            if (unit.section() == Section.EQUIPMENT) {
                player.setItemSlot(slot(unit).orElseThrow(), ItemStack.EMPTY);
            } else {
                container(unit).setItem(index(unit), ItemStack.EMPTY);
            }
        }

        /** Null when this version loads no such slot, so nothing in it can be called dropped. */
        private @Nullable ItemStack loaded(Unit unit) {
            return switch (unit.section()) {
                case EQUIPMENT -> slot(unit).map(equipment::get).orElse(null);
                case ENDER_CHEST -> enderChest.get(index(unit));
                default -> index(unit) < inventory.size() ? inventory.get(index(unit)) : null;
            };
        }

        private Container container(Unit unit) {
            return unit.section() == Section.ENDER_CHEST ? player.getEnderChestInventory() : player.getInventory();
        }

        private static Optional<EquipmentSlot> slot(Unit unit) {
            String name = unit.slot().orElseThrow();
            return Arrays.stream(EquipmentSlot.values())
                    .filter(slot -> slot.getSerializedName().equals(name))
                    .findFirst();
        }

        private static int index(Unit unit) {
            return Integer.parseInt(unit.slot().orElseThrow());
        }
    }
}
