package cmpc.contraption.compat.tracker;

import net.minecraft.core.BlockPos;

import java.util.UUID;

/**
 * Points at one depot (???) currently mounted on a moving structure.
 *
 * Two kinds of structures are supported:
 * <ul>
 *   <li>{@link Kind#CONTRAPTION}: a Create contraption entity (contraptions from
 *       bearings, pistons, trains, and most Aeronautics rigs). The depot lives in
 *       {@code Contraption.getBlocks()} / {@code MountedStorageManager}.</li>
 *   <li>{@link Kind#SUBLEVEL}: a Simulated (Sable) physicalized vehicle. The
 *       depot is a real {@code DepotBlockEntity} inside the sublevel's world.</li>
 * </ul>
 *
 * @param entityId    the contraption entity id ({@link net.minecraft.world.entity.Entity#getId()})
 *                    for {@link Kind#CONTRAPTION}, else 0
 * @param subLevelId  the Sable sublevel UUID for {@link Kind#SUBLEVEL}, else null
 * @param localPos    the depot position inside the contraption's local grid, or in
 *                    the sublevel's local coordinates
 */
public record DepotHandle(Kind kind, int entityId, UUID subLevelId, BlockPos localPos) {

    public enum Kind {
        CONTRAPTION, SUBLEVEL
    }

    public static DepotHandle contraption(int entityId, BlockPos localPos) {
        return new DepotHandle(Kind.CONTRAPTION, entityId, null, localPos);
    }

    public static DepotHandle sublevel(UUID subLevelId, BlockPos localPos) {
        return new DepotHandle(Kind.SUBLEVEL, 0, subLevelId, localPos);
    }
}
