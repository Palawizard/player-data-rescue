package fr.palawi.playerdatarescue.mc;

import fr.palawi.playerdatarescue.core.ModInfo;
import fr.palawi.playerdatarescue.core.data.Section;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Looks at each player the game loads for signs that it dropped something (ADR-PDR-015). */
public final class OddLoads {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    private OddLoads() {}

    /** @param data the tag the game read, before its data fixes; the host's is already fixed */
    public static void afterLoad(ServerPlayer player, Optional<CompoundTag> data) {
        UUID id = player.getUUID();
        long start = Timing.start();
        try {
            if (RescueService.active()) {
                DropService.loaded(id, data.filter(tag -> odd(player, tag)).map(tag -> new Loaded(player, tag)));
            }
        } catch (RuntimeException | LinkageError e) {
            DropService.unchecked(id);
            LOGGER.error(
                    "[{}] could not check what the game loaded for {} ({}); anything it dropped is lost at the next"
                            + " save, as without this mod",
                    ModInfo.MOD_ID,
                    player.getGameProfile().getName(),
                    id,
                    e);
        } finally {
            Timing.stop(id, start);
        }
    }

    private static boolean odd(ServerPlayer player, CompoundTag tag) {
        return emptySlot(tag.getList("Inventory", Tag.TAG_COMPOUND), player.getInventory())
                || emptySlot(tag.getList("EnderItems", Tag.TAG_COMPOUND), player.getEnderChestInventory())
                || tag.getList("ActiveEffects", Tag.TAG_COMPOUND).size()
                        > player.getActiveEffects().size()
                || unknownVehicle(tag)
                || DropService.anyOfMissingMod(
                        tag.getAllKeys(),
                        container -> tag.getCompound(container).getAllKeys());
    }

    /** The data fills a slot that is empty: the game says nothing when it drops a stack on 1.20.1. */
    private static boolean emptySlot(ListTag stacks, Container container) {
        for (int i = 0; i < stacks.size(); i++) {
            int index = index(stacks.getCompound(i).getByte("Slot") & 0xff);
            if (index < container.getContainerSize() && container.getItem(index).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** The index in the container: armor is saved from 100 and the offhand as 150. */
    private static int index(int slot) {
        if (slot == 150) {
            return 40;
        }
        return slot >= 100 ? slot - 100 + 36 : slot;
    }

    private static boolean unknownVehicle(CompoundTag tag) {
        CompoundTag entity = tag.getCompound("RootVehicle").getCompound("Entity");
        return entity.contains("id", Tag.TAG_STRING) && !entityExists(entity.getString("id"));
    }

    private static boolean entityExists(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        return location != null
                && BuiltInRegistries.ENTITY_TYPE.getOptional(location).isPresent();
    }

    private static final class Loaded implements LoadedPlayer {
        private final ServerPlayer player;
        private final CompoundTag tag;
        private final List<ItemStack> inventory;
        private final List<ItemStack> enderChest;

        Loaded(ServerPlayer player, CompoundTag tag) {
            this.player = player;
            this.tag = fixed(player, tag);
            this.inventory = stacks(player.getInventory());
            this.enderChest = stacks(player.getEnderChestInventory());
        }

        /** The same fixes as {@code PlayerDataStorage#load}, which applies the fixed tag but returns the read one. */
        private static CompoundTag fixed(ServerPlayer player, CompoundTag tag) {
            if (tag == player.server.getWorldData().getLoadedPlayerTag()) {
                return tag;
            }
            return DataFixTypes.PLAYER.updateToCurrentVersion(
                    player.server.getFixerUpper(), tag, NbtUtils.getDataVersion(tag, -1));
        }

        private static List<ItemStack> stacks(Container container) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int i = 0; i < container.getContainerSize(); i++) {
                stacks.add(container.getItem(i));
            }
            return stacks;
        }

        @Override
        public boolean inWorld() {
            return player.server.getPlayerList().getPlayer(player.getUUID()) == player;
        }

        @Override
        public NbtCompound data() {
            return GameNbt.toCore(tag);
        }

        @Override
        public int dataVersion() {
            return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
        }

        @Override
        public Stack stack(Unit unit) {
            // An "equipment" compound is none of this version's own: its slots have names.
            if (unit.section() == Section.EQUIPMENT) {
                return Stack.KEPT;
            }
            // The game keeps the tag of a stack as it is, so a container never loses an item here.
            boolean read =
                    !ItemStack.of(GameNbt.toGame((NbtCompound) unit.payload())).isEmpty();
            return read || !loaded(unit).isEmpty() ? Stack.KEPT : Stack.dropped("the game reads this stack as empty");
        }

        @Override
        public boolean itemExists(String id) {
            ResourceLocation location = ResourceLocation.tryParse(id);
            return location != null
                    && BuiltInRegistries.ITEM.getOptional(location).isPresent();
        }

        @Override
        public Optional<String> effectProblem(NbtCompound effect) {
            return MobEffectInstance.load(GameNbt.toGame(effect)) == null
                    ? Optional.of("the game knows no such effect")
                    : Optional.empty();
        }

        @Override
        public boolean entityTypeExists(String id) {
            return entityExists(id);
        }

        @Override
        public Optional<Throwable> attachmentFailure(String key) {
            return Optional.empty();
        }

        @Override
        public NbtCompound saved() {
            return GameNbt.toCore(player.saveWithoutId(new CompoundTag()));
        }

        @Override
        public boolean stillInSlot(Unit unit) {
            return container(unit).getItem(index(unit)) == loaded(unit);
        }

        @Override
        public void clearSlot(Unit unit) {
            container(unit).setItem(index(unit), ItemStack.EMPTY);
        }

        private ItemStack loaded(Unit unit) {
            return (unit.section() == Section.ENDER_CHEST ? enderChest : inventory).get(index(unit));
        }

        private Container container(Unit unit) {
            return unit.section() == Section.ENDER_CHEST ? player.getEnderChestInventory() : player.getInventory();
        }

        private static int index(Unit unit) {
            return OddLoads.index(Integer.parseInt(unit.slot().orElseThrow()));
        }
    }
}
