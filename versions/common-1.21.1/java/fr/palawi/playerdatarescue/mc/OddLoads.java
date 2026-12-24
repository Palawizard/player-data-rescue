package fr.palawi.playerdatarescue.mc;

import com.mojang.serialization.DataResult;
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
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Looks at each player the game loads for signs that it dropped something (ADR-PDR-015). */
public final class OddLoads {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);
    private static int problemsBefore;

    private OddLoads() {}

    /** The game is about to load a player; every player is loaded on the server thread. */
    public static void beforeLoad() {
        problemsBefore = DecodeProblems.count();
    }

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
        return DecodeProblems.count() != problemsBefore
                || tag.getList("active_effects", Tag.TAG_COMPOUND).size()
                        > player.getActiveEffects().size()
                || unknownVehicle(tag)
                || DropService.anyOfMissingMod(
                        tag.getAllKeys(),
                        container -> tag.getCompound(container).getAllKeys());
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
            this.tag = tag;
            this.inventory = stacks(player.getInventory());
            this.enderChest = stacks(player.getEnderChestInventory());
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
            DataResult<ItemStack> decoded = ItemStack.CODEC.parse(
                    player.registryAccess().createSerializationContext(NbtOps.INSTANCE),
                    GameNbt.toGame((NbtCompound) unit.payload()));
            if (decoded.error().isEmpty()) {
                return Stack.KEPT;
            }
            String problem = decoded.error().get().message();
            ItemStack loaded = loaded(unit);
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
            ResourceLocation location = ResourceLocation.tryParse(id);
            return location != null
                    && BuiltInRegistries.ITEM.getOptional(location).isPresent();
        }

        @Override
        public Optional<String> effectProblem(NbtCompound effect) {
            DataResult<MobEffectInstance> decoded =
                    MobEffectInstance.CODEC.parse(NbtOps.INSTANCE, GameNbt.toGame(effect));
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

        /** The index in the container: armor is saved from 100 and the offhand as 150. */
        private static int index(Unit unit) {
            int slot = Integer.parseInt(unit.slot().orElseThrow());
            if (slot == 150) {
                return 40;
            }
            return slot >= 100 ? slot - 100 + 36 : slot;
        }
    }
}
