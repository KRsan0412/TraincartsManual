package local.traincartsmanual;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.logging.Level;

final class DoorSettingsMenu {
    static final String PERMISSION = "traincartsmanual.settings";
    private static final int NAME_LIMIT = 128;
    private static final String SEPARATE = "separate";
    private static final String REVERSE = "reverse";
    private final TraincartsManualPlugin plugin;

    DoorSettingsMenu(TraincartsManualPlugin plugin) {
        this.plugin = plugin;
    }

    void open(Player player, DoorChannel door, Runnable back) {
        if (player.hasPermission(PERMISSION)) {
            player.closeInventory();
            var config = plugin.getConfig();
            open(player, door, door.opening(config), door.closing(config), door.reversesToClose(config), back, null);
        }
    }

    private void open(Player player, DoorChannel door, String opening, String closing,
                      boolean reverse, Runnable back, String error) {
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(Component.text("문 " + door.number + " 애니메이션 설정"))
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(error == null
                                ? Component.text("역재생을 선택하면 문을 닫을 때 열림 애니메이션이 속도 -1로 재생됩니다.")
                                : Component.text(error, NamedTextColor.RED))))
                        .inputs(List.of(
                                nameField("opening", "문 열림 애니메이션", opening),
                                DialogInput.singleOption("closing_mode", Component.text("문 닫기 방식"), List.of(
                                        OptionEntry.create(SEPARATE, Component.text("별도 닫힘 애니메이션"), !reverse),
                                        OptionEntry.create(REVERSE, Component.text("열림 애니메이션 역재생"), reverse)
                                )).width(280).build(),
                                nameField("closing", "문 닫힘 애니메이션 (별도 설정 시)", closing)
                        ))
                        .build())
                .type(DialogType.confirmation(
                        ActionButton.builder(Component.text("저장", NamedTextColor.GREEN))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (player.equals(audience) && response != null) {
                                        String openName = response.getText("opening");
                                        String closeName = response.getText("closing");
                                        String mode = response.getText("closing_mode");
                                        Bukkit.getScheduler().runTask(plugin, () -> save(player, door, openName, closeName, mode, back));
                                    }
                                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build()))
                                .build(),
                        ActionButton.builder(Component.text("뒤로"))
                                .action(DialogAction.customClick((response, audience) -> {
                                    if (player.equals(audience)) {
                                        Bukkit.getScheduler().runTask(plugin, () -> {
                                            if (player.isOnline()) {
                                                back.run();
                                            }
                                        });
                                    }
                                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build()))
                                .build()
                )));
        player.showDialog(dialog);
    }

    private void save(Player player, DoorChannel door, String opening, String closing, String mode, Runnable back) {
        if (!player.isOnline() || !player.hasPermission(PERMISSION)) {
            return;
        }
        String openName = opening == null ? "" : opening.strip();
        String closeName = closing == null ? "" : closing.strip();
        var config = plugin.getConfig();
        boolean oldReverse = door.reversesToClose(config);
        boolean reverse = REVERSE.equals(mode);
        if (!reverse && !SEPARATE.equals(mode)) {
            open(player, door, openName, closeName, oldReverse, back, "문 닫기 방식을 선택하세요.");
            return;
        }
        if (!validName(openName)) {
            open(player, door, openName, closeName, reverse, back, "문 열림 이름을 1~128자로 입력하세요.");
            return;
        }
        if (!reverse && !validName(closeName)) {
            open(player, door, openName, closeName, false, back, "문 닫힘 이름을 1~128자로 입력하세요.");
            return;
        }
        String oldOpening = config.getString(door.openKey);
        String oldClosing = config.getString(door.closeKey);
        config.set(door.openKey, openName);
        if (!reverse) {
            config.set(door.closeKey, closeName);
        }
        config.set(door.reverseKey, reverse);
        try {
            config.save(new File(plugin.getDataFolder(), "config.yml"));
        } catch (IOException ex) {
            config.set(door.openKey, oldOpening);
            config.set(door.closeKey, oldClosing);
            config.set(door.reverseKey, oldReverse);
            plugin.getLogger().log(Level.SEVERE, "Could not save door animation settings", ex);
            open(player, door, openName, closeName, reverse, back, "설정을 저장하지 못했습니다. 서버 로그를 확인하세요.");
            return;
        }
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
        player.sendMessage(Component.text("문 " + door.number + " 애니메이션 설정을 저장했습니다.", NamedTextColor.GREEN));
        back.run();
    }

    private static DialogInput nameField(String key, String label, String value) {
        return DialogInput.text(key, Component.text(label)).width(280).maxLength(NAME_LIMIT)
                .initial(value.substring(0, Math.min(value.length(), NAME_LIMIT))).build();
    }

    private static boolean validName(String name) {
        return !name.isBlank() && name.length() <= NAME_LIMIT && name.codePoints().noneMatch(Character::isISOControl);
    }
}
