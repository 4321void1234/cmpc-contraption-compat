package cmpc.contraption.compat;

import cmpc.contraption.compat.tracker.ContraptionDepotTracker;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Compatibility mod: Create More: Package Couriers x Create contraptions
 * (incl. Simulated / Create Aeronautics physicalized vehicles).
 *
 * Fixes: cardboard planes ("paper planes") are unable to deliver packages to
 * depots (置物台) mounted on contraptions, because the courier mod treats the
 * depot as a static world block while contraptions move it into
 * {@code Contraption.getBlocks()} / {@code MountedStorageManager}.
 */
@Mod(CmpcContraptionCompat.MOD_ID)
public final class CmpcContraptionCompat {

    public static final String MOD_ID = "cmpc_contraption_compat";

    public CmpcContraptionCompat(IEventBus modEventBus, net.neoforged.fml.ModContainer container) {
        // All logic is server-side; register on the game (server) event bus.
        NeoForge.EVENT_BUS.addListener(ContraptionDepotTracker::onServerTick);
        NeoForge.EVENT_BUS.addListener(ContraptionDepotTracker::onEntityJoin);
        NeoForge.EVENT_BUS.addListener(ContraptionDepotTracker::onEntityLeave);
        NeoForge.EVENT_BUS.addListener(ContraptionDepotTracker::onServerStopping);
    }
}
