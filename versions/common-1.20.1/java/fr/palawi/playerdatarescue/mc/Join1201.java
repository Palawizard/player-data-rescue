package fr.palawi.playerdatarescue.mc;

import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Dynamic;
import fr.palawi.playerdatarescue.core.ModInfo;
import fr.palawi.playerdatarescue.core.data.CoreValues;
import fr.palawi.playerdatarescue.core.incident.Incident;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.recurring.RecurringIssues;
import fr.palawi.playerdatarescue.core.rescue.RescueTarget;
import fr.palawi.playerdatarescue.mixin.PlayerListAccess;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A join on 1.20.1, from {@code ServerLoginPacketListenerImpl#handleAcceptedLogin}. */
public final class Join1201 implements GameJoin {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    private final MinecraftServer server;
    private final Connection connection;
    private final GameProfile profile;

    public Join1201(MinecraftServer server, Connection connection, GameProfile profile) {
        this.server = server;
        this.connection = connection;
        this.profile = profile;
    }

    @Override
    public Object server() {
        return server;
    }

    @Override
    public UUID id() {
        return profile.getId();
    }

    @Override
    public String name() {
        return profile.getName();
    }

    @Override
    public Path worldDirectory() {
        return server.getWorldPath(LevelResource.ROOT);
    }

    @Override
    public String minecraftVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    @Override
    public DataSource source() {
        CompoundTag host = server.getWorldData().getLoadedPlayerTag();
        if (server.isSingleplayerOwner(profile) && host != null) {
            return new HostData(server.getWorldPath(LevelResource.LEVEL_DATA_FILE), host);
        }
        return new DataSource.PlayerFile(
                server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id() + ".dat"));
    }

    @Override
    public RescueTarget attempts(DataSource source) {
        return new AttemptTarget(server, connection, profile, source);
    }

    @Override
    public CoreValues.Spawn spawn() {
        BlockPos pos = server.overworld().getSharedSpawnPos();
        return new CoreValues.Spawn(
                pos.getX() + 0.5,
                pos.getY(),
                pos.getZ() + 0.5,
                "minecraft:overworld",
                server.levelKeys().stream()
                        .map(key -> key.location().toString())
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Override
    public void discardHalfPlaced() {
        ServerPlayer half = server.getPlayerList().getPlayer(id());
        if (half != null) {
            discard(server.getPlayerList(), half);
        }
        HeldPackets.drop(connection);
    }

    /** Removes a half-placed player as the game does when a player leaves, without saving it. */
    static void discard(PlayerList players, ServerPlayer player) {
        RescueService.markFailed(player);
        if (players.getPlayers().contains(player)) {
            players.remove(player);
        }
    }

    @Override
    public boolean placed() {
        return server.getPlayerList().getPlayer(id()) != null;
    }

    @Override
    public void save() {
        ServerPlayer player = server.getPlayerList().getPlayer(id());
        if (player != null) {
            ((PlayerListAccess) server.getPlayerList()).playerdatarescue$save(player);
        }
    }

    @Override
    public void tellPlayer(Incident incident) {
        ServerPlayer player = server.getPlayerList().getPlayer(id());
        if (player != null) {
            player.sendSystemMessage(Notices.forPlayer(incident));
        }
    }

    @Override
    public void tellRestored(int entries) {
        ServerPlayer player = server.getPlayerList().getPlayer(id());
        if (player != null) {
            player.sendSystemMessage(Notices.restored(entries));
        }
    }

    @Override
    public DropAtFeet dropAtFeet(NbtCompound stack, Optional<Integer> dataVersion) {
        ServerPlayer player = server.getPlayerList().getPlayer(id());
        if (player == null) {
            return DropAtFeet.UNREAD;
        }
        ItemStack item;
        try {
            int current = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
            Tag tag = server.getFixerUpper()
                    .update(
                            References.ITEM_STACK,
                            new Dynamic<>(NbtOps.INSTANCE, (Tag) GameNbt.toGame(stack)),
                            dataVersion.orElse(current),
                            current)
                    .getValue();
            item = ItemStack.of((CompoundTag) tag);
        } catch (RuntimeException e) {
            LOGGER.error("[{}] the game failed to read a restored stack", ModInfo.MOD_ID, e);
            return DropAtFeet.UNREAD;
        }
        if (item.isEmpty()) {
            return DropAtFeet.UNREAD;
        }
        ItemEntity entity = new ItemEntity(player.level(), player.getX(), player.getY(), player.getZ(), item);
        entity.setNoPickUpDelay();
        return player.level().addFreshEntity(entity) ? DropAtFeet.DROPPED : DropAtFeet.REFUSED;
    }

    @Override
    public void tellOperators(Incident incident, String folder, int permissionLevel) {
        for (ServerPlayer operator : server.getPlayerList().getPlayers()) {
            if (!operator.getUUID().equals(id())
                    && server.getProfilePermissions(operator.getGameProfile()) >= permissionLevel) {
                operator.sendSystemMessage(Notices.forOperators(incident, folder));
            }
        }
    }

    @Override
    public int tellOperatorsRecurring(RecurringIssues.Issue issue, String file, int permissionLevel) {
        int told = 0;
        for (ServerPlayer operator : server.getPlayerList().getPlayers()) {
            if (!operator.getUUID().equals(id())
                    && server.getProfilePermissions(operator.getGameProfile()) >= permissionLevel) {
                operator.sendSystemMessage(Notices.recurring(issue, file));
                told++;
            }
        }
        return told;
    }
}
