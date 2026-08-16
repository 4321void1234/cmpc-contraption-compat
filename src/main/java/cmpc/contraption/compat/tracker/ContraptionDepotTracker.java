package cmpc.contraption.compat.tracker;

import cmpc.contraption.compat.mixin.CourierTargetAccessor;
import com.kreidev.cmpackagecouriers.CourierTarget;
import com.kreidev.cmpackagecouriers.Utils;
import com.kreidev.cmpackagecouriers.plane.CardboardPlane;
import com.simibubi.create.api.contraption.storage.item.MountedItemStorage;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.logistics.depot.DepotBlock;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.logistics.depot.storage.DepotMountedStorage;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side tracker that keeps the courier mod's delivery targets alive and
 * up to date for depots mounted on moving structures.
 *
 * Two structure types are handled:
 * <ul>
 *   <li>Create contraption entities (bearings / pistons / trains, and most
 *       Aeronautics rigs): the sign + depot live in
 *       {@code Contraption.getBlocks()} + {@code MountedStorageManager}.</li>
 *   <li>Simulated (Sable) physicalized vehicles: the sign + depot are world
 *       blocks inside a {@link SubLevel}, and the sublevel is a physics body
 *       that can fly far away from the original build spot.</li>
 * </ul>
 *
 * The vanilla courier mod only registers a {@link CourierTarget} while its
 * address sign is still a ticking block in the main world. Once a structure is
 * physicalized the sign stops ticking, the target expires after 20 ticks and
 * the plane cannot find a valid target ("no valid target"), or it flies to the
 * stale build position and drops the package on the ground.
 *
 * This tracker re-registers targets every 5 ticks at each depot's current world
 * position (mapped through the contraption transform or the sublevel pose) and
 * keeps an address index used by the delivery mixin, which inserts the package
 * into the depot wherever the vehicle currently is.
 *
 * Note: deliberately avoids Catnip ({@code net.createmod.catnip}) classes.
 * Sable access is guarded at runtime so the mod still works in installs that
 * do not ship Simulated/Sable.
 */
public final class ContraptionDepotTracker {

    private static final Logger LOGGER = LoggerFactory.getLogger("CMPCCompat");

    /** Contraption entity ids currently loaded, per dimension. */
    private static final Map<ResourceKey<Level>, Set<Integer>> TRACKED_CONTRAPTIONS = new HashMap<>();

    /** address -> (contraption entity id | sublevel uuid, depot local position), per dimension. */
    private static final Map<ResourceKey<Level>, Map<String, DepotHandle>> TRACKED_DEPOTS = new HashMap<>();

    /**
     * address -> the live CourierTarget bound to the contraption entity, per
     * dimension. The same instance is re-registered into the courier mod's
     * {@code activeTargets} every scan so that:
     * - the mod's own launch lookup (getActiveTarget) can find the address, and
     * - the courier mod refreshes its position every server tick (entity target),
     *   so planes chase the moving vehicle instead of a stale world position.
     */
    private static final Map<ResourceKey<Level>, Map<String, CourierTarget>> TRACKED_TARGETS = new HashMap<>();

    /**
     * address -> the cached BLOCK CourierTarget for a depot that lives inside
     * a Sable sublevel (physicalized vehicle). The same instance is reused so
     * in-flight planes keep chasing it; its position is refreshed every server
     * tick from the sublevel pose, and it is re-registered into the courier
     * mod's activeTargets every scan so it never expires.
     */
    private static final Map<ResourceKey<Level>, Map<String, SubLevelTarget>> SUBLEVEL_TARGETS = new HashMap<>();

    /** depot discovery keys already logged (dim|address|kind|id|localPos). */
    private static final Set<String> LOGGED_DEPOTS = new HashSet<>();

    /** A depot inside a Sable sublevel plus the live target that points at it. */
    private static final class SubLevelTarget {
        final CourierTarget target;
        final UUID subLevelId;
        final BlockPos localPos;

        SubLevelTarget(CourierTarget target, UUID subLevelId, BlockPos localPos) {
            this.target = target;
            this.subLevelId = subLevelId;
            this.localPos = localPos;
        }

        void updateWorldPos(Pose3dc pose) {
            try {
                ((CourierTargetAccessor) target).setPos(pose.transformPosition(Vec3.atCenterOf(localPos)));
            } catch (ClassCastException e) {
                // Accessor mixin did not apply (e.g. CMPC version changed): keep the last known
                // position instead of crashing. The tracker degrades gracefully.
                LOGGER.warn("CourierTargetAccessor unavailable, position refresh skipped (CMPC version mismatch?)");
            }
        }
    }

    private static int scanCounter = 0;

    /** True once we know Sable is present and callable. */
    private static boolean sableChecked = false;
    private static boolean sableAvailable = false;

    private ContraptionDepotTracker() {
    }

    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (!(event.getEntity() instanceof AbstractContraptionEntity)) {
            return;
        }
        int id = event.getEntity().getId();
        trackedSet(event.getEntity().level().dimension()).add(id);
        LOGGER.info("contraption joined: class={} id={} dim={}", event.getEntity().getClass().getSimpleName(), id, event.getEntity().level().dimension().location());
    }

    public static void onEntityLeave(EntityLeaveLevelEvent event) {
        ResourceKey<Level> dim = event.getLevel().dimension();
        Set<Integer> set = TRACKED_CONTRAPTIONS.get(dim);
        if (set != null) {
            set.remove(event.getEntity().getId());
        }
    }

    public static void onServerStopping(ServerStoppingEvent event) {
        TRACKED_CONTRAPTIONS.clear();
        TRACKED_DEPOTS.clear();
        TRACKED_TARGETS.clear();
        SUBLEVEL_TARGETS.clear();
        LOGGED_DEPOTS.clear();
    }

    /** Called on every server tick (registered from the mod constructor). */
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server == null) {
            return;
        }
        // Keep in-flight planes pointed at the vehicle: refresh the position of
        // every sublevel depot target every tick.
        refreshSubLevelTargetPositions(server);
        if (++scanCounter % 5 != 0) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            Set<Integer> tracked = TRACKED_CONTRAPTIONS.get(level.dimension());
            Map<String, DepotHandle> byAddress = new HashMap<>();
            if (tracked != null && !tracked.isEmpty()) {
                for (Integer entityId : new HashSet<>(tracked)) {
                    Entity entity = level.getEntity(entityId);
                    if (entity == null) {
                        tracked.remove(entityId); // left the level without an event, or id reuse
                        continue;
                    }
                    if (!(entity instanceof AbstractContraptionEntity contraptionEntity)) {
                        continue;
                    }
                    scanContraption(level, contraptionEntity, byAddress);
                }
            }
            scanSubLevels(level, byAddress);
            if (!byAddress.isEmpty()) {
                TRACKED_DEPOTS.put(level.dimension(), byAddress);
                LOGGER.debug("index updated dim={} addresses={}", level.dimension().location(), byAddress.keySet());
            } else {
                TRACKED_DEPOTS.remove(level.dimension());
            }
            // Drop cached targets whose address is no longer present on any
            // tracked structure in this dimension (vehicle disassembled/unloaded).
            TRACKED_TARGETS.computeIfAbsent(level.dimension(), k -> new HashMap<>())
                .keySet().retainAll(byAddress.keySet());
            SUBLEVEL_TARGETS.computeIfAbsent(level.dimension(), k -> new HashMap<>())
                .keySet().retainAll(byAddress.keySet());
        }
    }

    private static Set<Integer> trackedSet(ResourceKey<Level> dim) {
        return TRACKED_CONTRAPTIONS.computeIfAbsent(dim, k -> new HashSet<>());
    }

    private static void scanContraption(ServerLevel level, AbstractContraptionEntity contraptionEntity,
                                        Map<String, DepotHandle> byAddress) {
        Contraption contraption = contraptionEntity.getContraption();
        if (contraption == null) {
            return;
        }
        Map<BlockPos, StructureBlockInfo> blocks = contraption.getBlocks();
        int depotPairs = 0;
        int signsWithoutDepot = 0;
        int signsBlankAddress = 0;
        for (Map.Entry<BlockPos, StructureBlockInfo> entry : blocks.entrySet()) {
            BlockState signState = entry.getValue().state();
            if (!(signState.getBlock() instanceof WallSignBlock)) {
                continue;
            }
            // Same rule as the courier mod's SignBlockEntityMixin: the depot is
            // the block directly in front of the wall sign.
            Direction facing = signState.getValue(WallSignBlock.FACING);
            BlockPos depotLocalPos = entry.getKey().relative(facing.getOpposite());
            StructureBlockInfo depotInfo = blocks.get(depotLocalPos);
            if (depotInfo == null || !(depotInfo.state().getBlock() instanceof DepotBlock)) {
                signsWithoutDepot++;
                continue;
            }
            String address = readSignAddress(level, entry.getValue());
            if (address == null || address.isBlank()) {
                signsBlankAddress++;
                continue;
            }
            depotPairs++;
            String depotKey = level.dimension().location() + "|" + address + "|c" + contraptionEntity.getId() + "|" + depotLocalPos;
            if (LOGGED_DEPOTS.add(depotKey)) {
                LOGGER.info("found depot pair: entity={} signLocal={} depotLocal={} address='{}'", contraptionEntity.getId(), entry.getKey(), depotLocalPos, address);
            }
            // Keep the courier mod's active target alive. The target is an
            // ENTITY target bound to the contraption entity: the mod's launch
            // check (addPlane) skips the "world block must be a destination"
            // test for entity targets (that test fails for physicalized vehicles,
            // because the depot lives inside the contraption, not in the world),
            // and the position follows the moving vehicle every server tick.
            CourierTarget.addOrUpdateTarget(trackedTarget(level.dimension(), address, contraptionEntity));

            // Remember the exact depot inside the contraption for delivery.
            byAddress.put(address, DepotHandle.contraption(entityIdOf(contraptionEntity), depotLocalPos.immutable()));
        }
        if (depotPairs > 0 || signsWithoutDepot > 0 || signsBlankAddress > 0) {
            LOGGER.debug("scan done: entity={} depotPairs={} signsWithoutDepot={} signsBlankAddress={}", contraptionEntity.getId(), depotPairs, signsWithoutDepot, signsBlankAddress);
        }
    }

    /** Scans Sable sublevels (Simulated physicalized vehicles) for sign+depot pairs. */
    private static void scanSubLevels(ServerLevel parent, Map<String, DepotHandle> byAddress) {
        if (!sableAvailable()) {
            return;
        }
        try {
            SubLevelContainer container = SubLevelContainer.getContainer(parent);
            if (container == null) {
                return;
            }
            for (SubLevel subLevel : container.getAllSubLevels()) {
                if (subLevel == null || subLevel.isRemoved()) {
                    continue;
                }
                Level sl = subLevel.getLevel();
                if (sl == null) {
                    continue;
                }
                int found = 0;
                int chunksScanned = 0;
                try {
                    Pose3dc pose = subLevel.logicalPose();
                    UUID subLevelId = subLevel.getUniqueId();
                    String subName = subLevel.getName();
                    // Walk the loaded chunks' block entities instead of iterating
                    // every block position in the bounding box, so physicalized
                    // vehicles with large / far-spread plots are handled too.
                    for (PlotChunkHolder holder : subLevel.getPlot().getLoadedChunks()) {
                        LevelChunk chunk = holder.getChunk();
                        if (chunk == null) {
                            continue;
                        }
                        chunksScanned++;
                        for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                            BlockPos signPos = entry.getKey();
                            BlockEntity be = entry.getValue();
                            if (!(be instanceof SignBlockEntity sign)) {
                                continue;
                            }
                            String address = Utils.getSignAddress(sign);
                            if (address == null || address.isBlank()) {
                                continue;
                            }
                            BlockState state = sl.getBlockState(signPos);
                            if (!(state.getBlock() instanceof WallSignBlock)) {
                                continue;
                            }
                            // Same rule as the courier mod's SignBlockEntityMixin: the
                            // depot is the block directly in front of the wall sign.
                            Direction facing = state.getValue(WallSignBlock.FACING);
                            BlockPos depotPos = signPos.relative(facing.getOpposite());
                            if (!(sl.getBlockState(depotPos).getBlock() instanceof DepotBlock)) {
                                continue;
                            }
                            found++;
                            SubLevelTarget cached = subLevelTarget(parent, address, subLevelId, depotPos);
                            // Refresh the cached target now and on every server tick.
                            cached.updateWorldPos(pose);
                            CourierTarget.addOrUpdateTarget(cached.target);
                            byAddress.put(address, DepotHandle.sublevel(subLevelId, depotPos.immutable()));
                            String subDepotKey = parent.dimension().location() + "|" + address + "|s" + subLevelId + "|" + depotPos;
                            if (LOGGED_DEPOTS.add(subDepotKey)) {
                                LOGGER.info("found sublevel depot: sub={} signLocal={} depotLocal={} worldPos={} address='{}'",
                                        subName, signPos, depotPos, BlockPos.containing(cached.target.getPos()), address);
                            }
                        }
                    }
                    if (found > 0 || chunksScanned > 0) {
                        LOGGER.debug("sublevel {} scan done: chunks={} pairs={}", subName, chunksScanned, found);
                    }
                } catch (Exception e) {
                    LOGGER.warn("sublevel scan failed for {}: {}", subLevel.getName(), e.toString());
                }
            }
        } catch (NoClassDefFoundError | Exception e) {
            // Sable present but API differs, or sable went away mid-scan; stop trying.
            sableAvailable = false;
            LOGGER.warn("Sable scan disabled: {}", e.toString());
        }
    }

    /**
     * Returns the cached BLOCK target for (address, sublevel depot), creating
     * a new one when the depot moved to a different sublevel or position. The
     * instance is reused so in-flight planes keep chasing it; every server tick
     * its position is refreshed from the sublevel pose.
     */
    private static SubLevelTarget subLevelTarget(ServerLevel parent, String address, UUID subLevelId, BlockPos localPos) {
        Map<String, SubLevelTarget> byAddress = SUBLEVEL_TARGETS.computeIfAbsent(parent.dimension(), k -> new HashMap<>());
        SubLevelTarget cached = byAddress.get(address);
        if (cached == null || !cached.subLevelId.equals(subLevelId) || !cached.localPos.equals(localPos)) {
            cached = new SubLevelTarget(new CourierTarget(address, parent, localPos), subLevelId, localPos.immutable());
            byAddress.put(address, cached);
        }
        return cached;
    }

    /** Refreshes the world position of every cached sublevel depot target. */
    private static void refreshSubLevelTargetPositions(MinecraftServer server) {
        if (!sableAvailable()) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            Map<String, SubLevelTarget> byAddress = SUBLEVEL_TARGETS.get(level.dimension());
            if (byAddress == null || byAddress.isEmpty()) {
                continue;
            }
            SubLevelContainer container;
            try {
                container = SubLevelContainer.getContainer(level);
            } catch (NoClassDefFoundError | Exception e) {
                sableAvailable = false;
                return;
            }
            if (container == null) {
                continue;
            }
            for (SubLevelTarget cached : byAddress.values()) {
                SubLevel subLevel = null;
                for (SubLevel candidate : container.getAllSubLevels()) {
                    if (candidate != null && !candidate.isRemoved() && candidate.getUniqueId().equals(cached.subLevelId)) {
                        subLevel = candidate;
                        break;
                    }
                }
                if (subLevel == null || subLevel.getLevel() == null) {
                    continue;
                }
                try {
                    cached.updateWorldPos(subLevel.logicalPose());
                } catch (Exception ignored) {
                    // pose transform can throw transiently while the body is mid-split
                }
            }
        }
    }

    /**
     * True when the address currently maps to a depot tracked by this mod
     * (mounted on a contraption or inside a Sable sublevel). Used by the launch
     * mixin to let cardboard planes take off toward such depots.
     */
    public static boolean isTrackedDepot(ResourceKey<Level> dim, String address) {
        Map<String, DepotHandle> byAddress = TRACKED_DEPOTS.get(dim);
        return byAddress != null && byAddress.containsKey(address);
    }

    /**
     * True when the given target instance is one registered by this mod for a
     * contraption (ENTITY) or a Sable sublevel depot (BLOCK). Instance-based:
     * a vanilla world depot that merely shares the same address is NOT tracked.
     */
    public static boolean isTrackedTarget(CourierTarget target) {
        if (target == null) {
            return false;
        }
        ResourceKey<Level> dim = target.getDim();
        Map<String, CourierTarget> byAddr = TRACKED_TARGETS.get(dim);
        if (byAddr != null) {
            for (CourierTarget candidate : byAddr.values()) {
                if (candidate == target) {
                    return true;
                }
            }
        }
        Map<String, SubLevelTarget> bySub = SUBLEVEL_TARGETS.get(dim);
        if (bySub != null) {
            for (SubLevelTarget cached : bySub.values()) {
                if (cached.target == target) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean sableAvailable() {
        if (!sableChecked) {
            sableChecked = true;
            try {
                Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
                sableAvailable = true;
                LOGGER.info("Sable detected, sublevel scanning enabled");
            } catch (Throwable t) {
                sableAvailable = false;
                LOGGER.info("Sable not present, sublevel scanning disabled");
            }
        }
        return sableAvailable;
    }

    private static int entityIdOf(AbstractContraptionEntity entity) {
        return entity.getId();
    }

    /**
     * Returns the cached live target for (dim, address), creating a new one
     * bound to the given contraption entity when the entity changed (e.g. after
     * the vehicle was rebuilt or the server restarted). Reusing the instance is
     * important: planes in flight hold a reference to it, and the courier mod
     * only refreshes instances that are present in its activeTargets map.
     */
    private static CourierTarget trackedTarget(ResourceKey<Level> dim, String address, AbstractContraptionEntity entity) {
        Map<String, CourierTarget> byAddress = TRACKED_TARGETS.computeIfAbsent(dim, k -> new HashMap<>());
        CourierTarget target = byAddress.get(address);
        if (target == null || target.getEntity() != entity) {
            target = new CourierTarget(address, entity);
            byAddress.put(address, target);
        }
        return target;
    }


    private static String readSignAddress(Level level, StructureBlockInfo signInfo) {
        CompoundTag nbt = signInfo.nbt();
        if (nbt == null) {
            return "";
        }
        BlockEntity blockEntity = BlockEntity.loadStatic(signInfo.pos(), signInfo.state(), nbt, level.registryAccess());
        if (blockEntity instanceof SignBlockEntity sign) {
            // Reuses the courier mod's own address parsing (both sign sides).
            return Utils.getSignAddress(sign);
        }
        return "";
    }

    /**
     * Delivery path used by the mixin: resolves the depot through the address
     * index. Works even if the vehicle moved away from the plane's recorded
     * position, or after a server restart (the tracker rebuilds the index as
     * soon as the vehicle's chunks are loaded).
     */
    public static boolean deliverToTrackedDepot(ServerLevel level, String address, CardboardPlane plane) {
        Map<String, DepotHandle> byAddress = TRACKED_DEPOTS.get(level.dimension());
        if (byAddress == null) {
            LOGGER.info("deliverTracked: no index for dim {}", level.dimension().location());
            return false;
        }
        if (address == null) {
            return false;
        }
        DepotHandle handle = byAddress.get(address);
        if (handle == null) {
            LOGGER.info("deliverTracked: address '{}' not in index (keys={})", address, byAddress.keySet());
            return false;
        }
        switch (handle.kind()) {
            case CONTRAPTION -> {
                Entity entity = level.getEntity(handle.entityId());
                if (!(entity instanceof AbstractContraptionEntity contraptionEntity)) {
                    return false;
                }
                Contraption contraption = contraptionEntity.getContraption();
                if (contraption == null) {
                    return false;
                }
                LOGGER.info("deliverTracked: contraption entity={} local={}", handle.entityId(), handle.localPos());
                boolean ok = insertIntoContraptionDepot(contraption, handle.localPos(), plane);
                LOGGER.info("deliverTracked: result={}", ok);
                return ok;
            }
            case SUBLEVEL -> {
                return deliverToSubLevelDepot(level, handle, plane);
            }
        }
        return false;
    }

    private static boolean deliverToSubLevelDepot(ServerLevel parent, DepotHandle handle, CardboardPlane plane) {
        if (!sableAvailable()) {
            return false;
        }
        try {
            SubLevelContainer container = SubLevelContainer.getContainer(parent);
            if (container == null) {
                return false;
            }
            SubLevel subLevel = container.getSubLevel(handle.subLevelId());
            if (subLevel == null || subLevel.isRemoved()) {
                LOGGER.info("deliverTracked: sublevel {} not found/removed", handle.subLevelId());
                return false;
            }
            Level sl = subLevel.getLevel();
            if (sl == null) {
                return false;
            }
            BlockEntity be = sl.getBlockEntity(handle.localPos());
            if (!(be instanceof DepotBlockEntity depot)) {
                LOGGER.info("deliverTracked: no DepotBlockEntity at {} in sublevel {}", handle.localPos(), subLevel.getName());
                return false;
            }
            if (!depot.getHeldItem().isEmpty()) {
                LOGGER.info("deliverTracked: sublevel depot occupied");
                return false;
            }
            depot.setHeldItem(plane.getPackage());
            depot.notifyUpdate();
            LOGGER.info("deliverTracked: package placed on sublevel depot at {}", handle.localPos());
            return true;
        } catch (NoClassDefFoundError | Exception e) {
            sableAvailable = false;
            LOGGER.warn("Sable delivery failed, disabled: {}", e.toString());
            return false;
        }
    }

    /**
     * Fallback delivery path: scans contraption entities near the plane's
     * destination position (used when the address index has no entry yet, e.g.
     * the vehicle only just loaded).
     */
    public static boolean deliverToDepotNear(ServerLevel level, Vec3 destPos, CardboardPlane plane) {
        AABB box = AABB.ofSize(destPos, 9.0, 9.0, 9.0);
        for (Entity entity : level.getEntities((Entity) null, box, e -> e instanceof AbstractContraptionEntity)) {
            AbstractContraptionEntity contraptionEntity = (AbstractContraptionEntity) entity;
            Contraption contraption = contraptionEntity.getContraption();
            if (contraption == null) {
                continue;
            }
            BlockPos localPos = BlockPos.containing(
                contraptionEntity.toLocalVector(Vec3.atCenterOf(BlockPos.containing(destPos)), 0f));
            if (insertIntoContraptionDepot(contraption, localPos, plane)) {
                LOGGER.info("deliverNear: success via entity={} local={}", contraptionEntity.getId(), localPos);
                return true;
            }
        }
        return false;
    }

    private static boolean insertIntoContraptionDepot(Contraption contraption, BlockPos localPos, CardboardPlane plane) {
        StructureBlockInfo info = contraption.getBlocks().get(localPos);
        if (info == null) {
            LOGGER.info("insertIntoDepot: no block at local {}", localPos);
            return false;
        }
        if (!(info.state().getBlock() instanceof DepotBlock)) {
            LOGGER.info("insertIntoDepot: block at local {} is {} not DepotBlock", localPos, info.state().getBlock());
            return false;
        }
        MountedItemStorage storage = contraption.getStorage().getAllItemStorages().get(localPos);
        if (!(storage instanceof DepotMountedStorage depotStorage)) {
            LOGGER.info("insertIntoDepot: no DepotMountedStorage at {} (storage={})", localPos,
                storage == null ? "null" : storage.getClass().getSimpleName());
            return false;
        }
        if (!depotStorage.getItem().isEmpty()) {
            LOGGER.info("insertIntoDepot: depot occupied");
            return false; // depot already occupied; leave the vanilla fallback behaviour
        }
        // Same write path Create uses when a player places an item on a mounted depot.
        depotStorage.setItem(plane.getPackage());
        LOGGER.info("insertIntoDepot: package placed on depot at {}", localPos);
        return true;
    }
}
