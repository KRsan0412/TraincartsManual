package local.traincartsmanual;

import org.bukkit.configuration.ConfigurationSection;

enum DoorChannel {
    ONE(1, "animations.", "doors_open", "doors_close"),
    TWO(2, "animations.door-2.", "doors_open_2", "doors_close_2");

    final int number;
    final String openKey;
    final String closeKey;
    final String reverseKey;
    private final String defaultOpen;
    private final String defaultClose;

    DoorChannel(int number, String prefix, String defaultOpen, String defaultClose) {
        this.number = number;
        openKey = prefix + "doors-open";
        closeKey = prefix + "doors-close";
        reverseKey = prefix + "reverse-open-to-close";
        this.defaultOpen = defaultOpen;
        this.defaultClose = defaultClose;
    }

    String opening(ConfigurationSection config) {
        return config.getString(openKey, defaultOpen);
    }

    String closing(ConfigurationSection config) {
        return config.getString(closeKey, defaultClose);
    }

    boolean reversesToClose(ConfigurationSection config) {
        return config.getBoolean(reverseKey);
    }
}
