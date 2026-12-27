package local.traincartsmanual;

import local.traincartsmanual.NavigationUi.Field;
import local.traincartsmanual.NavigationUi.Page;
import local.traincartsmanual.StationCatalog.Line;
import local.traincartsmanual.StationCatalog.Position;
import local.traincartsmanual.StationCatalog.Station;
import local.traincartsmanual.StationCatalog.Tips;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

final class StationManagement {
    private static final Material[] COLORS = {
            Material.WHITE_WOOL, Material.ORANGE_WOOL, Material.MAGENTA_WOOL, Material.LIGHT_BLUE_WOOL,
            Material.YELLOW_WOOL, Material.LIME_WOOL, Material.PINK_WOOL, Material.GRAY_WOOL,
            Material.LIGHT_GRAY_WOOL, Material.CYAN_WOOL, Material.PURPLE_WOOL, Material.BLUE_WOOL,
            Material.BROWN_WOOL, Material.GREEN_WOOL, Material.RED_WOOL, Material.BLACK_WOOL
    };
    private static final String[] COLOR_NAMES = {
            "하얀색", "주황색", "자홍색", "하늘색", "노란색", "연두색", "분홍색", "회색",
            "밝은 회색", "청록색", "보라색", "파란색", "갈색", "초록색", "빨간색", "검은색"
    };
    private final NavigationUi ui;
    private final StationCatalog catalog;
    private final Supplier<NavigationGraph> graph;

    StationManagement(NavigationUi ui, StationCatalog catalog, Supplier<NavigationGraph> graph) {
        this.ui = ui;
        this.catalog = catalog;
        this.graph = graph;
    }

    static boolean canManage(Player player) {
        return player.isOp() || player.hasPermission("navigator.edit")
                || player.hasPermission("traincartsmanual.navigation.edit");
    }

    void open(Player player, Runnable back) {
        if (!canManage(player)) {
            NavigationUi.message(player, "네비 설정을 변경할 권한이 없습니다.", NamedTextColor.RED);
            return;
        }
        lines(player, 0, false, null, back);
    }

    private void lines(Player player, int index, boolean move, UUID selected, Runnable back) {
        requireManage(player);
        List<Line> lines = catalog.read();
        int current = NavigationUi.pageIndex(lines.size(), index);
        Page page = NavigationUi.page(player, move ? "노선 순서 변경" : "노선 관리", lines.size(), current,
                next -> lines(player, next, move, selected, back), back);
        int first = current * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, lines.size()); i++) {
            Line line = lines.get(i);
            page.button(i - first, line.icon(), line.name(), () -> {
                if (!move) {
                    stations(player, line.key(), 0, false, null, () -> lines(player, current, false, null, back));
                } else {
                    requireOp(player);
                    if (selected != null && !selected.equals(line.key())) {
                        catalog.move(selected, line.key());
                        lines(player, current, true, null, back);
                    } else {
                        lines(player, current, true, selected == null ? line.key() : null, back);
                    }
                }
            }, "코드 · " + line.id(), line.key().equals(selected) ? "이동할 위치를 선택하세요."
                    : "소유자 · " + (line.owner().isEmpty() ? "관리자" : line.owner()));
        }
        if (lines.isEmpty()) {
            page.info(22, Material.PAPER, "등록된 노선이 없습니다.");
        }
        if (player.isOp()) {
            page.button(51, Material.WRITABLE_BOOK, move ? "순서 변경 끝내기" : "노선 순서 변경",
                    () -> lines(player, current, !move, null, back));
            page.button(52, Material.EMERALD, "새 노선 추가",
                    () -> editLine(player, null, () -> lines(player, current, false, null, back)));
        }
        page.show();
    }

    private void stations(Player player, UUID lineKey, int index, boolean move, UUID selected, Runnable back) {
        Line line = requireLine(player, lineKey);
        List<Station> stations = line.stations();
        int current = NavigationUi.pageIndex(stations.size(), index);
        Runnable home = () -> stations(player, lineKey, current, false, null, back);
        Page page = NavigationUi.page(player, line.name() + (move ? " 역 순서 변경" : " 역 관리"), stations.size(),
                current, next -> stations(player, lineKey, next, move, selected, back), back);
        int first = current * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, stations.size()); i++) {
            Station station = stations.get(i);
            page.button(i - first, line.icon(), (i + 1) + ". " + station.name(), () -> {
                if (!move) {
                    station(player, lineKey, station.key(), home);
                } else if (selected != null && !selected.equals(station.key())) {
                    moveStation(player, lineKey, selected, station.key());
                    stations(player, lineKey, current, true, null, back);
                } else {
                    stations(player, lineKey, current, true, selected == null ? station.key() : null, back);
                }
            }, station.key().equals(selected) ? "이동할 위치를 선택하세요." :
                    "도착지 코드 · " + (station.code().isEmpty() ? "미설정" : station.code()));
        }
        if (stations.isEmpty()) {
            page.info(22, Material.PAPER, "등록된 역이 없습니다.");
        }
        page.button(47, Material.NAME_TAG, "노선 이름·코드·소유자", () -> editLine(player, lineKey, home));
        page.button(48, line.icon(), "노선 색상", () -> colors(player, lineKey, home));
        page.button(49, Material.REDSTONE_BLOCK, "노선 삭제", () -> ui.confirm(player, line.name(), () -> {
            requireLine(player, lineKey);
            catalog.remove(lineKey);
            back.run();
        }, home));
        page.button(51, Material.WRITABLE_BOOK, move ? "순서 변경 끝내기" : "역 순서 변경",
                () -> stations(player, lineKey, current, !move, null, back));
        page.button(52, Material.EMERALD, "새 역 추가", () -> editStation(player, lineKey, null, home));
        page.show();
    }

    private void station(Player player, UUID lineKey, UUID stationKey, Runnable back) {
        Line line = requireLine(player, lineKey);
        Station station = requireStation(line, stationKey);
        Runnable refresh = () -> station(player, lineKey, stationKey, back);
        Page page = new Page(player, 36, station.name() + " 설정");
        page.button(10, Material.NAME_TAG, "역 이름·도착지 코드", () -> editStation(player, lineKey, stationKey, refresh),
                "도착지 코드 · " + (station.code().isEmpty() ? "미설정" : station.code()));
        page.button(12, Material.COMPASS, "현재 위치를 역 위치로 등록", () -> {
            Line live = requireLine(player, lineKey);
            Station old = requireStation(live, stationKey);
            putStation(live, new Station(old.key(), old.name(), old.code(), Position.at(player.getLocation()),
                    old.alight(), old.transfers()));
            refresh.run();
        }, describe(station.position()));
        page.button(14, Material.MINECART, "빠른 하차 정보", () -> ui.form(player, "빠른 하차 정보",
                "방향별 추천 차량이나 문 위치를 입력하세요.", tipFields(station.alight()), values -> {
                    Line live = requireLine(player, lineKey);
                    Station old = requireStation(live, stationKey);
                    putStation(live, new Station(old.key(), old.name(), old.code(), old.position(),
                            tips(values), old.transfers()));
                    refresh.run();
                }, refresh));
        page.button(16, Material.RAIL, "빠른 환승 정보", () -> transferTips(player, lineKey, stationKey, 0, refresh));
        page.button(21, Material.SHEARS, "역 위치 해제", () -> {
            Line live = requireLine(player, lineKey);
            Station old = requireStation(live, stationKey);
            putStation(live, new Station(old.key(), old.name(), old.code(), null, old.alight(), old.transfers()));
            refresh.run();
        });
        page.button(23, Material.REDSTONE_BLOCK, "역 삭제", () -> ui.confirm(player, station.name(), () -> {
            Line live = requireLine(player, lineKey);
            catalog.put(live.withStations(live.stations().stream().filter(row -> !row.key().equals(stationKey)).toList()));
            back.run();
        }, refresh));
        page.button(35, Material.BARRIER, "뒤로", back);
        page.show();
    }

    private void editLine(Player player, UUID lineKey, Runnable back) {
        Line line = lineKey == null ? null : requireLine(player, lineKey);
        if (line == null) {
            requireOp(player);
        }
        List<Field> fields = new ArrayList<>();
        fields.add(new Field("id", "노선 코드", line == null ? "" : line.id(), 32));
        fields.add(new Field("name", "표시 이름", line == null ? "" : line.name(), 64));
        if (player.isOp()) {
            fields.add(new Field("owner", "소유자 닉네임 (선택)", line == null ? "" : line.owner(), 64));
        }
        ui.form(player, "노선 설정", "노선 코드와 표시 이름을 입력하세요.", fields, values -> {
            if (lineKey == null) {
                requireOp(player);
                catalog.put(new Line(UUID.randomUUID(), values.get("id"), values.get("name"), Material.WHITE_WOOL,
                        values.get("owner"), List.of()));
            } else {
                Line live = requireLine(player, lineKey);
                String owner = player.isOp() ? values.getOrDefault("owner", live.owner()) : live.owner();
                catalog.put(new Line(live.key(), values.get("id"), values.get("name"), live.icon(), owner, live.stations()));
            }
            back.run();
        }, back);
    }

    private void editStation(Player player, UUID lineKey, UUID stationKey, Runnable back) {
        Line line = requireLine(player, lineKey);
        Station old = stationKey == null ? null : requireStation(line, stationKey);
        ui.form(player, old == null ? "새 역 추가" : "역 설정",
                "도착지 코드는 _u와 _d를 빼고 입력하세요. 나중에 지정할 수도 있습니다.",
                List.of(new Field("name", "역 이름", old == null ? "" : old.name(), 64),
                        new Field("code", "도착지 기본 코드 (선택)", old == null ? "" : old.code(), 64)), values -> {
                    Line live = requireLine(player, lineKey);
                    Station current = stationKey == null ? null : requireStation(live, stationKey);
                    putStation(live, new Station(current == null ? UUID.randomUUID() : current.key(),
                            values.get("name"), values.get("code"), current == null ? null : current.position(),
                            current == null ? Tips.EMPTY : current.alight(), current == null ? Map.of() : current.transfers()));
                    back.run();
                }, back);
    }

    private void colors(Player player, UUID lineKey, Runnable back) {
        requireLine(player, lineKey);
        Page page = new Page(player, 27, "노선 색상");
        for (int i = 0; i < COLORS.length; i++) {
            Material color = COLORS[i];
            page.button(i, color, COLOR_NAMES[i], () -> {
                Line live = requireLine(player, lineKey);
                catalog.put(new Line(live.key(), live.id(), live.name(), color, live.owner(), live.stations()));
                back.run();
            });
        }
        page.button(26, Material.BARRIER, "뒤로", back);
        page.show();
    }

    private void transferTips(Player player, UUID lineKey, UUID stationKey, int index, Runnable back) {
        Station source = requireStation(requireLine(player, lineKey), stationKey);
        NavigationGraph network = graph.get();
        List<Line> targets = network.transfers(network.stop(stationKey)).stream().map(NavigationGraph.Stop::line).distinct().toList();
        int current = NavigationUi.pageIndex(targets.size(), index);
        Runnable refresh = () -> transferTips(player, lineKey, stationKey, current, back);
        Page page = NavigationUi.page(player, "빠른 환승 정보", targets.size(), current,
                next -> transferTips(player, lineKey, stationKey, next, back), back);
        int first = current * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, targets.size()); i++) {
            Line target = targets.get(i);
            Tips currentTips = source.transfers().getOrDefault(target.key(), Tips.EMPTY);
            page.button(i - first, target.icon(), target.name(), () -> ui.form(player,
                    target.name() + " 환승 정보", "현재 노선의 탑승 방향별 추천 차량이나 문 위치를 입력하세요.",
                    tipFields(currentTips), values -> {
                        Line live = requireLine(player, lineKey);
                        Station old = requireStation(live, stationKey);
                        if (catalog.line(target.key()) == null) {
                            throw new IllegalArgumentException("대상 노선이 삭제되었습니다.");
                        }
                        Map<UUID, Tips> updated = new HashMap<>(old.transfers());
                        Tips tips = tips(values);
                        if (tips.equals(Tips.EMPTY)) {
                            updated.remove(target.key());
                        } else {
                            updated.put(target.key(), tips);
                        }
                        putStation(live, old.withTransfers(updated));
                        refresh.run();
                    }, refresh));
        }
        if (targets.isEmpty()) {
            page.info(22, Material.PAPER, "환승 가능한 노선이 없습니다.", "같은 이름의 역 또는 가까운 다른 노선의 역을 등록하세요.");
        }
        page.show();
    }

    private static List<Field> tipFields(Tips tips) {
        return List.of(new Field("up", "상행 정보", tips.up(), 128), new Field("down", "하행 정보", tips.down(), 128));
    }

    private static Tips tips(Map<String, String> values) {
        return new Tips(values.get("up"), values.get("down"));
    }

    private static String describe(Position position) {
        return position == null ? "위치 미설정" : position.world() + " · "
                + Math.round(position.x()) + ", " + Math.round(position.y()) + ", " + Math.round(position.z());
    }

    private void moveStation(Player player, UUID lineKey, UUID from, UUID to) {
        Line live = requireLine(player, lineKey);
        List<Station> updated = new ArrayList<>(live.stations());
        Station moved = requireStation(live, from);
        int index = updated.indexOf(requireStation(live, to));
        updated.remove(moved);
        updated.add(index, moved);
        catalog.put(live.withStations(updated));
    }

    private void putStation(Line line, Station station) {
        List<Station> stations = new ArrayList<>(line.stations());
        Station old = line.station(station.key());
        if (old == null) {
            stations.add(station);
        } else {
            stations.set(stations.indexOf(old), station);
        }
        catalog.put(line.withStations(stations));
    }

    private Line requireLine(Player player, UUID key) {
        requireManage(player);
        Line line = catalog.line(key);
        if (line == null) {
            throw new IllegalArgumentException("노선이 삭제되었습니다.");
        }
        if (!player.isOp() && !line.owner().equalsIgnoreCase(player.getName())) {
            throw new IllegalArgumentException("이 노선을 편집할 권한이 없습니다.");
        }
        return line;
    }

    private static Station requireStation(Line line, UUID key) {
        Station station = line.station(key);
        if (station == null) {
            throw new IllegalArgumentException("역이 삭제되었습니다.");
        }
        return station;
    }

    private static void requireManage(Player player) {
        if (!canManage(player)) {
            throw new IllegalArgumentException("네비 설정을 변경할 권한이 없습니다.");
        }
    }

    private static void requireOp(Player player) {
        if (!player.isOp()) {
            throw new IllegalArgumentException("이 설정은 OP만 변경할 수 있습니다.");
        }
    }
}
