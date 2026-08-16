package cmpc.contraption.compat.mixin;

import cmpc.contraption.compat.tracker.ContraptionDepotTracker;
import com.kreidev.cmpackagecouriers.CourierDestination;
import com.kreidev.cmpackagecouriers.CourierTarget;
import com.kreidev.cmpackagecouriers.plane.CardboardPlane;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts {@code CardboardPlane.onReachedTarget(server)} so that delivery
 * to a depot mounted on a Create contraption works.
 *
 * The vanilla logic only looks up the destination through world blocks
 * ({@code level.getBlockState(pos)} / {@code level.getBlockEntity(pos)}),
 * which fails for contraptions because the depot has been moved out of the
 * world into {@code Contraption.getBlocks()} + {@code MountedStorageManager}
 * (or a Sable sublevel).
 *
 * The tracker registers live ENTITY targets for these depots, so planes reach
 * the moving vehicle; this mixin then inserts the package into the mounted
 * depot and cancels the vanilla handler, preventing the fallback that would
 * otherwise drop the package as a {@code PackageEntity} next to a stale
 * location. Player deliveries are left untouched.
 */
@Mixin(value = CardboardPlane.class, remap = false)
public abstract class CardboardPlaneMixin {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("CMPCCompat");

    @Inject(method = "onReachedTarget", at = @At("HEAD"), cancellable = true)
    private void cmpcct$deliverToContraptionDepot(MinecraftServer server, CallbackInfo ci) {
        CardboardPlane plane = (CardboardPlane) (Object) this;
        CourierTarget target = plane.target;
        if (target == null) {
            return;
        }
        // Never hijack real player deliveries.
        if (target.getEntity() instanceof Player) {
            return;
        }
        LOGGER.info("plane reached: type={} address='{}' pos={} dim={}",
            target.getType(), target.getAddress(), target.getPos(), target.getDim().location());
        ServerLevel level = server.getLevel(target.getDim());
        if (level == null) {
            return;
        }
        boolean handled;
        if (target.getType() == CourierTarget.Type.BLOCK) {
            // A real world depot at the destination is handled by the vanilla code.
            BlockPos pos = BlockPos.containing(target.getPos());
            if (level.getBlockState(pos).getBlock() instanceof CourierDestination) {
                LOGGER.info("plane reached a world depot at {} (vanilla delivery)", pos);
                return;
            }
            // 1) Authoritative: address index built by ContraptionDepotTracker.
            // 2) Fallback: positional scan around the destination.
            handled = ContraptionDepotTracker.deliverToTrackedDepot(level, target.getAddress(), plane)
                || ContraptionDepotTracker.deliverToDepotNear(level, target.getPos(), plane);
        } else {
            // ENTITY target: our contraption vehicle targets (or curios pets).
            handled = ContraptionDepotTracker.deliverToTrackedDepot(level, target.getAddress(), plane)
                || ContraptionDepotTracker.deliverToDepotNear(level, target.getPos(), plane);
        }
        if (handled) {
            LOGGER.info("plane: delivered to contraption depot (address='{}')", target.getAddress());
            ci.cancel();
        } else {
            LOGGER.info("plane: no contraption delivery, vanilla fallback will run (type={} address='{}')",
                target.getType(), target.getAddress());
        }
    }
}
