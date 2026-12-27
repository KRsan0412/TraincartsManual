package local.traincartsmanual;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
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
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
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

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;

final class AnnouncementMenu implements Listener {
    private static final int PAGE_SIZE = 45;
    private static final int PREVIOUS_SLOT = 45;
    private static final int NEXT_SLOT = 52;
    private static final int ADD_SLOT = 53;
    private static final int NAME_LIMIT = 64;
    private static final int ID_LIMIT = 128;
    private static final int ICON_LIMIT = 64;
    private static final ClickCallback.Options FORM_CALLBACK =
            ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();

    private final TraincartsManualPlugin plugin;
    private final Path file;
    private final List<Broadcast> broadcasts = new ArrayList<>();
    private boolean loaded = true;

    AnnouncementMenu(TraincartsManualPlugin plugin) {
        this.plugin = plugin;
        file = plugin.getDataFolder().toPath().resolve("announcements.yml");
        if (Files.notExists(file)) {
            return;
        }
        try {
            YamlConfiguration config = new YamlConfiguration();
            config.load(file.toFile());
            for (Map<?, ?> row : config.getMapList("sounds")) {
                Draft draft = new Draft(
                        Objects.toString(row.get("name"), ""),
                        Objects.toString(row.get("sound"), ""),
                        Objects.toString(row.get("icon"), "")
                );
                broadcasts.add(draft.toBroadcast());
            }
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            broadcasts.clear();
            loaded = false;
            plugin.getLogger().log(Level.SEVERE, "Could not load " + file, ex);
        }
    }

    void open(Player driver, TraincartsManualPlugin.Session session) {
        open(driver, session, 0);
    }

    void close(Player driver) {
        if (driver.getOpenInventory().getTopInventory().getHolder() instanceof SoundPage) {
            driver.closeInventory();
        }
    }

    private void open(Player driver, TraincartsManualPlugin.Session session, int page) {
        if (plugin.activeSession(driver) != session) {
            return;
        }
        int pageCount = Math.max(1, (broadcasts.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int pageIndex = Math.min(page, pageCount - 1);
        int start = pageIndex * PAGE_SIZE;
        List<Broadcast> entries = List.copyOf(broadcasts.subList(start, Math.min(start + PAGE_SIZE, broadcasts.size())));
        SoundPage holder = new SoundPage(driver, session, pageIndex, pageCount, entries);
        Inventory inventory = holder.getInventory();
        for (int slot = 0; slot < entries.size(); slot++) {
            Broadcast broadcast = entries.get(slot);
            inventory.setItem(slot, menuItem(broadcast.icon(), broadcast.name(), NamedTextColor.LIGHT_PURPLE,
                    broadcast.sound().toString(), "좌클릭으로 열차에 재생"));
        }
        if (entries.isEmpty()) {
            String message = loaded ? "등록된 안내방송이 없습니다." : "안내방송 목록을 불러오지 못했습니다.";
            inventory.setItem(22, menuItem(Material.PAPER, message, NamedTextColor.GRAY));
        }
        if (pageIndex > 0) {
            inventory.setItem(PREVIOUS_SLOT, menuItem(Material.ARROW, "이전 페이지", NamedTextColor.YELLOW));
        }
        if (pageIndex + 1 < pageCount) {
            inventory.setItem(NEXT_SLOT, menuItem(Material.ARROW, "다음 페이지", NamedTextColor.YELLOW));
        }
        if (driver.isOp() && loaded) {
            inventory.setItem(ADD_SLOT, menuItem(Material.WRITABLE_BOOK, "사운드 추가", NamedTextColor.GREEN));
        }
        driver.openInventory(inventory);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof SoundPage page)) {
            return;
        }
        boolean alreadyCancelled = event.isCancelled();
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (alreadyCancelled || event.getClick() != ClickType.LEFT || slot < 0 || slot >= page.inventory.getSize()
                || !event.getWhoClicked().equals(page.driver) || plugin.activeSession(page.driver) != page.session) {
            return;
        }

        if (slot < page.entries.size()) {
            play(page.driver, page.session.group, page.entries.get(slot));
        } else if (slot == ADD_SLOT && page.driver.isOp() && loaded) {
            afterMenuClick(page, () -> {
                if (page.driver.isOp()) {
                    page.driver.closeInventory();
                    openForm(page, new Draft("", "", "minecraft:note_block"), "");
                }
            });
        } else if (slot == PREVIOUS_SLOT && page.index > 0) {
            afterMenuClick(page, () -> open(page.driver, page.session, page.index - 1));
        } else if (slot == NEXT_SLOT && page.index + 1 < page.pageCount) {
            afterMenuClick(page, () -> open(page.driver, page.session, page.index + 1));
        }
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SoundPage) {
            event.setCancelled(true);
        }
    }

    private void afterMenuClick(SoundPage page, Runnable action) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (page.driver.getOpenInventory().getTopInventory().getHolder() == page
                    && plugin.activeSession(page.driver) == page.session) {
                action.run();
            }
        });
    }

    private void openForm(SoundPage page, Draft draft, String error) {
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(Component.text("사운드 추가"))
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(error.isEmpty()
                                ? Component.text("리소스 팩에 등록된 사운드 이벤트 ID를 입력하세요.")
                                : Component.text(error, NamedTextColor.RED))))
                        .inputs(List.of(
                                field("name", "표시 이름", draft.name(), NAME_LIMIT),
                                field("sound", "사운드 ID (예: train.open)", draft.sound(), ID_LIMIT),
                                field("icon", "표시 아이템 ID (예: minecraft:note_block)", draft.icon(), ICON_LIMIT)
                        ))
                        .build())
                .type(DialogType.confirmation(
                        ActionButton.builder(Component.text("등록", NamedTextColor.GREEN))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (page.driver.equals(audience) && response != null) {
                                        Draft submitted = Draft.fromResponse(response);
                                        Bukkit.getScheduler().runTask(plugin, () -> submit(page, submitted));
                                    }
                                }, FORM_CALLBACK)).build(),
                        ActionButton.builder(Component.text("목록으로"))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (page.driver.equals(audience)) {
                                        Bukkit.getScheduler().runTask(plugin,
                                                () -> open(page.driver, page.session, page.index));
                                    }
                                }, FORM_CALLBACK)).build()
                )));
        page.driver.showDialog(dialog);
    }

    private void submit(SoundPage page, Draft draft) {
        Player driver = page.driver;
        if (!driver.isOp() || !loaded || plugin.activeSession(driver) != page.session) {
            return;
        }
        Broadcast broadcast;
        try {
            broadcast = draft.toBroadcast();
        } catch (IllegalArgumentException ex) {
            openForm(page, draft, ex.getMessage());
            return;
        }
        List<Broadcast> updated = new ArrayList<>(broadcasts);
        updated.add(broadcast);
        try {
            save(updated);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "Could not save " + file, ex);
            openForm(page, draft, "목록을 저장하지 못했습니다. 서버 로그를 확인하세요.");
            return;
        }
        broadcasts.add(broadcast);
        driver.sendMessage(Component.text("안내방송을 등록했습니다. " + broadcast.name(), NamedTextColor.GREEN));
        open(driver, page.session, (broadcasts.size() - 1) / PAGE_SIZE);
    }

    private void save(List<Broadcast> updated) throws IOException {
        YamlConfiguration config = new YamlConfiguration();
        config.set("sounds", updated.stream().map(broadcast -> Map.of(
                "name", broadcast.name(),
                "sound", broadcast.sound().toString(),
                "icon", broadcast.icon().getKey().toString()
        )).toList());
        Files.createDirectories(file.getParent());
        Path pending = Files.createTempFile(file.getParent(), "announcements-", ".tmp");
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
    }

    private void play(Player driver, MinecartGroup group, Broadcast broadcast) {
        float volume = (float) plugin.getConfig().getDouble("announcement.volume", 1.0);
        float pitch = (float) plugin.getConfig().getDouble("announcement.pitch", 1.0);
        String sound = broadcast.sound().toString();
        for (MinecartMember<?> cart : group) {
            for (Entity passenger : cart.getEntity().getEntity().getPassengers()) {
                if (passenger instanceof Player listener) {
                    listener.playSound(listener.getLocation(), sound, SoundCategory.VOICE, volume, pitch);
                }
            }
        }
        driver.sendActionBar(Component.text("안내방송 재생 · " + broadcast.name(), NamedTextColor.LIGHT_PURPLE));
    }

    private static DialogInput field(String key, String label, String initial, int limit) {
        return DialogInput.text(key, Component.text(label)).width(280)
                .initial(initial.substring(0, Math.min(initial.length(), limit))).maxLength(limit).build();
    }

    private static ItemStack menuItem(Material material, String name, NamedTextColor color, String... lines) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(lines).stream()
                .map(line -> Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                .toList());
        item.setItemMeta(meta);
        return item;
    }

    private record Broadcast(String name, NamespacedKey sound, Material icon) {}

    private record Draft(String name, String sound, String icon) {
        static Draft fromResponse(DialogResponseView response) {
            return new Draft(Objects.toString(response.getText("name"), ""),
                    Objects.toString(response.getText("sound"), ""),
                    Objects.toString(response.getText("icon"), ""));
        }

        Broadcast toBroadcast() {
            String label = name.strip();
            if (label.isEmpty() || label.length() > NAME_LIMIT || label.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("표시 이름은 1~64자로 입력하세요.");
            }
            NamespacedKey soundKey = sound.length() <= ID_LIMIT ? NamespacedKey.fromString(sound.strip()) : null;
            if (soundKey == null) {
                throw new IllegalArgumentException("사운드 ID를 확인하세요. 예: train.open 또는 mypack:train.open");
            }
            NamespacedKey iconKey = icon.length() <= ICON_LIMIT
                    ? NamespacedKey.fromString(icon.strip().toLowerCase(Locale.ROOT)) : null;
            Material material = iconKey != null && NamespacedKey.MINECRAFT.equals(iconKey.getNamespace())
                    ? Material.getMaterial(iconKey.getKey().toUpperCase(Locale.ROOT)) : null;
            if (material == null || material.isAir() || !material.isItem()) {
                throw new IllegalArgumentException("유효한 아이템 ID를 입력하세요. 예: minecraft:note_block");
            }
            return new Broadcast(label, soundKey, material);
        }
    }

    private static final class SoundPage implements InventoryHolder {
        final Player driver;
        final TraincartsManualPlugin.Session session;
        final int index;
        final int pageCount;
        final List<Broadcast> entries;
        final Inventory inventory;

        SoundPage(Player driver, TraincartsManualPlugin.Session session, int index, int pageCount, List<Broadcast> entries) {
            this.driver = driver;
            this.session = session;
            this.index = index;
            this.pageCount = pageCount;
            this.entries = entries;
            inventory = Bukkit.createInventory(this, 54, Component.text("안내방송 선택 · " + (index + 1) + "/" + pageCount));
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
