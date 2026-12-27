package local.traincartsmanual;

import com.bergerkiller.bukkit.tc.attachments.control.CartAttachmentSeat;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.List;

final class CabSeats {
    private static final String CAB_NAME = "tcm_driver";
    private static final double ROW_TOLERANCE = 0.25;
    private static final double MINIMUM_AXIS = 1.0e-8;

    private CabSeats() {}

    static boolean canDriveFrom(Player player, MinecartMember<?> cart, MinecartGroup train) {
        boolean head = cart == train.head();
        boolean tail = cart == train.tail();
        if (!head && !tail) {
            return false;
        }

        var attachments = cart.getAttachments();
        CartAttachmentSeat occupied = attachments.findSeatOfExistingPassenger(player);
        if (occupied == null) {
            return false;
        }
        List<CartAttachmentSeat> seats = attachments.getNameLookup().allOfType(CartAttachmentSeat.class);
        if (!seats.contains(occupied)) {
            return false;
        }
        List<CartAttachmentSeat> marked = attachments.getNameLookup().getOfType(CAB_NAME, CartAttachmentSeat.class);
        if (!marked.isEmpty()) {
            return marked.contains(occupied);
        }
        if (seats.size() == 1) {
            return true;
        }

        Vector axis = cart.getOrientationForward();
        if (axis.lengthSquared() <= MINIMUM_AXIS || !Double.isFinite(axis.lengthSquared())) {
            return false;
        }
        axis.normalize();
        Vector center = cart.getEntity().getLocation().toVector();
        if (!head || !tail) {
            MinecartMember<?> neighbor = head ? train.head(1) : train.tail(1);
            Vector away = center.clone().subtract(neighbor.getEntity().getLocation().toVector());
            if (Math.abs(axis.dot(away)) <= MINIMUM_AXIS) {
                return false;
            }
            if (axis.dot(away) < 0) {
                axis.multiply(-1);
            }
        }

        // Each real cart may render an entire passenger compartment. Compare the seat attachments,
        // using the cart orientation and its adjacent cart to find the outside end even after reversing.
        double occupiedOffset = longitudinalOffset(occupied, center, axis);
        double outermost = occupiedOffset;
        double innermost = occupiedOffset;
        for (CartAttachmentSeat seat : seats) {
            double offset = longitudinalOffset(seat, center, axis);
            outermost = Math.max(outermost, offset);
            innermost = Math.min(innermost, offset);
        }
        if (!Double.isFinite(outermost) || !Double.isFinite(innermost) || outermost - innermost <= ROW_TOLERANCE) {
            return false;
        }
        return outermost - occupiedOffset <= ROW_TOLERANCE
                || (head && tail && occupiedOffset - innermost <= ROW_TOLERANCE);
    }

    private static double longitudinalOffset(CartAttachmentSeat seat, Vector center, Vector axis) {
        return seat.getTransform().toVector().subtract(center).dot(axis);
    }
}
