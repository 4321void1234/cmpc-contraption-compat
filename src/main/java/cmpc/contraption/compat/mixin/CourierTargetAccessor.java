package cmpc.contraption.compat.mixin;

import com.kreidev.cmpackagecouriers.CourierTarget;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Lets {@code ContraptionDepotTracker} refresh the position of a cached BLOCK
 * {@link CourierTarget} every server tick, so cardboard planes chase a
 * physicalized (Sable) vehicle instead of a stale world position.
 */
@Mixin(value = CourierTarget.class, remap = false)
public interface CourierTargetAccessor {

    @Accessor("pos")
    void setPos(Vec3 pos);
}
