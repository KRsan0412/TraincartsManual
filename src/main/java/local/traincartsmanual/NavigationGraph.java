package local.traincartsmanual;

import local.traincartsmanual.StationCatalog.Line;
import local.traincartsmanual.StationCatalog.Position;
import local.traincartsmanual.StationCatalog.Station;
import local.traincartsmanual.StationCatalog.Tips;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

final class NavigationGraph {
    private static final double MAX_WALK_TRANSFER = 50.0;
    private final List<Line> lines;
    private final Map<UUID, Stop> stops = new HashMap<>();
    private final Map<UUID, List<Edge>> edges = new HashMap<>();
    private final Map<String, Stop> destinations = new HashMap<>();
    private final Map<String, List<Stop>> locationsByWorld = new HashMap<>();

    NavigationGraph(List<Line> lines) {
        this.lines = lines;
        List<Stop> all = new ArrayList<>();
        for (Line line : lines) {
            Stop previous = null;
            for (int order = 0; order < line.stations().size(); order++) {
                Stop stop = new Stop(line, line.stations().get(order), order);
                all.add(stop);
                stops.put(stop.key(), stop);
                edges.put(stop.key(), new ArrayList<>());
                if (!stop.station().code().isEmpty()) {
                    destinations.put(stop.station().code(), stop);
                    destinations.put(stop.station().code() + "_u", stop);
                    destinations.put(stop.station().code() + "_d", stop);
                }
                Position at = stop.station().position();
                if (at != null) {
                    locationsByWorld.computeIfAbsent(at.world(), key -> new ArrayList<>()).add(stop);
                }
                if (previous != null) {
                    double distance = distance(stop, previous);
                    link(stop, previous, Double.isFinite(distance) ? Math.max(1.0, distance) : 100.0);
                }
                previous = stop;
            }
        }
        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                Stop a = all.get(i);
                Stop b = all.get(j);
                if (a.line().key().equals(b.line().key())) {
                    continue;
                }
                double distance = distance(a, b);
                if (sameStation(a, b)) {
                    link(a, b, Math.max(1.0, Double.isFinite(distance) ? distance : 0.0));
                } else if (distance <= MAX_WALK_TRANSFER) {
                    link(a, b, distance + 10.0);
                }
            }
        }
    }

    List<Line> lines() {
        return lines;
    }

    Stop stop(UUID key) {
        return stops.get(key);
    }

    Stop destination(String code) {
        return code == null ? null : destinations.get(code);
    }

    List<Stop> locations(String world) {
        return locationsByWorld.getOrDefault(world, List.of());
    }

    List<Stop> transfers(Stop stop) {
        return edges.get(stop.key()).stream().map(edge -> stops.get(edge.to()))
                .filter(next -> !next.line().key().equals(stop.line().key())).toList();
    }

    Trip find(UUID from, UUID to) {
        if (!stops.containsKey(from) || !stops.containsKey(to) || from.equals(to)) {
            return null;
        }
        Map<UUID, Double> best = new HashMap<>();
        Map<UUID, UUID> previous = new HashMap<>();
        PriorityQueue<Entry> queue = new PriorityQueue<>(Comparator.comparingDouble(Entry::cost));
        best.put(from, 0.0);
        queue.add(new Entry(from, 0.0));
        while (!queue.isEmpty()) {
            Entry current = queue.remove();
            if (current.cost() > best.get(current.stop())) {
                continue;
            }
            if (current.stop().equals(to)) {
                break;
            }
            for (Edge edge : edges.get(current.stop())) {
                double cost = current.cost() + edge.distance();
                if (cost < best.getOrDefault(edge.to(), Double.POSITIVE_INFINITY)) {
                    best.put(edge.to(), cost);
                    previous.put(edge.to(), current.stop());
                    queue.add(new Entry(edge.to(), cost));
                }
            }
        }
        if (!previous.containsKey(to)) {
            return null;
        }
        List<Stop> path = new ArrayList<>();
        for (UUID key = to; key != null; key = previous.get(key)) {
            path.add(stops.get(key));
        }
        Collections.reverse(path);
        List<Leg> legs = new ArrayList<>();
        int first = 0;
        while (first + 1 < path.size()) {
            Stop start = path.get(first);
            Stop next = path.get(first + 1);
            if (!start.line().key().equals(next.line().key())) {
                legs.add(new Leg(start, next, null, "", ""));
                first++;
                continue;
            }
            int last = first + 1;
            while (last + 1 < path.size() && start.line().key().equals(path.get(last + 1).line().key())) {
                last++;
            }
            Stop end = path.get(last);
            Direction direction = start.order() < end.order() ? Direction.DOWN : Direction.UP;
            Tips tips = last + 1 == path.size() ? end.station().alight()
                    : end.station().transfers().getOrDefault(path.get(last + 1).line().key(), Tips.EMPTY);
            legs.add(new Leg(start, end, direction, next.station().name(), direction.hint(tips)));
            first = last;
        }
        return new Trip(List.copyOf(legs), best.get(to));
    }

    private void link(Stop a, Stop b, double distance) {
        edges.get(a.key()).add(new Edge(b.key(), distance));
        edges.get(b.key()).add(new Edge(a.key(), distance));
    }

    private static double distance(Stop a, Stop b) {
        Position pos = a.station().position();
        return pos == null ? Double.POSITIVE_INFINITY : pos.distance(b.station().position());
    }

    static boolean sameStation(Stop a, Stop b) {
        Position first = a.station().position();
        Position second = b.station().position();
        return a.station().name().equalsIgnoreCase(b.station().name())
                && (first == null || second == null || first.world().equals(second.world()));
    }

    enum Direction {
        UP("상행"), DOWN("하행");

        final String label;

        Direction(String label) {
            this.label = label;
        }

        String hint(Tips tips) {
            return this == UP ? tips.up() : tips.down();
        }
    }

    record Stop(Line line, Station station, int order) {
        UUID key() {
            return station.key();
        }
    }

    record Leg(Stop from, Stop to, Direction direction, String toward, String hint) {
        boolean transfer() {
            return direction == null;
        }
    }

    record Trip(List<Leg> legs, double distance) {}
    private record Edge(UUID to, double distance) {}
    private record Entry(UUID stop, double cost) {}
}
