package local.traincartsmanual;

import com.bergerkiller.bukkit.common.wrappers.HumanHand;
import com.bergerkiller.bukkit.tc.attachments.animation.AnimationOptions;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.MinecartMemberStore;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.events.attachment.AttachmentInteractEvent;
import com.bergerkiller.bukkit.tc.events.seat.MemberSeatEnterEvent;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

public final class TraincartsManualPlugin extends JavaPlugin implements Listener {
    private static final int HOTBAR_SIZE = 9;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<MinecartGroup, Session> trainSessions = new IdentityHashMap<>();
    private final Set<TrainProperties> suspendedNativeSteering = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<MinecartGroup, EnumSet<DoorChannel>> openDoors = new WeakHashMap<>();
    private NamespacedKey controlKey;
    private BukkitTask ticker;
    private AnnouncementMenu announcementMenu;
    private StationCatalog stationCatalog;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (TrainThrottle.updatePowerDefaults(getConfig())) {
            getConfig().options().copyDefaults(true);
            saveConfig();
        }
        controlKey = new NamespacedKey(this, "control");
        announcementMenu = new AnnouncementMenu(this);
        stationCatalog = new StationCatalog(this);
        SubwayNavigation navigation = new SubwayNavigation(this, stationCatalog);
        for (String command : List.of("tcmnav", "tcmnavedit", "tcmnavstart", "tcmnavstop")) {
            Objects.requireNonNull(getCommand(command)).setExecutor(navigation);
        }
        TrainSettingsMenu settings = new TrainSettingsMenu(this, stationCatalog, navigation);
        Objects.requireNonNull(getCommand("tcm")).setExecutor(settings);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(announcementMenu, this);
        Bukkit.getPluginManager().registerEvents(settings, this);
        ticker = Bukkit.getScheduler().runTaskTimer(this, this::updateSessions, 1L, 1L);
    }

    @Override
    public void onDisable() {
        if (ticker != null) {
            ticker.cancel();
        }
        for (Session session : new ArrayList<>(sessions.values())) {
            restoreHotbar(session);
        }
        restoreNativeSteering(Set.of());
    }

    static final class Session {
        final MinecartGroup group;
        private final Player driver;
        private final MinecartMember<?> cab;
        private final ItemStack[] hotbar = new ItemStack[HOTBAR_SIZE];
        private final BossBar bar = Bukkit.createBossBar("", BarColor.GREEN, BarStyle.SEGMENTED_10);
        private final TrainThrottle throttle = new TrainThrottle();
        private boolean manual;
        private int lastRightClickTick = Integer.MIN_VALUE;

        private Session(Player driver, MinecartMember<?> cab) {
            this.driver = driver;
            this.cab = cab;
            group = cab.getGroup();
        }
    }

    private enum Control {
        MODE(0, Material.LEVER, "§e자동 운전"),
        FORWARD(1, Material.LIME_DYE, "§a전진 · 기어 올리기"),
        BACKWARD(2, Material.ORANGE_DYE, "§6후진 · 기어 내리기"),
        DOOR_ONE(6, Material.OAK_DOOR, "§b문 여닫기 1"),
        DOOR_TWO(7, Material.IRON_DOOR, "§b문 여닫기 2"),
        ANNOUNCEMENT(8, Material.NOTE_BLOCK, "§d안내방송");

        final int slot;
        final Material material;
        final String label;

        Control(int slot, Material material, String label) {
            this.slot = slot;
            this.material = material;
            this.label = label;
        }
    }

    private void updateSessions() {
        Set<TrainProperties> occupiedTrains = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Player player : Bukkit.getOnlinePlayers()) {
            Session session = sessions.get(player.getUniqueId());
            MinecartMember<?> mounted = mountedCart(player);
            if (mounted != null) {
                TrainProperties train = mounted.getGroup().getProperties();
                occupiedTrains.add(train);
                suspendNativeSteering(train);
            }
            MinecartMember<?> cab = eligibleCab(player, mounted);
            if (session != null && !isCurrentCab(session, cab)) {
                restoreHotbar(session);
                session = null;
            }
            if (cab == null) {
                continue;
            }
            if (session == null) {
                if (trainSessions.containsKey(cab.getGroup())) {
                    continue;
                }
                session = beginSession(player, cab);
            }
            if (session.manual) {
                ManualSignControl.releaseStation(session.group);
                session.throttle.tick(cab, getConfig());
            }
            updateBar(session);
        }
        restoreNativeSteering(occupiedTrains);
    }

    private static MinecartMember<?> mountedCart(Player player) {
        Entity vehicle = player.getVehicle();
        if (vehicle == null || !vehicle.getPassengers().contains(player)) {
            return null;
        }
        MinecartMember<?> member = MinecartMemberStore.getFromEntity(vehicle);
        if (member == null || member.isUnloaded() || !member.getEntity().getEntity().equals(vehicle)) {
            return null;
        }
        return member;
    }

    private static MinecartMember<?> eligibleCab(Player player, MinecartMember<?> member) {
        if (member == null || !player.isOnline() || player.isDead()
                || (!player.isOp() && !player.hasPermission("traincartsmanual.drive"))) {
            return null;
        }
        MinecartGroup group = member.getGroup();
        return isLoaded(group) && CabSeats.canDriveFrom(player, member, group) ? member : null;
    }

    private static boolean isLoaded(MinecartGroup group) {
        return !group.isUnloaded() && !group.isEmpty() && group.isValid();
    }

    private boolean isCurrentCab(Session session, MinecartMember<?> cab) {
        return cab != null && cab == session.cab && cab.getGroup() == session.group;
    }

    Session activeSession(Player player) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && isCurrentCab(session, eligibleCab(player, mountedCart(player))) ? session : null;
    }

    private Session beginSession(Player player, MinecartMember<?> cab) {
        Session session = new Session(player, cab);
        PlayerInventory inventory = player.getInventory();
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            ItemStack item = inventory.getItem(slot);
            session.hotbar[slot] = item == null || controlOf(item) != null ? null : item.clone();
            inventory.setItem(slot, null);
        }
        sessions.put(player.getUniqueId(), session);
        trainSessions.put(session.group, session);
        if (suspendedNativeSteering.contains(session.group.getProperties())) {
            enterManual(session);
        }
        for (Control control : Control.values()) {
            installControl(session, control);
        }
        session.bar.addPlayer(player);
        notifyMode(session);
        return session;
    }

    private void enterManual(Session session) {
        session.manual = true;
        session.throttle.reset();
        ManualSignControl.releaseStation(session.group);
    }

    private void leaveManual(Session session) {
        session.manual = false;
        session.throttle.reset();
    }

    private void suspendNativeSteering(TrainProperties train) {
        // TrainCarts' native steering accepts keyboard input from every passenger in the train.
        if (train.isManualMovementAllowed()) {
            suspendedNativeSteering.add(train);
            train.setManualMovementAllowed(false);
        }
    }

    private void restoreNativeSteering(Set<TrainProperties> occupiedTrains) {
        var iterator = suspendedNativeSteering.iterator();
        while (iterator.hasNext()) {
            TrainProperties train = iterator.next();
            if (occupiedTrains.contains(train)) {
                continue;
            }
            iterator.remove();
            if (!train.isRemoved()) {
                train.setManualMovementAllowed(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player) {
            MinecartMember<?> member = MinecartMemberStore.getFromEntity(event.getVehicle());
            if (member != null) {
                suspendNativeSteering(member.getGroup().getProperties());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSeatEnter(MemberSeatEnterEvent event) {
        if (event.isPlayer() && !event.getMember().isUnloaded()) {
            suspendNativeSteering(event.getMember().getGroup().getProperties());
        }
    }

    private void releaseSession(Session session) {
        sessions.remove(session.driver.getUniqueId(), session);
        trainSessions.remove(session.group, session);
        session.bar.removeAll();
        if (session.manual) {
            if (isLoaded(session.group) && !session.group.getActions().isMovementControlled()) {
                session.group.stop(false);
            }
            leaveManual(session);
        }
    }

    private void restoreHotbar(Session session) {
        releaseSession(session);
        announcementMenu.close(session.driver);
        PlayerInventory inventory = session.driver.getInventory();
        List<ItemStack> acquired = new ArrayList<>();
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item != null && !item.getType().isAir() && controlOf(item) == null) {
                acquired.add(item);
            }
            inventory.setItem(slot, session.hotbar[slot]);
        }
        if (!acquired.isEmpty()) {
            for (ItemStack overflow : inventory.addItem(acquired.toArray(ItemStack[]::new)).values()) {
                session.driver.getWorld().dropItemNaturally(session.driver.getLocation(), overflow);
            }
        }
    }

    private void updateBar(Session session) {
        double speed = 0;
        for (MinecartMember<?> cart : session.group) {
            speed = Math.max(speed, cart.getRealSpeed());
        }
        TrainProperties properties = session.group.getProperties();
        double limit = properties.getSpeedLimit();
        double progress = limit > 0 ? Math.clamp(speed / limit, 0.0, 1.0) : 0;
        session.bar.setProgress(progress);
        String title = String.format(Locale.ROOT, "§a%.2f §7/ §e%.2f §7b/t §8| §f%s §8| §b기어 %s",
                speed, limit, session.manual ? "수동" : "자동", session.throttle.displayLabel());
        String destination = upcomingDestination(properties);
        if (!destination.isBlank()) {
            title += " §8| §d다음 역 §f" + stationCatalog.destinationName(destination);
        }
        session.bar.setTitle(title);
    }

    private String upcomingDestination(TrainProperties properties) {
        String destination = properties.getDestination();
        if (destination != null && !destination.isBlank()) {
            return destination;
        }
        List<String> route = properties.getDestinationRoute();
        if (route.isEmpty()) {
            return "";
        }
        int index = properties.getCurrentRouteDestinationIndex();
        return route.get(index >= 0 && index < route.size() ? index : 0);
    }

    private void installControl(Session session, Control control) {
        ItemStack item = new ItemStack(control.material);
        var meta = item.getItemMeta();
        meta.setDisplayName(control == Control.MODE && session.manual ? "§a수동 운전" : control.label);
        meta.setLore(List.of("§7우클릭 · 왼손 전환 (기본 F) · 버리기 (기본 Q)"));
        meta.getPersistentDataContainer().set(controlKey, PersistentDataType.STRING, control.name());
        item.setItemMeta(meta);
        session.driver.getInventory().setItem(control.slot, item);
    }

    private void queueControl(Player driver, Control control, boolean rightClick) {
        Session session = activeSession(driver);
        if (session == null) {
            return;
        }
        if (rightClick) {
            int tick = Bukkit.getCurrentTick();
            // One click can dispatch multiple entity or item interaction events.
            if (session.lastRightClickTick == tick) {
                return;
            }
            session.lastRightClickTick = tick;
        }
        // Paper restores cancelled drop items after the drop event returns.
        Vector look = driver.getEyeLocation().getDirection();
        Bukkit.getScheduler().runTask(this, () -> {
            if (activeSession(driver) != session) {
                return;
            }
            boolean activated = switch (control) {
                case MODE -> {
                    if (session.manual) {
                        leaveManual(session);
                        ManualSignControl.resumeStations(session.group);
                    } else {
                        enterManual(session);
                    }
                    installControl(session, Control.MODE);
                    notifyMode(session);
                    yield true;
                }
                case FORWARD -> shift(session, 1, look);
                case BACKWARD -> shift(session, -1, look);
                case DOOR_ONE -> toggleDoor(session, DoorChannel.ONE);
                case DOOR_TWO -> toggleDoor(session, DoorChannel.TWO);
                case ANNOUNCEMENT -> {
                    announcementMenu.open(driver, session);
                    yield true;
                }
            };
            if (activated) {
                driver.playSound(driver.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
                updateBar(session);
            }
        });
    }

    private boolean shift(Session session, int step, Vector look) {
        if (!session.manual) {
            session.driver.sendActionBar(Component.text("수동 운전 모드로 전환하세요.", NamedTextColor.YELLOW));
            return false;
        }
        return session.throttle.shift(step, session.cab, look);
    }

    private boolean toggleDoor(Session session, DoorChannel door) {
        EnumSet<DoorChannel> doors = openDoors.get(session.group);
        boolean opening = doors == null || !doors.contains(door);
        var config = getConfig();
        boolean reverse = !opening && door.reversesToClose(config);
        String animation = opening || reverse ? door.opening(config) : door.closing(config);
        AnimationOptions options = new AnimationOptions(animation);
        if (reverse) {
            options.setSpeed(-1.0);
        }
        if (!session.group.playNamedAnimation(options)) {
            session.driver.sendActionBar(Component.text(
                    "이 열차에서 문 " + door.number + " 애니메이션을 찾지 못했습니다. " + animation, NamedTextColor.RED));
            return false;
        }
        if (opening) {
            openDoors.computeIfAbsent(session.group, group -> EnumSet.noneOf(DoorChannel.class)).add(door);
        } else {
            doors.remove(door);
            if (doors.isEmpty()) {
                openDoors.remove(session.group);
            }
        }
        return true;
    }

    private void notifyMode(Session session) {
        String key = session.manual ? "messages.manual" : "messages.automatic";
        session.driver.sendMessage(ChatColor.translateAlternateColorCodes('&', getConfig().getString(key, "")));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTrainSign(SignActionEvent event) {
        if (trainSessions.isEmpty() || !ManualSignControl.controlsLocalMotion(event)) {
            return;
        }
        Session session = trainSessions.get(event.getGroup());
        if (session != null && session.manual && activeSession(session.driver) == session) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        Player driver = event.getPlayer();
        Control control = controlOf(driver.getInventory().getItemInMainHand());
        if (control != null || controlOf(driver.getInventory().getItemInOffHand()) != null) {
            event.setCancelled(true);
            if (control != null) {
                queueControl(driver, control, false);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        Control control = controlOf(event.getItemDrop().getItemStack());
        if (control != null) {
            event.setCancelled(true);
            queueControl(event.getPlayer(), control, false);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        Control control = controlOf(event.getItem());
        if (control == null) {
            return;
        }
        // Paper may mark a right click in air cancelled when the held item has no vanilla use.
        boolean rightClick = event.getAction() == Action.RIGHT_CLICK_AIR
                || (event.getAction() == Action.RIGHT_CLICK_BLOCK && !event.isCancelled());
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND && rightClick) {
            queueControl(event.getPlayer(), control, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player driver = event.getPlayer();
        Control control = controlOf(driver.getInventory().getItemInMainHand());
        if (event.getHand() == EquipmentSlot.HAND && control != null) {
            event.setCancelled(true);
            queueControl(driver, control, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractAttachment(AttachmentInteractEvent event) {
        Player driver = event.getPlayer();
        if (!event.isInteract() || event.getHand() != HumanHand.getMainHand(driver)) {
            return;
        }
        Control control = controlOf(driver.getInventory().getItemInMainHand());
        if (control != null) {
            event.setCancelled(true);
            queueControl(driver, control, true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Session session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) {
            restoreHotbar(session);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Session session = sessions.get(event.getEntity().getUniqueId());
        if (session == null) {
            return;
        }
        event.getDrops().removeIf(item -> controlOf(item) != null);
        if (event.getKeepInventory()) {
            restoreHotbar(session);
            return;
        }
        releaseSession(session);
        for (ItemStack item : session.hotbar) {
            if (item != null) {
                event.getDrops().add(item);
            }
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !sessions.containsKey(player.getUniqueId())) {
            return;
        }
        boolean hotbar = player.getInventory().equals(event.getClickedInventory()) && event.getSlot() < HOTBAR_SIZE;
        if (hotbar || event.getHotbarButton() >= 0 || controlOf(event.getCurrentItem()) != null
                || controlOf(event.getCursor()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && sessions.containsKey(player.getUniqueId())
                && event.getRawSlots().stream().anyMatch(raw -> player.getInventory().equals(event.getView().getInventory(raw))
                && event.getView().convertSlot(raw) < HOTBAR_SIZE)) {
            event.setCancelled(true);
        }
    }

    private Control controlOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return null;
        }
        String key = item.getItemMeta().getPersistentDataContainer().get(controlKey, PersistentDataType.STRING);
        if (key == null) {
            return null;
        }
        try {
            return Control.valueOf(key.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
