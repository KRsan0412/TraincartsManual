package local.traincartsmanual;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

final class StationCatalog {
    private final JavaPlugin plugin;
    private final Path file;
    private List<Line> lines = List.of();
    private Map<String, String> destinationNames = Map.of();
    private boolean readable = true;

    StationCatalog(JavaPlugin plugin) {
        this.plugin = plugin;
        // Older releases shipped a stations.yml snapshot. The native database starts independently.
        file = plugin.getDataFolder().toPath().resolve("navigation.yml");
        if (Files.notExists(file)) {
            return;
        }
        try {
            YamlConfiguration config = new YamlConfiguration();
            config.load(file.toFile());
            List<Line> loaded = maps(config.get("lines")).stream().map(StationCatalog::readLine).toList();
            validate(loaded);
            replaceSnapshot(loaded);
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            readable = false;
            plugin.getLogger().log(Level.SEVERE, "Could not load navigation.yml. Station editing is disabled.", ex);
        }
    }

    List<Line> read() {
        return lines;
    }

    Line line(UUID key) {
        return lines.stream().filter(line -> line.key().equals(key)).findFirst().orElse(null);
    }

    String destinationName(String code) {
        return destinationNames.getOrDefault(code, code);
    }

    void put(Line updated) {
        List<Line> next = new ArrayList<>(lines);
        int index = indexOf(updated.key());
        if (index < 0) {
            next.add(updated);
        } else {
            next.set(index, updated);
        }
        save(next);
    }

    void remove(UUID key) {
        List<Line> next = lines.stream().filter(line -> !line.key().equals(key)).map(line -> {
            List<Station> stations = line.stations().stream().map(station -> {
                if (!station.transfers().containsKey(key)) {
                    return station;
                }
                Map<UUID, Tips> tips = new LinkedHashMap<>(station.transfers());
                tips.remove(key);
                return station.withTransfers(tips);
            }).toList();
            return line.withStations(stations);
        }).toList();
        save(next);
    }

    void move(UUID first, UUID second) {
        int from = indexOf(first);
        int to = indexOf(second);
        if (from < 0 || to < 0 || from == to) {
            return;
        }
        List<Line> next = new ArrayList<>(lines);
        next.add(to, next.remove(from));
        save(next);
    }

    private int indexOf(UUID key) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).key().equals(key)) {
                return i;
            }
        }
        return -1;
    }

    private void save(List<Line> next) {
        if (!readable) {
            throw new IllegalArgumentException("navigation.yml을 불러오지 못했습니다. 서버 로그를 확인하세요.");
        }
        validate(next);
        YamlConfiguration config = new YamlConfiguration();
        config.set("lines", next.stream().map(StationCatalog::writeLine).toList());
        try {
            Files.createDirectories(file.getParent());
            Path pending = Files.createTempFile(file.getParent(), "navigation-", ".tmp");
            try {
                config.save(pending.toFile());
                try {
                    Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "Could not save navigation.yml", ex);
            throw new IllegalArgumentException("네비게이션 데이터를 저장하지 못했습니다. 서버 로그를 확인하세요.");
        }
        replaceSnapshot(next);
    }

    private void replaceSnapshot(List<Line> next) {
        Map<String, String> names = new HashMap<>();
        for (Line line : next) {
            for (Station station : line.stations()) {
                if (!station.code().isEmpty()) {
                    names.put(station.code(), station.name());
                    names.put(station.code() + "_u", station.name() + " [상행]");
                    names.put(station.code() + "_d", station.name() + " [하행]");
                }
            }
        }
        destinationNames = Map.copyOf(names);
        lines = List.copyOf(next);
    }

    static boolean validName(String value) {
        return !value.isBlank() && value.length() <= 64 && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static void validate(List<Line> data) {
        Set<String> ids = new HashSet<>();
        Set<String> codes = new HashSet<>();
        Set<UUID> keys = new HashSet<>();
        for (Line line : data) {
            if (!line.id().matches("[A-Za-z0-9_-]{1,32}") || !validName(line.name())) {
                throw new IllegalArgumentException("노선 코드는 영문, 숫자, 밑줄, 하이픈으로 1~32자, 이름은 1~64자로 입력하세요.");
            }
            if (!keys.add(line.key()) || !ids.add(line.id().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("이미 등록된 노선 코드입니다.");
            }
            if (!line.icon().name().endsWith("_WOOL")) {
                throw new IllegalArgumentException("노선 아이콘은 양털이어야 합니다.");
            }
            if (!line.owner().isEmpty() && (line.owner().length() > 64
                    || line.owner().codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)))) {
                throw new IllegalArgumentException("소유자 이름은 공백 없이 입력하세요.");
            }
            for (Station station : line.stations()) {
                if (!keys.add(station.key()) || !validName(station.name())) {
                    throw new IllegalArgumentException("역 이름은 1~64자로 입력하세요.");
                }
                String code = station.code();
                if (!code.isEmpty() && (!code.matches("[\\p{L}0-9_.:-]{1,64}") || code.endsWith("_u") || code.endsWith("_d"))) {
                    throw new IllegalArgumentException("방향 접미사 없이 도착지 기본 코드를 입력하세요.");
                }
                if (!code.isEmpty() && !codes.add(code)) {
                    throw new IllegalArgumentException("이미 등록된 도착지 코드입니다. " + code);
                }
                Position pos = station.position();
                if (pos != null && (pos.world().isBlank() || !Double.isFinite(pos.x())
                        || !Double.isFinite(pos.y()) || !Double.isFinite(pos.z()))) {
                    throw new IllegalArgumentException("역 위치가 올바르지 않습니다.");
                }
            }
        }
    }

    private static Line readLine(Map<?, ?> row) {
        Material icon = Material.matchMaterial(text(row, "icon"));
        return new Line(UUID.fromString(text(row, "key")), text(row, "id"), text(row, "name"),
                icon == null ? Material.WHITE_WOOL : icon, text(row, "owner"),
                maps(row.get("stations")).stream().map(StationCatalog::readStation).toList());
    }

    private static Station readStation(Map<?, ?> row) {
        Position position = null;
        if (row.get("position") instanceof Map<?, ?> pos) {
            position = new Position(text(pos, "world"), number(pos, "x"), number(pos, "y"), number(pos, "z"));
        }
        Map<UUID, Tips> transfers = new LinkedHashMap<>();
        for (Map<?, ?> tip : maps(row.get("transfers"))) {
            transfers.put(UUID.fromString(text(tip, "line")), new Tips(text(tip, "up"), text(tip, "down")));
        }
        return new Station(UUID.fromString(text(row, "key")), text(row, "name"), text(row, "code"), position,
                new Tips(text(row, "alight-up"), text(row, "alight-down")), transfers);
    }

    private static Map<String, Object> writeLine(Line line) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", line.key().toString());
        row.put("id", line.id());
        row.put("name", line.name());
        row.put("icon", line.icon().getKey().toString());
        row.put("owner", line.owner());
        row.put("stations", line.stations().stream().map(StationCatalog::writeStation).toList());
        return row;
    }

    private static Map<String, Object> writeStation(Station station) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", station.key().toString());
        row.put("name", station.name());
        row.put("code", station.code());
        Position pos = station.position();
        if (pos != null) {
            row.put("position", Map.of("world", pos.world(), "x", pos.x(), "y", pos.y(), "z", pos.z()));
        }
        row.put("alight-up", station.alight().up());
        row.put("alight-down", station.alight().down());
        row.put("transfers", station.transfers().entrySet().stream().map(entry ->
                Map.of("line", entry.getKey().toString(), "up", entry.getValue().up(), "down", entry.getValue().down())).toList());
        return row;
    }

    private static List<Map<?, ?>> maps(Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected a list of mappings in navigation.yml");
        }
        List<Map<?, ?>> result = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Expected a mapping in navigation.yml");
            }
            result.add(map);
        }
        return result;
    }

    private static String text(Map<?, ?> map, String key) {
        return Objects.toString(map.get(key), "");
    }

    private static double number(Map<?, ?> map, String key) {
        if (map.get(key) instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException("Invalid coordinate " + key + " in navigation.yml");
    }

    record Position(String world, double x, double y, double z) {
        static Position at(Location location) {
            return new Position(location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
        }

        double distance(Position other) {
            if (other == null || !world.equals(other.world)) {
                return Double.POSITIVE_INFINITY;
            }
            return Math.hypot(Math.hypot(x - other.x, z - other.z), y - other.y);
        }
    }

    record Tips(String up, String down) {
        static final Tips EMPTY = new Tips("", "");
    }

    record Line(UUID key, String id, String name, Material icon, String owner, List<Station> stations) {
        Line {
            stations = List.copyOf(stations);
        }

        Line withStations(List<Station> value) {
            return new Line(key, id, name, icon, owner, value);
        }

        Station station(UUID key) {
            return stations.stream().filter(station -> station.key().equals(key)).findFirst().orElse(null);
        }
    }

    record Station(UUID key, String name, String code, Position position, Tips alight, Map<UUID, Tips> transfers) {
        Station {
            transfers = Map.copyOf(transfers);
        }

        Station withTransfers(Map<UUID, Tips> value) {
            return new Station(key, name, code, position, alight, value);
        }
    }
}
