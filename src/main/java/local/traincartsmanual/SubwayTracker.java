package local.traincartsmanual;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import local.traincartsmanual.NavigationGraph.Direction;
import local.traincartsmanual.NavigationGraph.Stop;
import local.traincartsmanual.StationCatalog.Position;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SubwayTracker {
    private static final long DEPARTURE_WINDOW = 15_000;
    private final Map<MinecartGroup, Visit> visits = new IdentityHashMap<>();
    private final JavaPlugin plugin;

    SubwayTracker(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void update(NavigationGraph graph, long now) {
        visits.entrySet().removeIf(entry -> entry.getKey().isUnloaded() || entry.getKey().isEmpty()
                || graph.stop(entry.getValue().stop()) == null || now - entry.getValue().seenAt() > DEPARTURE_WINDOW);
        if (graph.lines().isEmpty()) {
            return;
        }
        for (MinecartGroup group : MinecartGroup.getGroups()) {
            if (!group.isUnloaded() && !group.isEmpty()) {
                scan(graph, group, now);
            }
        }
    }

    Visit visit(MinecartGroup group) {
        return visits.get(group);
    }

    List<Visit> visitsAt(UUID station) {
        return visits.values().stream().filter(visit -> visit.stop().equals(station))
                .sorted((a, b) -> a.train().compareToIgnoreCase(b.train())).toList();
    }

    static Stop destination(NavigationGraph graph, MinecartGroup group) {
        var properties = group.getProperties();
        Stop active = graph.destination(properties.getDestination());
        if (active != null) {
            return active;
        }
        for (String code : properties.getDestinationRoute()) {
            Stop stop = graph.destination(code);
            if (stop != null) {
                return stop;
            }
        }
        return null;
    }

    private void scan(NavigationGraph graph, MinecartGroup group, long now) {
        Visit last = visits.get(group);
        Stop destination = destination(graph, group);
        Stop previous = last == null ? null : graph.stop(last.stop());
        Stop preferred = destination == null ? previous : destination;
        Position head = Position.at(group.head().getEntity().getLocation());
        Stop stop = closest(graph, head, preferred);
        if (stop == null) {
            if (last != null && last.present()) {
                visits.put(group, new Visit(last.stop(), last.train(), last.direction(), last.destination(), false,
                        now, 0, false));
            }
            return;
        }

        var properties = group.getProperties();
        String activeDestination = properties.getDestination();
        Direction direction = direction(stop, previous, last, graph.destination(activeDestination), activeDestination);
        boolean entered = last == null || !last.present() || !last.stop().equals(stop.key());
        boolean stationary = group.head().getRealSpeed() < 0.015;
        long stationarySince = 0;
        if (stationary) {
            stationarySince = entered || last.stationarySince() == 0 ? now : last.stationarySince();
        }
        boolean closingAnnounced = !entered && last.closingAnnounced();
        if (entered) {
            announceArrival(graph, group, stop, direction);
        }
        if (stationarySince != 0 && !closingAnnounced && now - stationarySince >= 5_000) {
            platformSound(stop, "door-closing-sound");
            closingAnnounced = true;
        }
        visits.put(group, new Visit(stop.key(), properties.getTrainName(), direction,
                activeDestination == null ? "" : activeDestination, true, now, stationarySince, closingAnnounced));
    }

    private Stop closest(NavigationGraph graph, Position head, Stop preferred) {
        double radius = radius("station-radius", 40);
        double vertical = radius("vertical-radius", 12);
        double closest = Double.POSITIVE_INFINITY;
        Stop found = null;
        for (Stop candidate : graph.locations(head.world())) {
            if (preferred != null && !candidate.line().key().equals(preferred.line().key())) {
                continue;
            }
            Position pos = candidate.station().position();
            if (Math.abs(head.y() - pos.y()) > vertical || Math.hypot(head.x() - pos.x(), head.z() - pos.z()) > radius) {
                continue;
            }
            double distance = head.distance(pos);
            if (distance < closest) {
                found = candidate;
                closest = distance;
            }
        }
        return found;
    }

    private static Direction direction(Stop stop, Stop previous, Visit last, Stop destination, String code) {
        if (destination != null && destination.line().key().equals(stop.line().key())) {
            if (code.endsWith("_u")) {
                return Direction.UP;
            }
            if (code.endsWith("_d")) {
                return Direction.DOWN;
            }
            if (destination.order() != stop.order()) {
                return destination.order() > stop.order() ? Direction.DOWN : Direction.UP;
            }
        }
        if (previous != null && previous.line().key().equals(stop.line().key()) && previous.order() != stop.order()) {
            return stop.order() > previous.order() ? Direction.DOWN : Direction.UP;
        }
        return last == null ? null : last.direction();
    }

    private void announceArrival(NavigationGraph graph, MinecartGroup group, Stop stop, Direction direction) {
        if (direction != null) {
            platformSound(stop, direction == Direction.UP ? "up-arrival-sound" : "down-arrival-sound");
        }
        if (!plugin.getConfig().getBoolean("navigation.announce-arrivals", true)) {
            return;
        }
        List<String> connections = graph.transfers(stop).stream().map(other -> other.line().name()).distinct().toList();
        String text = "이번 역은 " + stop.station().name() + "입니다.";
        if (!connections.isEmpty()) {
            text += " 환승 · " + String.join(", ", connections);
        }
        String transferSound = sound("transfer-sound");
        for (var cart : group) {
            for (Entity entity : cart.getEntity().getEntity().getPassengers()) {
                if (entity instanceof Player passenger) {
                    passenger.sendMessage(Component.text(text, NamedTextColor.AQUA));
                    if (!connections.isEmpty() && !transferSound.isEmpty()) {
                        passenger.playSound(passenger.getLocation(), transferSound, SoundCategory.VOICE, 0.5f, 1f);
                    }
                }
            }
        }
    }

    private void platformSound(Stop stop, String setting) {
        String sound = sound(setting);
        Position at = stop.station().position();
        if (sound.isEmpty() || at == null) {
            return;
        }
        var world = plugin.getServer().getWorld(at.world());
        if (world == null) {
            return;
        }
        double radius = radius("station-radius", 40);
        for (Player player : world.getPlayers()) {
            var location = player.getLocation();
            if (Position.at(location).distance(at) <= radius) {
                player.playSound(location, sound, SoundCategory.VOICE, 0.4f, 1f);
            }
        }
    }

    private String sound(String key) {
        return plugin.getConfig().getString("navigation." + key, "").strip();
    }

    private double radius(String key, double fallback) {
        double value = plugin.getConfig().getDouble("navigation." + key, fallback);
        return Double.isFinite(value) && value > 0 ? value : fallback;
    }

    record Visit(UUID stop, String train, Direction direction, String destination, boolean present, long seenAt,
                 long stationarySince, boolean closingAnnounced) {}
}
