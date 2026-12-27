package local.traincartsmanual;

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
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class NavigationUi implements Listener {
    static final int PAGE_SIZE = 45;
    private static final ClickCallback.Options CALLBACK =
            ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();
    private final JavaPlugin plugin;

    NavigationUi(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    static int pageIndex(int rows, int index) {
        return Math.clamp(index, 0, pageCount(rows) - 1);
    }

    private static int pageCount(int rows) {
        return Math.max(1, (rows + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    static Page page(Player player, String title, int count, int index, IntConsumer load, Runnable back) {
        Page page = new Page(player, 54, title + " · " + (index + 1) + "/" + pageCount(count));
        if (index > 0) {
            page.button(45, Material.ARROW, "이전 페이지", () -> load.accept(index - 1));
        }
        if (index + 1 < pageCount(count)) {
            page.button(46, Material.ARROW, "다음 페이지", () -> load.accept(index + 1));
        }
        if (back != null) {
            page.button(53, Material.BARRIER, "뒤로", back);
        }
        return page;
    }

    void confirm(Player player, String target, Runnable yes, Runnable back) {
        Page page = new Page(player, 27, "삭제 확인");
        page.info(4, Material.PAPER, target);
        page.button(11, Material.LIME_STAINED_GLASS_PANE, "삭제", yes);
        page.button(15, Material.BARRIER, "취소", back);
        page.show();
    }

    void form(Player player, String title, String help, List<Field> fields,
              Consumer<Map<String, String>> submit, Runnable back) {
        form(player, title, help, fields, submit, back, null);
    }

    private void form(Player player, String title, String help, List<Field> fields,
                      Consumer<Map<String, String>> submit, Runnable back, String error) {
        player.closeInventory();
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(Component.text(title)).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(error == null ? Component.text(help)
                                : Component.text(error, NamedTextColor.RED))))
                        .inputs(fields.stream().map(Field::input).toList())
                        .build())
                .type(DialogType.confirmation(
                        ActionButton.builder(Component.text("저장", NamedTextColor.GREEN))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (player.equals(audience) && response != null) {
                                        Map<String, String> values = new LinkedHashMap<>();
                                        for (Field field : fields) {
                                            values.put(field.key(), Objects.toString(response.getText(field.key()), "").strip());
                                        }
                                        later(player, () -> {
                                            try {
                                                for (Field field : fields) {
                                                    String value = values.get(field.key());
                                                    if (value.length() > field.max()
                                                            || value.codePoints().anyMatch(Character::isISOControl)) {
                                                        throw new IllegalArgumentException(field.label() + " 입력을 확인하세요.");
                                                    }
                                                }
                                                submit.accept(values);
                                            } catch (IllegalArgumentException ex) {
                                                List<Field> retry = fields.stream().map(field -> new Field(
                                                        field.key(), field.label(), values.get(field.key()), field.max())).toList();
                                                form(player, title, help, retry, submit, back, ex.getMessage());
                                            }
                                        });
                                    }
                                }, CALLBACK)).build(),
                        ActionButton.builder(Component.text("뒤로"))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (player.equals(audience)) {
                                        later(player, back);
                                    }
                                }, CALLBACK)).build()
                )));
        player.showDialog(dialog);
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Page page)) {
            return;
        }
        boolean cancelled = event.isCancelled();
        event.setCancelled(true);
        Runnable action = page.actions.get(event.getRawSlot());
        if (!cancelled && action != null && event.getClick() == ClickType.LEFT && page.player.equals(event.getWhoClicked())) {
            later(page.player, () -> {
                if (page.isOpen()) {
                    try {
                        action.run();
                    } catch (IllegalArgumentException ex) {
                        message(page.player, ex.getMessage(), NamedTextColor.RED);
                    }
                }
            });
        }
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Page) {
            event.setCancelled(true);
        }
    }

    private void later(Player player, Runnable action) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                action.run();
            }
        });
    }

    static void message(Player player, String text, NamedTextColor color) {
        player.sendMessage(Component.text(text, color));
    }

    record Field(String key, String label, String value, int max) {
        DialogInput input() {
            return DialogInput.text(key, Component.text(label)).width(280).maxLength(max)
                    .initial(value.substring(0, Math.min(max, value.length()))).build();
        }
    }

    static final class Page implements InventoryHolder {
        private final Player player;
        private final Inventory inventory;
        private final Map<Integer, Runnable> actions = new HashMap<>();

        Page(Player player, int size, String title) {
            this.player = player;
            inventory = Bukkit.createInventory(this, size, Component.text(title));
        }

        void info(int slot, Material icon, String title, String... lore) {
            ItemStack item = new ItemStack(icon);
            var meta = item.getItemMeta();
            meta.displayName(Component.text(title, NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            meta.lore(Arrays.stream(lore).map(line -> Component.text(line, NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)).toList());
            item.setItemMeta(meta);
            inventory.setItem(slot, item);
        }

        void button(int slot, Material icon, String title, Runnable action, String... lore) {
            info(slot, icon, title, lore);
            actions.put(slot, action);
        }

        boolean isOpen() {
            return player.getOpenInventory().getTopInventory().getHolder() == this;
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
