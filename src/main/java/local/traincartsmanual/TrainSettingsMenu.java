package local.traincartsmanual;

import com.bergerkiller.bukkit.tc.CollisionMode;
import com.bergerkiller.bukkit.tc.Permission;
import com.bergerkiller.bukkit.tc.TCConfig;
import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.standard.StandardProperties;
import com.bergerkiller.bukkit.tc.properties.standard.type.CollisionMobCategory;
import com.bergerkiller.bukkit.tc.properties.standard.type.CollisionOptions;
import com.bergerkiller.bukkit.tc.properties.standard.type.TrainNameFormat;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

final class TrainSettingsMenu implements CommandExecutor, Listener {
    private static final int PAGE_SIZE = 45;
    private static final int INPUT_LIMIT = 128;
    private static final ClickCallback.Options CALLBACK =
            ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();

    private final TraincartsManualPlugin plugin;
    private final DoorSettingsMenu doors;
    private final StationCatalog catalog;
    private final SubwayNavigation navigation;

    TrainSettingsMenu(TraincartsManualPlugin plugin, StationCatalog catalog, SubwayNavigation navigation) {
        this.plugin = plugin;
        this.doors = new DoorSettingsMenu(plugin);
        this.catalog = catalog;
        this.navigation = navigation;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 0) {
            return false;
        }
        if (sender instanceof Player player) {
            open(player);
        } else {
            sender.sendMessage(Component.text("게임 안에서 /tcm을 사용하세요."));
        }
        return true;
    }

    private void open(Player player) {
        TrainProperties train = selected(player);
        Page page = new Page(player, 27, "열차 통합 설정");
        if (train == null) {
            page.info(13, Material.STICK, "선택된 열차가 없습니다.", "TrainCarts 편집 도구로 열차를 우클릭하세요.");
        } else if (!Permission.COMMAND_PROPERTIES.has(player) || !train.hasOwnership(player)) {
            page.info(13, Material.BARRIER, "선택된 열차를 편집할 권한이 없습니다.");
        } else {
            page.info(4, Material.MINECART, train.getTrainName(), "선택된 TrainCarts 열차");
            page.button(10, Material.NAME_TAG, "열차 이름 설정",
                    () -> editProperty(player, train, Property.NAME), "현재 이름 · " + train.getTrainName());
            page.button(11, Material.POWERED_RAIL, "최대 속도 설정",
                    () -> editProperty(player, train, Property.SPEED), "현재 속도 · " + train.getSpeedLimit() + " blocks/tick");
            page.button(12, Material.COMPASS, "직행 도착지 설정",
                    () -> editProperty(player, train, Property.DESTINATION),
                    "현재 도착지 · " + (train.hasDestination() ? train.getDestination() : "없음"));
            page.button(13, Material.BOOK, "루트 관리", () -> {
                if (canEdit(player, train, Permission.PROPERTY_ROUTE)) {
                    route(player, new RouteDraft(train, catalog.read()), 0);
                }
            }, "현재 경유지 · " + train.getDestinationRoute().size() + "개");
            page.button(14, Material.MINECART, "충돌 설정", () -> collision(player, train),
                    "플레이어, 몹, 열차 충돌 방식 변경");
            page.button(15, Material.ENDER_PEARL, "청크 로딩 유지", () -> {
                if (canEdit(player, train, Permission.PROPERTY_KEEPCHUNKSLOADED)) {
                    train.setKeepChunksLoaded(!train.isKeepingChunksLoaded());
                    open(player);
                }
            }, train.isKeepingChunksLoaded() ? "현재 활성화됨 · 클릭하여 끄기" : "현재 비활성화됨 · 클릭하여 켜기");
            page.button(16, Material.PLAYER_HEAD, "소유자 추가", () -> editProperty(player, train, Property.OWNER),
                    "등록된 소유자 · " + train.getOwners().size() + "명");
        }
        if (player.hasPermission(DoorSettingsMenu.PERMISSION)) {
            doorButton(page, player, 21, Material.OAK_DOOR, DoorChannel.ONE);
            doorButton(page, player, 23, Material.IRON_DOOR, DoorChannel.TWO);
        }
        page.button(18, Material.COMPASS, "네비게이션", () -> navigation.open(player));
        if (StationManagement.canManage(player)) {
            page.button(26, Material.WRITABLE_BOOK, "노선·역 관리", () -> navigation.openManagement(player, () -> open(player)));
        }
        page.show();
    }

    private void doorButton(Page page, Player player, int slot, Material icon, DoorChannel door) {
        String closing = door.reversesToClose(plugin.getConfig()) ? "열림 애니메이션 역재생" : "별도 닫힘 애니메이션";
        page.button(slot, icon, "문 " + door.number + " 애니메이션 설정",
                () -> doors.open(player, door, () -> open(player)), "현재 문 닫기 방식 · " + closing);
    }

    private void editProperty(Player player, TrainProperties train, Property property) {
        if (!canEdit(player, train, property.permission)) {
            return;
        }
        input(player, property.title, property.help, Objects.toString(property.initial.apply(train), ""), value -> {
            if (canEdit(player, train, property.permission)) {
                property.apply(train, value);
            }
            open(player);
        }, () -> open(player), null);
    }

    private void collision(Player player, TrainProperties train) {
        if (!canEdit(player, train, Permission.PROPERTY_COLLISION)) {
            return;
        }
        Page page = new Page(player, 27, "충돌 설정 · " + train.getTrainName());
        for (CollisionTarget target : CollisionTarget.values()) {
            page.button(target.slot, target.icon, target.label, () -> {
                if (canEdit(player, train, Permission.PROPERTY_COLLISION)) {
                    CollisionOptions old = train.getCollision();
                    train.setCollision(target.apply(old, nextMode(target.current(old))));
                    collision(player, train);
                }
            }, "현재 설정 · " + modeLabel(target.current(train.getCollision())), "기본 → 죽이기 → 데미지 → 밀치기");
        }
        page.button(26, Material.BARRIER, "뒤로", () -> open(player));
        page.show();
    }

    private void route(Player player, RouteDraft draft, int index) {
        if (!canEdit(player, draft.train, Permission.PROPERTY_ROUTE)) {
            return;
        }
        int currentPage = pageIndex(draft.nodes.size(), index);
        Page page = new Page(player, 54, pageTitle("루트 편집", draft.nodes.size(), currentPage));
        int first = currentPage * PAGE_SIZE;
        for (int entry = first; entry < Math.min(first + PAGE_SIZE, draft.nodes.size()); entry++) {
            int nodeIndex = entry;
            String code = draft.nodes.get(nodeIndex);
            RouteLabel label = draft.label(code);
            String hint = nodeIndex == draft.marked ? "선택됨 · 바꿀 위치의 경유지를 클릭하세요."
                    : draft.reordering ? "클릭하여 순서를 바꿀 경유지를 선택" : "클릭하여 이 경유지를 제거";
            page.button(entry - first, label.icon(), (entry + 1) + ". " + label.name(),
                    () -> editRouteEntry(player, draft, currentPage, nodeIndex), "도착지 코드 · " + code, hint);
        }
        if (draft.nodes.isEmpty()) {
            page.info(22, Material.PAPER, "경유지가 없습니다.");
        }
        page.button(45, Material.BARRIER, "뒤로", () -> open(player), "적용하지 않은 변경은 저장되지 않습니다.");
        navigation(page, draft.nodes.size(), currentPage, next -> route(player, draft, next));
        page.button(50, Material.LIME_DYE, "루트 적용", () -> applyRoute(player, draft),
                "표시된 순서로 열차의 루트를 저장합니다.");
        page.button(52, Material.WRITABLE_BOOK, draft.reordering ? "순서 변경 끄기" : "순서 변경 켜기", () -> {
            draft.reordering = !draft.reordering;
            draft.marked = -1;
            route(player, draft, currentPage);
        }, "활성화하면 두 경유지를 클릭해 위치를 바꿀 수 있습니다.");
        page.button(53, Material.EMERALD, "경유지 추가", () -> lines(player, draft, currentPage, 0));
        page.show();
    }

    private void editRouteEntry(Player player, RouteDraft draft, int page, int entry) {
        if (!draft.reordering) {
            draft.nodes.remove(entry);
        } else if (draft.marked < 0) {
            draft.marked = entry;
        } else {
            Collections.swap(draft.nodes, draft.marked, entry);
            draft.marked = -1;
        }
        route(player, draft, page);
    }

    private void applyRoute(Player player, RouteDraft draft) {
        if (!canEdit(player, draft.train, Permission.PROPERTY_ROUTE)) {
            return;
        }
        if (!draft.original.equals(draft.train.getDestinationRoute())) {
            error(player, "편집 중에 열차의 루트가 변경되었습니다. 루트 관리를 다시 열어 주세요.");
        } else {
            if (!draft.nodes.equals(draft.original)) {
                draft.train.setDestinationRoute(List.copyOf(draft.nodes));
            }
            player.sendMessage(Component.text("열차 루트를 저장했습니다.", NamedTextColor.GREEN));
        }
        open(player);
    }

    private void lines(Player player, RouteDraft draft, int routePage, int index) {
        if (!canEdit(player, draft.train, Permission.PROPERTY_ROUTE)) {
            return;
        }
        int count = draft.lines.size();
        int currentPage = pageIndex(count, index);
        Page page = new Page(player, 54, pageTitle("루트 노선 선택", count, currentPage));
        int first = currentPage * PAGE_SIZE;
        for (int entry = first; entry < Math.min(first + PAGE_SIZE, count); entry++) {
            StationCatalog.Line line = draft.lines.get(entry);
            page.button(entry - first, line.icon(), line.name(),
                    () -> stations(player, draft, routePage, currentPage, line, 0), "노선 · " + line.id());
        }
        if (count == 0) {
            page.info(22, Material.PAPER, "등록된 노선이 없습니다.", "도착지 코드를 직접 추가할 수 있습니다.");
        }
        navigation(page, count, currentPage, next -> lines(player, draft, routePage, next));
        page.button(50, Material.PAPER, "도착지 코드 직접 추가", () -> input(player, "경유지 추가",
                "TrainCarts [destination] 표지판의 이름을 입력하세요. 예: start_u", "", value -> {
                    if (canEdit(player, draft.train, Permission.PROPERTY_ROUTE)) {
                        if (value.isEmpty()) {
                            throw new IllegalArgumentException("도착지 코드를 입력하세요.");
                        }
                        append(player, draft, value);
                    }
                }, () -> lines(player, draft, routePage, currentPage), null));
        page.button(53, Material.BARRIER, "뒤로", () -> route(player, draft, routePage));
        page.show();
    }

    private void stations(Player player, RouteDraft draft, int routePage, int linePage, StationCatalog.Line line, int index) {
        if (!canEdit(player, draft.train, Permission.PROPERTY_ROUTE)) {
            return;
        }
        int count = line.stations().size();
        int currentPage = pageIndex(count, index);
        Page page = new Page(player, 54, pageTitle(line.name() + " 역 선택", count, currentPage));
        int first = currentPage * PAGE_SIZE;
        for (int entry = first; entry < Math.min(first + PAGE_SIZE, count); entry++) {
            StationCatalog.Station station = line.stations().get(entry);
            int slot = entry - first;
            if (station.code().isEmpty()) {
                page.info(slot, Material.REDSTONE_BLOCK, station.name(), "도착지 코드가 설정되지 않았습니다.");
            } else {
                page.put(slot, line.icon(), station.name(), click -> {
                    if (canEdit(player, draft.train, Permission.PROPERTY_ROUTE)) {
                        append(player, draft, station.code() + (click == ClickType.LEFT ? "_u" : "_d"));
                    }
                }, "좌클릭 · 상행 " + station.code() + "_u", "우클릭 · 하행 " + station.code() + "_d");
            }
        }
        navigation(page, count, currentPage, next -> stations(player, draft, routePage, linePage, line, next));
        page.button(53, Material.BARRIER, "뒤로", () -> lines(player, draft, routePage, linePage));
        page.show();
    }

    private void append(Player player, RouteDraft draft, String code) {
        draft.nodes.add(code);
        route(player, draft, (draft.nodes.size() - 1) / PAGE_SIZE);
    }

    private void navigation(Page menu, int count, int page, IntConsumer open) {
        if (page > 0) {
            menu.button(46, Material.ARROW, "이전 페이지", () -> open.accept(page - 1));
        }
        if (page + 1 < pageCount(count)) {
            menu.button(47, Material.ARROW, "다음 페이지", () -> open.accept(page + 1));
        }
    }

    private static int pageCount(int entries) {
        return Math.max(1, (entries + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private static int pageIndex(int entries, int index) {
        return Math.clamp(index, 0, pageCount(entries) - 1);
    }

    private static String pageTitle(String title, int count, int index) {
        return title + " · " + (index + 1) + "/" + pageCount(count);
    }

    private void input(Player player, String title, String help, String initial, Consumer<String> submit, Runnable cancel, String message) {
        player.closeInventory();
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(Component.text(title))
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(message == null
                                ? Component.text(help) : Component.text(message, NamedTextColor.RED))))
                        .inputs(List.of(DialogInput.text("value", Component.text(title)).width(280)
                                .maxLength(INPUT_LIMIT).initial(initial.substring(0, Math.min(initial.length(), INPUT_LIMIT))).build()))
                        .build())
                .type(DialogType.confirmation(
                        ActionButton.builder(Component.text("적용", NamedTextColor.GREEN))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (player.equals(audience) && response != null) {
                                        String value = Objects.toString(response.getText("value"), "").strip();
                                        Bukkit.getScheduler().runTask(plugin, () -> {
                                            if (!player.isOnline()) {
                                                return;
                                            }
                                            try {
                                                if (value.length() > INPUT_LIMIT || value.codePoints().anyMatch(Character::isISOControl)) {
                                                    throw new IllegalArgumentException("입력은 제어 문자를 제외한 128자 이하로 입력하세요.");
                                                }
                                                submit.accept(value);
                                            } catch (IllegalArgumentException ex) {
                                                input(player, title, help, value, submit, cancel, ex.getMessage());
                                            }
                                        });
                                    }
                                }, CALLBACK)).build(),
                        ActionButton.builder(Component.text("뒤로"))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (player.equals(audience)) {
                                        Bukkit.getScheduler().runTask(plugin, () -> {
                                            if (player.isOnline()) {
                                                cancel.run();
                                            }
                                        });
                                    }
                                }, CALLBACK)).build()
                )));
        player.showDialog(dialog);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Page page)) {
            return;
        }
        boolean cancelled = event.isCancelled();
        event.setCancelled(true);
        ClickType click = event.getClick();
        Consumer<ClickType> action = page.actions.get(event.getRawSlot());
        if (cancelled || !page.player.equals(event.getWhoClicked()) || action == null
                || (click != ClickType.LEFT && click != ClickType.RIGHT)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (page.player.isOnline() && page.player.getOpenInventory().getTopInventory().getHolder() == page) {
                action.accept(click);
            }
        });
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Page) {
            event.setCancelled(true);
        }
    }

    private static TrainProperties selected(Player player) {
        CartProperties cart = TrainCarts.plugin.getPlayer(player).getEditedCart();
        if (cart == null || cart.isRemoved()) {
            return null;
        }
        TrainProperties train = cart.getTrainProperties();
        return train != null && !train.isRemoved() ? train : null;
    }

    private static boolean canEdit(Player player, TrainProperties train, Permission permission) {
        if (selected(player) != train) {
            error(player, "선택한 열차가 바뀌었습니다. /tcm을 다시 열어 주세요.");
            return false;
        }
        if (!train.hasOwnership(player) || !Permission.COMMAND_PROPERTIES.has(player) || !permission.has(player)) {
            error(player, "이 열차의 설정을 변경할 권한이 없습니다.");
            return false;
        }
        return true;
    }

    private static void error(Player player, String message) {
        player.sendMessage(Component.text(message, NamedTextColor.RED));
    }

    private static CollisionMode nextMode(CollisionMode mode) {
        return switch (mode) {
            case DEFAULT -> CollisionMode.KILL;
            case KILL -> CollisionMode.DAMAGE;
            case DAMAGE -> CollisionMode.PUSH;
            case null, default -> CollisionMode.DEFAULT;
        };
    }

    private static String modeLabel(CollisionMode mode) {
        return switch (mode) {
            case DEFAULT -> "기본";
            case KILL -> "죽이기";
            case DAMAGE -> "데미지";
            case PUSH -> "밀치기";
            case null -> "혼합";
            default -> mode.name();
        };
    }

    private enum CollisionTarget {
        PLAYER(11, Material.PLAYER_HEAD, "플레이어 충돌"),
        MOBS(13, Material.ZOMBIE_HEAD, "몹 충돌"),
        TRAIN(15, Material.MINECART, "열차 충돌");

        final int slot;
        final Material icon;
        final String label;

        CollisionTarget(int slot, Material icon, String label) {
            this.slot = slot;
            this.icon = icon;
            this.label = label;
        }

        CollisionMode current(CollisionOptions options) {
            return switch (this) {
                case PLAYER -> options.playerMode();
                case TRAIN -> options.trainMode();
                case MOBS -> {
                    List<CollisionMode> modes = new ArrayList<>();
                    for (CollisionMobCategory category : CollisionMobCategory.values()) {
                        if (category.isMobCategory()) {
                            modes.add(Objects.requireNonNullElse(options.mobMode(category), CollisionMode.DEFAULT));
                        }
                    }
                    yield modes.stream().distinct().count() > 1 ? null : modes.stream().findFirst().orElse(CollisionMode.DEFAULT);
                }
            };
        }

        CollisionOptions apply(CollisionOptions options, CollisionMode mode) {
            return switch (this) {
                case PLAYER -> options.cloneAndSetPlayerMode(mode);
                case TRAIN -> options.cloneAndSetTrainMode(mode);
                case MOBS -> options.cloneAndSetForAllMobs(mode);
            };
        }
    }

    private enum Property {
        NAME("열차 이름 설정", "새 이름을 입력하세요. #을 쓰면 TrainCarts가 번호를 정합니다.",
                Permission.PROPERTY_NAME, TrainProperties::getTrainName),
        SPEED("최대 속도 설정", "블록/틱 단위로 입력하세요. 예: 0.4",
                Permission.PROPERTY_MAXSPEED, train -> Double.toString(train.getSpeedLimit())),
        DESTINATION("직행 도착지 설정", "도착지 코드를 입력하세요. 비워 두면 직행 도착지를 해제합니다.",
                Permission.PROPERTY_DESTINATION, TrainProperties::getDestination),
        OWNER("소유자 추가", "추가할 플레이어의 마인크래프트 닉네임을 입력하세요.",
                Permission.PROPERTY_OWNERS, train -> "");

        final String title;
        final String help;
        final Permission permission;
        final Function<TrainProperties, String> initial;

        Property(String title, String help, Permission permission, Function<TrainProperties, String> initial) {
            this.title = title;
            this.help = help;
            this.permission = permission;
            this.initial = initial;
        }

        void apply(TrainProperties train, String value) {
            switch (this) {
                case NAME -> {
                    if (TrainNameFormat.verify(value) != TrainNameFormat.VerifyResult.OK) {
                        throw new IllegalArgumentException("TrainCarts에서 사용할 수 있는 열차 이름을 입력하세요.");
                    }
                    train.set(StandardProperties.TRAIN_NAME_FORMAT, TrainNameFormat.parse(value));
                }
                case SPEED -> {
                    double speed;
                    try {
                        speed = Double.parseDouble(value);
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException("최대 속도를 숫자로 입력하세요. 예: 0.4");
                    }
                    if (!Double.isFinite(speed) || speed < 0 || speed > TCConfig.maxVelocity) {
                        throw new IllegalArgumentException("최대 속도는 0~" + TCConfig.maxVelocity + " 사이여야 합니다.");
                    }
                    train.setSpeedLimit(speed);
                }
                case DESTINATION -> train.setDestination(value);
                case OWNER -> {
                    if (value.isEmpty() || value.codePoints().anyMatch(Character::isWhitespace)) {
                        throw new IllegalArgumentException("공백 없이 플레이어 닉네임 하나를 입력하세요.");
                    }
                    train.setOwner(value, true);
                }
            }
        }
    }

    private record RouteLabel(Material icon, String name) {}

    private static final class RouteDraft {
        final TrainProperties train;
        final List<String> original;
        final List<String> nodes;
        final List<StationCatalog.Line> lines;
        final Map<String, RouteLabel> labels = new HashMap<>();
        boolean reordering;
        int marked = -1;

        RouteDraft(TrainProperties train, List<StationCatalog.Line> lines) {
            this.train = train;
            original = List.copyOf(train.getDestinationRoute());
            nodes = new ArrayList<>(original);
            this.lines = lines;
            for (StationCatalog.Line line : lines) {
                for (StationCatalog.Station station : line.stations()) {
                    if (!station.code().isEmpty()) {
                        String name = line.name() + " " + station.name();
                        labels.putIfAbsent(station.code() + "_u", new RouteLabel(line.icon(), "[상행] " + name));
                        labels.putIfAbsent(station.code() + "_d", new RouteLabel(line.icon(), "[하행] " + name));
                    }
                }
            }
        }

        RouteLabel label(String code) {
            RouteLabel label = labels.get(code);
            return label != null ? label : new RouteLabel(Material.PAPER, code);
        }
    }

    private static final class Page implements InventoryHolder {
        final Player player;
        final Inventory inventory;
        final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();

        Page(Player player, int size, String title) {
            this.player = player;
            inventory = Bukkit.createInventory(this, size, Component.text(title));
        }

        void info(int slot, Material icon, String title, String... lore) {
            ItemStack item = new ItemStack(icon);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Component.text(title, NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(lore).stream().map(line -> Component.text(line, NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)).toList());
            item.setItemMeta(meta);
            inventory.setItem(slot, item);
        }

        void button(int slot, Material icon, String title, Runnable action, String... lore) {
            put(slot, icon, title, click -> {
                if (click == ClickType.LEFT) {
                    action.run();
                }
            }, lore);
        }

        void put(int slot, Material icon, String title, Consumer<ClickType> action, String... lore) {
            info(slot, icon, title, lore);
            actions.put(slot, action);
        }

        void show() {
            player.openInventory(inventory);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
