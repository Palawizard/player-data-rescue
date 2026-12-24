package fr.palawi.playerdatarescue.testmod;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs right after the game wrote a player file. The game writes real data first (an item, an
 * effect, a vehicle given through commands), then this only renames ids to a mod that is not
 * installed, which is what removing that mod does to a save.
 */
public final class SaveMutator {
    private static final Logger LOGGER = LoggerFactory.getLogger("pdrtest");

    private SaveMutator() {}

    public static void afterSave(String playerName, File playerDir, String uuid) {
        File file = new File(playerDir, uuid + ".dat");
        try {
            boolean rename = TestModes.has(playerName, TestModes.RENAME_ITEM)
                    || TestModes.has(playerName, TestModes.RENAME_EFFECT)
                    || TestModes.has(playerName, TestModes.RENAME_VEHICLE)
                    || TestModes.has(playerName, TestModes.RENAME_NESTED_ITEM)
                    || TestModes.has(playerName, TestModes.REMOVED_KEY);
            if (rename) {
                Path path = file.toPath();
                CompoundTag root = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
                if (TestModes.has(playerName, TestModes.RENAME_ITEM)) {
                    renameItem(playerName, root);
                }
                if (TestModes.has(playerName, TestModes.RENAME_EFFECT)) {
                    renameEffects(playerName, root);
                }
                if (TestModes.has(playerName, TestModes.RENAME_VEHICLE)) {
                    renameVehicle(playerName, root);
                }
                if (TestModes.has(playerName, TestModes.RENAME_NESTED_ITEM)) {
                    renameNestedItem(playerName, root);
                }
                if (TestModes.has(playerName, TestModes.REMOVED_KEY)) {
                    addRemovedKey(playerName, root);
                }
                NbtIo.writeCompressed(root, path);
            }
            if (TestModes.has(playerName, TestModes.TRUNCATE) || TestModes.has(playerName, TestModes.TRUNCATE_BOTH)) {
                truncate(playerName, file);
            }
            if (TestModes.has(playerName, TestModes.TRUNCATE_BOTH)) {
                truncate(playerName, new File(playerDir, uuid + ".dat_old"));
            }
        } catch (IOException e) {
            throw new IllegalStateException("pdrtest: cannot change " + file, e);
        }
        if (TestModes.has(playerName, TestModes.REINSTALL_ITEM)) {
            reinstallItem();
        }
    }

    private static void renameItem(String playerName, CompoundTag root) {
        for (String container : new String[] {"Inventory", "EnderItems"}) {
            ListTag stacks = root.getListOrEmpty(container);
            for (int i = 0; i < stacks.size(); i++) {
                CompoundTag entry = stacks.getCompoundOrEmpty(i);
                renameBrick(playerName, entry, container + " slot " + (entry.getByteOr("Slot", (byte) -1) & 0xff));
            }
        }
        CompoundTag equipment = root.getCompoundOrEmpty("equipment");
        for (String slot : equipment.keySet()) {
            renameBrick(playerName, equipment.getCompoundOrEmpty(slot), "equipment slot " + slot);
        }
    }

    private static void renameBrick(String playerName, CompoundTag stack, String where) {
        if (stack.getStringOr("id", "").equals("minecraft:brick")) {
            stack.putString("id", TestModes.REMOVED_ITEM);
            LOGGER.info(
                    "{}renamed the bricks in {} of {} to {}",
                    TestModes.LOG_PREFIX,
                    where,
                    playerName,
                    TestModes.REMOVED_ITEM);
        }
    }

    private static void renameNestedItem(String playerName, CompoundTag root) {
        ListTag inventory = root.getListOrEmpty("Inventory");
        for (int i = 0; i < inventory.size(); i++) {
            CompoundTag entry = inventory.getCompoundOrEmpty(i);
            if (entry.getByteOr("Slot", (byte) -1) == TestModes.INVENTORY_SLOT) {
                CompoundTag item = entry.getCompoundOrEmpty("components")
                        .getListOrEmpty("minecraft:container")
                        .getCompoundOrEmpty(0)
                        .getCompoundOrEmpty("item");
                String before = item.getStringOr("id", "");
                if (before.isEmpty()) {
                    break;
                }
                item.putString("id", TestModes.REMOVED_ITEM);
                LOGGER.info(
                        "{}renamed the first item inside slot 17 of {} from {} to {}",
                        TestModes.LOG_PREFIX,
                        playerName,
                        before,
                        TestModes.REMOVED_ITEM);
                return;
            }
        }
        LOGGER.warn("{}{} has no container with an item in slot 17", TestModes.LOG_PREFIX, playerName);
    }

    private static void addRemovedKey(String playerName, CompoundTag root) {
        CompoundTag holder = root;
        if (!TestModes.modDataKey.isEmpty()) {
            holder = root.getCompoundOrEmpty(TestModes.modDataKey);
            root.put(TestModes.modDataKey, holder);
        } else {
            CompoundTag attachments = root.getCompoundOrEmpty(TestModes.FABRIC_ATTACHMENTS);
            attachments.putInt(TestModes.REMOVED_DATA, 42);
            root.put(TestModes.FABRIC_ATTACHMENTS, attachments);
        }
        holder.putInt(TestModes.REMOVED_DATA, 42);
        LOGGER.info("{}added {} to the data of {}", TestModes.LOG_PREFIX, TestModes.REMOVED_DATA, playerName);
    }

    private static void reinstallItem() {
        Identifier brick = BuiltInRegistries.ITEM.getKey(Items.BRICK);
        Identifier removed = Identifier.tryParse(TestModes.REMOVED_ITEM);
        ItemReinstaller.alias(
                BuiltInRegistries.ITEM,
                brick,
                removed,
                ResourceKey.create(Registries.ITEM, brick),
                ResourceKey.create(Registries.ITEM, removed));
    }

    private static void renameEffects(String playerName, CompoundTag root) {
        ListTag effects = root.getListOrEmpty("active_effects");
        for (int i = 0; i < effects.size(); i++) {
            effects.getCompoundOrEmpty(i).putString("id", TestModes.REMOVED_EFFECT);
        }
        LOGGER.info(
                "{}renamed {} effect(s) of {} to {}",
                TestModes.LOG_PREFIX,
                effects.size(),
                playerName,
                TestModes.REMOVED_EFFECT);
    }

    private static void renameVehicle(String playerName, CompoundTag root) {
        if (root.getCompound("RootVehicle").isEmpty()) {
            LOGGER.warn("{}{} has no vehicle", TestModes.LOG_PREFIX, playerName);
            return;
        }
        CompoundTag entity = root.getCompoundOrEmpty("RootVehicle").getCompoundOrEmpty("Entity");
        String before = entity.getStringOr("id", "");
        entity.putString("id", TestModes.REMOVED_VEHICLE);
        LOGGER.info(
                "{}renamed the vehicle of {} from {} to {}",
                TestModes.LOG_PREFIX,
                playerName,
                before,
                TestModes.REMOVED_VEHICLE);
    }

    private static void truncate(String playerName, File file) throws IOException {
        try (RandomAccessFile handle = new RandomAccessFile(file, "rw")) {
            long size = handle.length();
            handle.setLength(size / 2);
            LOGGER.info(
                    "{}truncated {} of {} from {} to {} bytes",
                    TestModes.LOG_PREFIX,
                    file.getName(),
                    playerName,
                    size,
                    size / 2);
        }
    }
}
