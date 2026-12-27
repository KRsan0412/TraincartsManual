package local.traincartsmanual;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import local.traincartsmanual.NavigationGraph.Leg;
import local.traincartsmanual.NavigationGraph.Stop;
import local.traincartsmanual.NavigationGraph.Trip;
import local.traincartsmanual.NavigationUi.Page;
import local.traincartsmanual.StationCatalog.Line;
import local.traincartsmanual.StationCatalog.Position;
import local.traincartsmanual.StationCatalog.Station;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

final class SubwayNavigation implements CommandExecutor, Listener {
    private final JavaPlugin plugin;
    private final StationCatalog catalog;
    private final StationManagement management;
    private final SubwayTracker tracker;
    private final Map<UUID, Guide> guides = new HashMap<>();
    private final Map<UUID, LivePage> livePages = new HashMap<>();
    private NavigationGraph network;

    SubwayNavigation(JavaPlugin plugin, StationCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        NavigationUi ui = new NavigationUi(plugin);
        management = new StationManagement(ui, catalog, this::graph);
        tracker = new SubwayTracker(plugin);
        Bukkit.getPluginManager().registerEvents(ui, plugin);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("게임 안에서 네비 명령어를 사용하세요."));
            return true;
        }
        switch (command.getName()) {
            case "tcmnav" -> open(player);
            case "tcmnavedit" -> openManagement(player, () -> open(player));
            case "tcmnavstart" -> start(player);
            case "tcmnavstop" -> stop(player);
            default -> { return false; }
        }
        return true;
    }

    void open(Player player) {
        Page menu = new Page(player, 27, "열차 네비게이션");
        menu.button(10, Material.MINECART, "열차 현재 위치", () ->
                lineSelector(player, "열차 위치 · 노선 선택", 0, line -> openLive(player, line.key(), 0), () -> open(player)));
        menu.button(12, Material.COMPASS, "길안내 경로 찾기", () ->
                chooseStation(player, "출발역", from -> chooseStation(player, "도착역",
                        to -> find(player, from, to), () -> open(player)), () -> open(player)));
        menu.button(14, Material.LIME_DYE, "길안내 시작", () -> {
            if (start(player)) {
                player.closeInventory();
            }
        });
        menu.button(16, Material.BARRIER, "길안내 종료", () -> stop(player));
        if (StationManagement.canManage(player)) {
            menu.button(22, Material.WRITABLE_BOOK, "노선·역 관리", () -> openManagement(player, () -> open(player)));
        }
        menu.show();
    }

    void openManagement(Player player, Runnable back) {
        management.open(player, back);
    }

    private NavigationGraph graph() {
        List<Line> snapshot = catalog.read();
        if (network == null || network.lines() != snapshot) {
            network = new NavigationGraph(snapshot);
        }
        return network;
    }

    private void lineSelector(Player player, String title, int index, Consumer<Line> selected, Runnable back) {
        List<Line> lines = graph().lines();
        int current = NavigationUi.pageIndex(lines.size(), index);
        Page page = NavigationUi.page(player, title, lines.size(), current,
                next -> lineSelector(player, title, next, selected, back), back);
        int first = current * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, lines.size()); i++) {
            Line line = lines.get(i);
            page.button(i - first, line.icon(), line.name(), () -> {
                Line existing = catalog.line(line.key());
                if (existing != null) {
                    selected.accept(existing);
                } else {
                    lineSelector(player, title, current, selected, back);
                }
            }, "등록된 역 · " + line.stations().size() + "개");
        }
        if (lines.isEmpty()) {
            page.info(22, Material.PAPER, "등록된 노선이 없습니다.");
        }
        page.show();
    }

    private void chooseStation(Player player, String title, Consumer<UUID> selected, Runnable back) {
        lineSelector(player, title + " 노선 선택", 0, line ->
                stations(player, title, line.key(), 0, selected, () -> chooseStation(player, title, selected, back)), back);
    }

    private void stations(Player player, String title, UUID lineKey, int index, Consumer<UUID> selected, Runnable back) {
        Line line = catalog.line(lineKey);
        if (line == null) {
            back.run();
            return;
        }
        List<Station> stations = line.stations();
        int current = NavigationUi.pageIndex(stations.size(), index);
        Page page = NavigationUi.page(player, title + " 선택 · " + line.name(), stations.size(), current,
                next -> stations(player, title, lineKey, next, selected, back), back);
        int first = current * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, stations.size()); i++) {
            Station station = stations.get(i);
            page.button(i - first, line.icon(), station.name(), () -> selected.accept(station.key()));
        }
        if (stations.isEmpty()) {
            page.info(22, Material.PAPER, "이 노선에 등록된 역이 없습니다.");
        }
        page.show();
    }

    private void find(Player player, UUID from, UUID to) {
        NavigationGraph graph = graph();
        Trip trip = graph.find(from, to);
        if (trip == null) {
            NavigationUi.message(player, from.equals(to) ? "출발역과 도착역이 같습니다." : "연결된 경로를 찾지 못했습니다.",
                    NamedTextColor.RED);
            return;
        }
        guides.put(player.getUniqueId(), new Guide(graph, trip));
        player.closeInventory();
        NavigationUi.message(player, "길안내 · " + graph.stop(from).station().name() + " → "
                + graph.stop(to).station().name(), NamedTextColor.AQUA);
        for (Leg leg : trip.legs()) {
            String hint = leg.hint().isEmpty() ? "" : " · " + leg.hint();
            if (leg.transfer()) {
                NavigationUi.message(player, "환승 · " + describe(leg.from()) + " → " + describe(leg.to()), NamedTextColor.YELLOW);
            } else {
                NavigationUi.message(player, leg.from().line().name() + " " + leg.direction().label + " " + leg.toward()
                        + " 방면 · " + leg.from().station().name() + " → " + leg.to().station().name() + hint, NamedTextColor.WHITE);
            }
        }
        player.sendMessage(Component.text("[실시간 안내 시작]", NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand("/tcmnavstart")));
    }

    private boolean start(Player player) {
        Guide guide = guides.get(player.getUniqueId());
        if (guide == null || guide.graph != graph()) {
            NavigationUi.message(player, "먼저 네비 메뉴에서 출발역과 도착역을 선택하세요.", NamedTextColor.RED);
            return false;
        }
        guide.active = true;
        guide.index = 0;
        guide.boarded = null;
        NavigationUi.message(player, "실시간 길안내를 시작했습니다.", NamedTextColor.GREEN);
        return true;
    }

    private void stop(Player player) {
        Guide guide = guides.get(player.getUniqueId());
        if (guide == null || !guide.active) {
            NavigationUi.message(player, "실행 중인 길안내가 없습니다.", NamedTextColor.YELLOW);
            return;
        }
        guide.active = false;
        player.sendActionBar(Component.empty());
        NavigationUi.message(player, "길안내를 종료했습니다.", NamedTextColor.YELLOW);
    }

    private void openLive(Player player, UUID lineKey, int index) {
        Line line = catalog.line(lineKey);
        if (line == null) {
            open(player);
            return;
        }
        int current = NavigationUi.pageIndex(line.stations().size(), index);
        Page page = NavigationUi.page(player, "열차 위치 · " + line.name(), line.stations().size(), current,
                next -> openLive(player, lineKey, next), () ->
                        lineSelector(player, "열차 위치 · 노선 선택", 0, row -> openLive(player, row.key(), 0), () -> open(player)));
        LivePage view = new LivePage(player, page, line, current, graph());
        renderLive(view);
        livePages.put(player.getUniqueId(), view);
        page.show();
    }

    private void renderLive(LivePage view) {
        List<Station> stations = view.line().stations();
        int first = view.index() * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, stations.size()); i++) {
            Station station = stations.get(i);
            List<SubwayTracker.Visit> visits = tracker.visitsAt(station.key());
            List<String> lines = new ArrayList<>();
            if (station.position() == null) {
                lines.add("역 위치 등록 후 열차를 추적합니다.");
            }
            visits.stream().limit(5).map(this::visitText).forEach(lines::add);
            if (visits.size() > 5) {
                lines.add("외 " + (visits.size() - 5) + "편성");
            }
            if (lines.isEmpty()) {
                lines.add("역 주변에 감지된 열차가 없습니다.");
            }
            Material icon = visits.stream().anyMatch(SubwayTracker.Visit::present) ? Material.EMERALD_BLOCK
                    : visits.isEmpty() ? view.line().icon() : Material.REDSTONE_BLOCK;
            view.page().button(i - first, icon, station.name(),
                    () -> liveTransfers(view.player(), station.key(), 0, () -> openLive(view.player(), view.line().key(), view.index())),
                    lines.toArray(String[]::new));
        }
        if (stations.isEmpty()) {
            view.page().info(22, Material.PAPER, "등록된 역이 없습니다.");
        }
    }

    private String visitText(SubwayTracker.Visit visit) {
        String direction = visit.direction() == null ? "" : " · " + visit.direction().label;
        String destination = visit.destination().isEmpty() ? "" : " · 다음 " + catalog.destinationName(visit.destination());
        return (visit.present() ? "진입·정차 " : "방금 출발 ") + visit.train() + direction + destination;
    }

    private void liveTransfers(Player player, UUID stationKey, int index, Runnable back) {
        NavigationGraph graph = graph();
        Stop stop = graph.stop(stationKey);
        if (stop == null) {
            back.run();
            return;
        }
        List<Stop> targets = graph.transfers(stop);
        int current = NavigationUi.pageIndex(targets.size(), index);
        Page menu = NavigationUi.page(player, stop.station().name() + " 환승 노선", targets.size(), current,
                next -> liveTransfers(player, stationKey, next, back), back);
        int first = current * NavigationUi.PAGE_SIZE;
        for (int i = first; i < Math.min(first + NavigationUi.PAGE_SIZE, targets.size()); i++) {
            Stop target = targets.get(i);
            menu.button(i - first, target.line().icon(), describe(target),
                    () -> openLive(player, target.line().key(), target.order() / NavigationUi.PAGE_SIZE));
        }
        if (targets.isEmpty()) {
            menu.info(22, Material.PAPER, "환승 가능한 다른 노선이 없습니다.");
        }
        menu.show();
    }

    private void tick() {
        NavigationGraph graph = graph();
        tracker.update(graph, System.currentTimeMillis());
        for (LivePage live : new ArrayList<>(livePages.values())) {
            UUID player = live.player().getUniqueId();
            if (!live.player().isOnline() || !live.page().isOpen()) {
                livePages.remove(player);
            } else if (live.graph() != graph) {
                openLive(live.player(), live.line().key(), live.index());
            } else {
                renderLive(live);
            }
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            Guide guide = guides.get(player.getUniqueId());
            if (guide == null || !guide.active) {
                continue;
            }
            if (guide.graph != graph) {
                guide.active = false;
                bar(player, "노선 정보가 변경되었습니다. 경로를 다시 검색하세요.");
            } else {
                guide(player, guide, graph);
            }
        }
    }

    private void guide(Player player, Guide guide, NavigationGraph graph) {
        Leg leg = guide.trip.legs().get(guide.index);
        MinecartGroup group = player.getVehicle() == null ? null : MinecartGroupStore.get(player.getVehicle());
        if (leg.transfer()) {
            if (group == null && (near(player, leg.to()) || (leg.to().station().position() == null
                    && NavigationGraph.sameStation(leg.from(), leg.to())))) {
                advance(player, guide);
            } else {
                bar(player, "환승 · " + describe(leg.to()) + " 승강장으로 이동하세요." + distance(player, leg.to()));
            }
            return;
        }
        if (group == null) {
            SubwayTracker.Visit visit = guide.boarded == null ? null : tracker.visit(guide.boarded);
            if (guide.boarded != null && (near(player, leg.to())
                    || (visit != null && visit.present() && visit.stop().equals(leg.to().key())))) {
                advance(player, guide);
                return;
            }
            guide.boarded = null;
            if (leg.from().station().position() != null && !near(player, leg.from())) {
                bar(player, describe(leg.from()) + "(으)로 이동하세요." + distance(player, leg.from()));
            } else {
                bar(player, describe(leg.from()) + " · " + leg.direction().label + " " + leg.toward() + " 방면 열차에 타세요."
                        + approaching(leg));
            }
            return;
        }

        SubwayTracker.Visit visit = tracker.visit(group);
        Stop current = visit == null ? null : graph.stop(visit.stop());
        Stop target = SubwayTracker.destination(graph, group);
        boolean sameLine = (target != null && target.line().key().equals(leg.from().line().key()))
                || (current != null && current.line().key().equals(leg.from().line().key()));
        if (guide.boarded != group && !sameLine) {
            bar(player, leg.from().line().name() + " " + leg.direction().label + " 열차로 갈아타세요.");
            return;
        }
        guide.boarded = group;
        String hint = leg.hint().isEmpty() ? "" : " · " + leg.hint();
        if ((visit != null && visit.present() && visit.stop().equals(leg.to().key())) || near(player, leg.to())) {
            bar(player, "이번 역에서 내리세요 · " + leg.to().station().name() + hint);
        } else if (current != null && current.line().key().equals(leg.to().line().key())) {
            if (visit.direction() != null && visit.direction() != leg.direction()) {
                bar(player, "열차 방향을 확인하세요 · " + leg.direction().label + " " + leg.toward() + " 방면");
                return;
            }
            int remaining = Math.abs(leg.to().order() - current.order());
            bar(player, remaining == 1 ? "다음 역에서 내리세요 · " + leg.to().station().name() + hint
                    : leg.to().station().name() + " 이동 중 · 남은 역 " + remaining + "개");
        } else {
            bar(player, leg.to().station().name() + "(으)로 이동 중");
        }
    }

    private void advance(Player player, Guide guide) {
        guide.index++;
        guide.boarded = null;
        if (guide.index >= guide.trip.legs().size()) {
            guide.active = false;
            bar(player, "목적지에 도착했습니다.");
            NavigationUi.message(player, "목적지에 도착했습니다.", NamedTextColor.GREEN);
        }
    }

    private String approaching(Leg leg) {
        for (SubwayTracker.Visit visit : tracker.visitsAt(leg.from().key())) {
            if (visit.present() && visit.direction() == leg.direction()) {
                return " · 진입·정차 " + visit.train();
            }
        }
        int upstream = leg.from().order() + (leg.direction() == NavigationGraph.Direction.UP ? 1 : -1);
        List<Station> stations = leg.from().line().stations();
        if (upstream >= 0 && upstream < stations.size()) {
            for (SubwayTracker.Visit visit : tracker.visitsAt(stations.get(upstream).key())) {
                if (visit.direction() == leg.direction()) {
                    return " · 앞 역 " + visit.train();
                }
            }
        }
        return "";
    }

    private static boolean near(Player player, Stop stop) {
        return Position.at(player.getLocation()).distance(stop.station().position()) <= 16;
    }

    private static String distance(Player player, Stop stop) {
        Position target = stop.station().position();
        if (target == null) {
            return "";
        }
        double distance = Position.at(player.getLocation()).distance(target);
        return Double.isFinite(distance) ? " · " + Math.round(distance) + "m" : " · 월드 " + target.world();
    }

    private static String describe(Stop stop) {
        return stop.line().name() + " " + stop.station().name();
    }

    private static void bar(Player player, String value) {
        player.sendActionBar(Component.text("네비 · " + value, NamedTextColor.AQUA));
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        livePages.remove(player);
        guides.remove(player);
    }

    private record LivePage(Player player, Page page, Line line, int index, NavigationGraph graph) {}

    private static final class Guide {
        final NavigationGraph graph;
        final Trip trip;
        int index;
        boolean active;
        MinecartGroup boarded;

        Guide(NavigationGraph graph, Trip trip) {
            this.graph = graph;
            this.trip = trip;
        }
    }
}
