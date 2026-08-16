package cmpc.contraption.compat.mixin;

import cmpc.contraption.compat.tracker.ContraptionDepotTracker;
import com.kreidev.cmpackagecouriers.CourierTarget;
import com.kreidev.cmpackagecouriers.plane.CardboardPlaneManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Lets cardboard planes launch toward depots that live on Create contraptions
 * or physicalized (Sable) vehicles.
 *
 * The courier mod's launch check ({@code CardboardPlaneManager.addPlane})
 * only accepts a BLOCK target when the world block at the destination is a
 * real depot ({@code CourierDestination}). Depots mounted on a contraption or
 * inside a Sable sublevel fail that test, so the launch is rejected with
 * "no valid target". Targets registered by {@link ContraptionDepotTracker}
 * are reported here as entity-style targets for the launch check only; the
 * plane still flies to the tracked position and delivery goes through the
 * tracker's depot index.
 */
@Mixin(value = CardboardPlaneManager.class, remap = false)
public abstract class CardboardPlaneManagerMixin {

    @Redirect(
        method = "addPlane(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/phys/Vec3;FFLnet/minecraft/world/item/ItemStack;Z)Z",
        at = @At(value = "INVOKE",
                 target = "Lcom/kreidev/cmpackagecouriers/CourierTarget;getType()Lcom/kreidev/cmpackagecouriers/CourierTarget$Type;")
    )
    private static CourierTarget.Type cmpcct$launchAsEntityType(CourierTarget target) {
        // Instance check: only convert targets this mod registered for a moving
        // structure. A vanilla world depot that merely shares the same address
        // is left to the courier mod's normal logic.
        if (target.getType() == CourierTarget.Type.BLOCK
            && ContraptionDepotTracker.isTrackedTarget(target)) {
            return CourierTarget.Type.ENTITY;
        }
        return target.getType();
    }
}
