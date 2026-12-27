package local.traincartsmanual;

import com.bergerkiller.bukkit.common.utils.StringUtil;
import com.bergerkiller.bukkit.tc.actions.Action;
import com.bergerkiller.bukkit.tc.actions.GroupActionWaitStationRouting;
import com.bergerkiller.bukkit.tc.actions.TrackedSignActionSetOutput;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.components.ActionTrackerGroup;
import com.bergerkiller.bukkit.tc.controller.components.SignTracker.ActiveSign;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.signactions.SignAction;
import com.bergerkiller.bukkit.tc.signactions.SignActionLauncher;
import com.bergerkiller.bukkit.tc.signactions.SignActionStation;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ManualSignControl {
    private ManualSignControl() {}

    static boolean controlsLocalMotion(SignActionEvent event) {
        if (event.isRCSign()) {
            return false;
        }
        SignAction action = event.getTrackedSign().getAction();
        return action instanceof SignActionStation || action instanceof SignActionLauncher;
    }

    static void releaseStation(MinecartGroup group) {
        ActionTrackerGroup tracker = group.getActions();
        Action action = tracker.getCurrentAction();
        if (action == null || (action.getTags().isEmpty() && !(action instanceof GroupActionWaitStationRouting))) {
            return;
        }

        // TrainCarts tags a station's wait, output and launch actions with its sign block.
        Map<String, TrackedSign> stationSigns = new HashMap<>();
        for (ActiveSign activeSign : group.getSignTracker().getActiveTrackedSigns()) {
            if (activeSign.getAction() instanceof SignActionStation) {
                addStation(stationSigns, activeSign.getSign());
            }
        }
        for (Action scheduled : tracker.getScheduledActions()) {
            if (scheduled instanceof GroupActionWaitStationRouting routing) {
                addStation(stationSigns, routing.getStation().getSignInfo().getTrackedSign());
            } else if (scheduled instanceof TrackedSignActionSetOutput output
                    && output.getSign().getAction() instanceof SignActionStation) {
                addStation(stationSigns, output.getSign());
            }
        }

        Set<TrackedSign> released = new HashSet<>();
        while ((action = tracker.getCurrentAction()) != null) {
            TrackedSign station = stationFor(action, stationSigns);
            if (station == null) {
                break;
            }
            tracker.removeAction();
            released.add(station);
        }
        for (TrackedSign sign : released) {
            if (!sign.isRemoved()) {
                sign.setOutput(false);
            }
        }
    }

    static void resumeStations(MinecartGroup group) {
        // An occupied sign will not send another GROUP_ENTER on its own.
        for (ActiveSign activeSign : List.copyOf(group.getSignTracker().getActiveTrackedSigns())) {
            if (activeSign.getAction() instanceof SignActionStation) {
                activeSign.executeEventForGroup(SignActionType.GROUP_ENTER, group);
            }
        }
    }

    private static void addStation(Map<String, TrackedSign> stationSigns, TrackedSign sign) {
        if (sign.signBlock != null) {
            stationSigns.put(StringUtil.blockToString(sign.signBlock), sign);
        }
    }

    private static TrackedSign stationFor(Action action, Map<String, TrackedSign> knownStations) {
        if (action instanceof GroupActionWaitStationRouting routing) {
            return routing.getStation().getSignInfo().getTrackedSign();
        }
        for (String tag : action.getTags()) {
            TrackedSign sign = knownStations.get(tag);
            if (sign != null) {
                return sign;
            }
        }
        return null;
    }
}
