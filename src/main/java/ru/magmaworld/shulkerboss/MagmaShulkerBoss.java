package ru.magmaworld.shulkerboss;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class MagmaShulkerBoss extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private File lootFile;
    private FileConfiguration lootConfig;
    private File buildsFile;
    private FileConfiguration buildsConfig;

    private final Map<UUID, Location> pos1Map = new HashMap<>();
    private final Map<UUID, Location> pos2Map = new HashMap<>();
    private final Map<UUID, Location> centerMap = new HashMap<>();

    private Location shulkerLoc;
    private String activeRarity;
    private Material activeShulkerMat;
    private int currentDurability;
    private int maxDurability;
    private boolean unlocked = false;
    private int secondsLeft = 0;
    private UUID bossUuid;
    private UUID hologramUuid;
    private Inventory secretInventory;
    private final Map<Integer, ItemStack> realLootMap = new HashMap<>();
    private final Map<UUID, Long> clickCooldowns = new HashMap<>();
    private final Map<UUID, Long> hitCooldowns = new HashMap<>();
    private final Map<Location, BlockData> backupBlocks = new LinkedHashMap<>();
    private final Set<UUID> regionTestMode = new HashSet<>();

    private NamespacedKey bossKey;
    private NamespacedKey holoKey;
    private NamespacedKey secretSlotKey;
        @Override
    public void onEnable() {
        saveDefaultConfig();
        setupFiles();
        bossKey = new NamespacedKey(this, "msb_boss");
        holoKey = new NamespacedKey(this, "msb_holo");
        secretSlotKey = new NamespacedKey(this, "msb_slot");

        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("msb")).setExecutor(this);
        Objects.requireNonNull(getCommand("msb")).setTabCompleter(this);

        startBossAiTask();
        startEventTimerTask();
    }

    @Override
    public void onDisable() {
        cleanupEvent();
    }

    private void setupFiles() {
        lootFile = new File(getDataFolder(), "loot.yml");
        if (!lootFile.exists()) {
            try { lootFile.createNewFile(); } catch (IOException e) { e.printStackTrace(); }
        }
        lootConfig = YamlConfiguration.loadConfiguration(lootFile);

        buildsFile = new File(getDataFolder(), "builds.yml");
        if (!buildsFile.exists()) {
            try { buildsFile.createNewFile(); } catch (IOException e) { e.printStackTrace(); }
        }
        buildsConfig = YamlConfiguration.loadConfiguration(buildsFile);
    }

    private Component color(String text) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(text);
    }

    private boolean isInEventRegion(Location loc) {
        if (shulkerLoc == null || loc == null || loc.getWorld() == null) return false;
        if (!loc.getWorld().equals(shulkerLoc.getWorld())) return false;
        int dx = Math.abs(loc.getBlockX() - shulkerLoc.getBlockX());
        int dz = Math.abs(loc.getBlockZ() - shulkerLoc.getBlockZ());
        return dx <= 25 && dz <= 25;
    }

    private boolean canBypassRegion(Player player) {
        if (regionTestMode.contains(player.getUniqueId())) return false;
        return player.hasPermission("magmashulker.admin");
    }

    private void startEventTimerTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (shulkerLoc == null) return;

                if (secondsLeft > 0) {
                    secondsLeft--;
                    updateHologram();
                } else {
                    if (!unlocked) {
                        Bukkit.broadcast(color("&6&l[MagmaWorld] &cНикто не успел сломать шалкер за 10 минут! Ивент окончен."));
                    } else {
                        Bukkit.broadcast(color("&6&l[MagmaWorld] &cВремя на сбор лута вышло! Шалкер исчез."));
                    }
                    cleanupEvent();
                }
            }
        }.runTaskTimer(this, 20L, 20L);
    }

    private void startBossAiTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (bossUuid == null || shulkerLoc == null) return;
                Entity ent = Bukkit.getEntity(bossUuid);
                if (!(ent instanceof WitherSkeleton skeleton) || skeleton.isDead()) return;

                if (!skeleton.hasAI()) {
                    for (Player p : skeleton.getWorld().getPlayers()) {
                        if (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE) {
                            if (p.getLocation().distanceSquared(skeleton.getLocation()) <= 256) {
                                skeleton.setAI(true);
                                skeleton.setTarget(p);
                                skeleton.getWorld().playSound(skeleton.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0f, 1.4f);
                                break;
                            }
                        }
                    }
                }
            }
        }.runTaskTimer(this, 10L, 10L);
    }

    public boolean startEvent(String rarityInput) {
        cleanupEvent();

        if (getConfig().getConfigurationSection("rarities") == null) return false;
        List<String> keys = new ArrayList<>(getConfig().getConfigurationSection("rarities").getKeys(false));
        if (keys.isEmpty()) return false;

        String rarity = (rarityInput == null || !keys.contains(rarityInput.toLowerCase()))
                ? keys.get(ThreadLocalRandom.current().nextInt(keys.size()))
                : rarityInput.toLowerCase();

        World world = Bukkit.getWorld(getConfig().getString("world", "world"));
        if (world == null) return false;

        int minR = getConfig().getInt("spawn-radius.min", 200);
        int maxR = getConfig().getInt("spawn-radius.max", 1500);

        Location loc = findSafeLocation(world, minR, maxR);
        if (loc == null) return false;

        loc.getChunk().load(true);
        loc.getChunk().addPluginChunkTicket(this);

        this.activeRarity = rarity;
        this.shulkerLoc = loc.getBlock().getLocation();
        this.maxDurability = getConfig().getInt("rarities." + rarity + ".durability", 250);
        this.currentDurability = this.maxDurability;
        this.unlocked = false;
        this.secondsLeft = getConfig().getInt("break-timeout-seconds", 600);

        pasteBuild(this.shulkerLoc, rarity);

        Material mat = Material.matchMaterial(getConfig().getString("rarities." + rarity + ".shulker-material", "SHULKER_BOX"));
        if (mat == null) mat = Material.SHULKER_BOX;
        this.activeShulkerMat = mat;

        backupBlocks.putIfAbsent(this.shulkerLoc, this.shulkerLoc.getBlock().getBlockData());
        this.shulkerLoc.getBlock().setType(mat);

        spawnHologram();

        int bx = this.shulkerLoc.getBlockX() + 2;
        int bz = this.shulkerLoc.getBlockZ() + 2;
        int by = world.getHighestBlockYAt(bx, bz) + 1;
        spawnBoss(new Location(world, bx + 0.5, by, bz + 0.5), rarity);

        prepareSecretLoot(rarity);

        String display = getConfig().getString("rarities." + rarity + ".display", rarity);
        Bukkit.broadcast(color("&6&l[MagmaWorld] &fПоявился " + display + " &fна координатах: &e"
                + this.shulkerLoc.getBlockX() + " " + this.shulkerLoc.getBlockY() + " " + this.shulkerLoc.getBlockZ() + " &7(10 мин. на взлом)"));

        return true;
    }

    private void pasteBuild(Location center, String rarity) {
        List<String> blockList = buildsConfig.getStringList(rarity);
        if (blockList.isEmpty()) {
            blockList = buildsConfig.getStringList("default");
        }
        if (blockList.isEmpty()) return;

        for (String entry : blockList) {
            String[] parts = entry.split(";", 4);
            if (parts.length < 4) continue;
            int dx = Integer.parseInt(parts[0]);
            int dy = Integer.parseInt(parts[1]);
            int dz = Integer.parseInt(parts[2]);
            BlockData data = Bukkit.createBlockData(parts[3]);

            Block target = center.clone().add(dx, dy, dz).getBlock();
            backupBlocks.putIfAbsent(target.getLocation(), target.getBlockData());
            target.setBlockData(data, false);
        }
    }

    private Location findSafeLocation(World world, int min, int max) {
        for (int i = 0; i < 40; i++) {
            int x = ThreadLocalRandom.current().nextInt(min, max + 1) * (ThreadLocalRandom.current().nextBoolean() ? 1 : -1);
            int z = ThreadLocalRandom.current().nextInt(min, max + 1) * (ThreadLocalRandom.current().nextBoolean() ? 1 : -1);
            int y = world.getHighestBlockYAt(x, z);
            Block ground = world.getBlockAt(x, y, z);
            if (ground.getType().isSolid() && !ground.isLiquid()) {
                return new Location(world, x, y + 1, z);
            }
        }
        return null;
    }
        private void spawnHologram() {
        if (shulkerLoc == null || shulkerLoc.getWorld() == null) return;

        for (Entity nearby : shulkerLoc.getWorld().getNearbyEntities(shulkerLoc, 4, 4, 4)) {
            if (nearby.getPersistentDataContainer().has(holoKey, PersistentDataType.BYTE)) {
                nearby.remove();
            }
        }

        Location holoLoc = shulkerLoc.clone().add(0.5, 1.5, 0.5);
        TextDisplay display = (TextDisplay) shulkerLoc.getWorld().spawnEntity(holoLoc, EntityType.TEXT_DISPLAY);
        display.setBillboard(Display.Billboard.CENTER);
        display.setViewRange(64.0f);
        display.setShadowed(true);
        display.getPersistentDataContainer().set(holoKey, PersistentDataType.BYTE, (byte) 1);
        this.hologramUuid = display.getUniqueId();
        updateHologram();
    }

    private String formatTime(int totalSeconds) {
        int min = totalSeconds / 60;
        int sec = totalSeconds % 60;
        return String.format("%02d:%02d", min, sec);
    }

    private void updateHologram() {
        if (shulkerLoc == null) return;
        Entity ent = (hologramUuid != null) ? Bukkit.getEntity(hologramUuid) : null;

        if (!(ent instanceof TextDisplay hologram) || !hologram.isValid()) {
            spawnHologram();
            return;
        }

        String display = getConfig().getString("rarities." + activeRarity + ".display", activeRarity);
        String timeStr = formatTime(secondsLeft);

        if (!unlocked) {
            hologram.text(color(display + "\n&fПрочность: &c" + currentDurability + "&7/&a" + maxDurability + "\n&7Исчезнет через: &e" + timeStr));
        } else {
            hologram.text(color(display + "\n&a&lОТКРЫТО! &fНажми ПКМ!\n&7Исчезнет через: &c" + timeStr));
        }
    }

    private void spawnBoss(Location loc, String rarity) {
        WitherSkeleton boss = (WitherSkeleton) loc.getWorld().spawnEntity(loc, EntityType.WITHER_SKELETON);
        String name = getConfig().getString("rarities." + rarity + ".boss-name", "&cСтраж");
        double hp = getConfig().getDouble("rarities." + rarity + ".boss-hp", 50.0);
        double scale = getConfig().getDouble("rarities." + rarity + ".boss-scale", 1.0);
        double dmg = getConfig().getDouble("rarities." + rarity + ".boss-damage", 10.0);

        boss.customName(color(name + " &c[" + (int) hp + "❤]"));
        boss.setCustomNameVisible(true);
        boss.setRemoveWhenFarAway(false);
        boss.setAI(false);

        Objects.requireNonNull(boss.getAttribute(Attribute.MAX_HEALTH)).setBaseValue(hp);
        boss.setHealth(hp);
        Objects.requireNonNull(boss.getAttribute(Attribute.SCALE)).setBaseValue(scale);
        Objects.requireNonNull(boss.getAttribute(Attribute.ATTACK_DAMAGE)).setBaseValue(dmg);

        boss.getPersistentDataContainer().set(bossKey, PersistentDataType.BYTE, (byte) 1);
        this.bossUuid = boss.getUniqueId();
    }

    private void prepareSecretLoot(String rarity) {
        realLootMap.clear();
        String display = getConfig().getString("rarities." + rarity + ".display", "Шалкер");
        secretInventory = Bukkit.createInventory(null, 27, color("&8Тайник: " + display));

        for (int i = 0; i < 27; i++) {
            ItemStack realItem = lootConfig.getItemStack(rarity + "." + i);
            if (realItem != null && realItem.getType() != Material.AIR) {
                realLootMap.put(i, realItem.clone());
                boolean isMagma = ThreadLocalRandom.current().nextBoolean();
                ItemStack mask = new ItemStack(isMagma ? Material.MAGMA_CREAM : Material.BLAZE_ROD);
                ItemMeta meta = mask.getItemMeta();
                meta.displayName(color("&6&lЗасекреченный предмет"));
                meta.lore(List.of(
                        color("&7Нажми, чтобы забрать лут!"),
                        color("&8Задержка: 0.2 сек.")
                ));
                meta.getPersistentDataContainer().set(secretSlotKey, PersistentDataType.INTEGER, i);
                mask.setItemMeta(meta);
                secretInventory.setItem(i, mask);
            }
        }
    }

    public void cleanupEvent() {
        if (shulkerLoc != null && shulkerLoc.getWorld() != null) {
            shulkerLoc.getChunk().removePluginChunkTicket(this);
            for (Entity nearby : shulkerLoc.getWorld().getNearbyEntities(shulkerLoc, 5, 5, 5)) {
                if (nearby.getPersistentDataContainer().has(holoKey, PersistentDataType.BYTE)) {
                    nearby.remove();
                }
            }
        }

        if (!backupBlocks.isEmpty()) {
            List<Location> locs = new ArrayList<>(backupBlocks.keySet());
            Collections.reverse(locs);
            for (Location loc : locs) {
                loc.getBlock().setBlockData(backupBlocks.get(loc), false);
            }
            backupBlocks.clear();
        }
        shulkerLoc = null;
        secondsLeft = 0;

        if (hologramUuid != null) {
            Entity ent = Bukkit.getEntity(hologramUuid);
            if (ent != null) ent.remove();
            hologramUuid = null;
        }
        if (bossUuid != null) {
            Entity ent = Bukkit.getEntity(bossUuid);
            if (ent != null) ent.remove();
            bossUuid = null;
        }
        realLootMap.clear();
        unlocked = false;
    }

    private void handleShulkerHit(Player player) {
        if (shulkerLoc == null) return;

        if (unlocked) {
            player.sendActionBar(color("&aШалкер уже сломан! Нажми по нему ПКМ, чтобы забрать лут."));
            return;
        }

        long now = System.currentTimeMillis();
        long lastHit = hitCooldowns.getOrDefault(player.getUniqueId(), 0L);
        if (now - lastHit < 150L) return;
        hitCooldowns.put(player.getUniqueId(), now);

        currentDurability--;
        shulkerLoc.getWorld().playSound(shulkerLoc, Sound.BLOCK_ANVIL_LAND, 0.4f, 1.8f);
        shulkerLoc.getWorld().spawnParticle(Particle.FLAME, shulkerLoc.clone().add(0.5, 0.5, 0.5), 8, 0.3, 0.3, 0.3, 0.02);

        if (currentDurability <= 0) {
            currentDurability = 0;
            unlocked = true;
            secondsLeft = getConfig().getInt("open-timeout-seconds", 300);
            shulkerLoc.getWorld().playSound(shulkerLoc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.2f);
            Bukkit.broadcast(color("&6&l[MagmaWorld] &e" + player.getName() + " &fвзломал шалкер! Он исчезнет через &e5 минут&f!"));
        } else {
            player.sendActionBar(color("&6Прочность шалкера: &c" + currentDurability + "&7/&a" + maxDurability));
        }

        updateHologram();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockBreak(BlockBreakEvent event) {
        if (shulkerLoc == null) return;
        Location blockLoc = event.getBlock().getLocation();

        if (blockLoc.equals(shulkerLoc)) {
            event.setCancelled(true);
            event.setDropItems(false);
            handleShulkerHit(event.getPlayer());
            return;
        }

        if (isInEventRegion(blockLoc) && !canBypassRegion(event.getPlayer())) {
            event.setCancelled(true);
            event.setDropItems(false);
            event.getPlayer().sendActionBar(color("&cТерритория ивента защищена (50x50)!"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (shulkerLoc != null && isInEventRegion(event.getBlock().getLocation()) && !canBypassRegion(event.getPlayer())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(color("&cНельзя строить в зоне ивента (50x50)!"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (shulkerLoc != null && isInEventRegion(event.getBlock().getLocation()) && !canBypassRegion(event.getPlayer())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(color("&cНельзя разливать жидкости в зоне ивента (50x50)!"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (shulkerLoc != null && isInEventRegion(event.getBlock().getLocation()) && !canBypassRegion(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (shulkerLoc == null) return;
        if (isInEventRegion(event.getBlock().getLocation())) {
            event.setCancelled(true);
            return;
        }
        for (Block b : event.getBlocks()) {
            if (isInEventRegion(b.getLocation()) || isInEventRegion(b.getRelative(event.getDirection()).getLocation())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (shulkerLoc == null) return;
        if (isInEventRegion(event.getBlock().getLocation())) {
            event.setCancelled(true);
            return;
        }
        for (Block b : event.getBlocks()) {
            if (isInEventRegion(b.getLocation())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (shulkerLoc != null) {
            event.blockList().removeIf(b -> isInEventRegion(b.getLocation()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (shulkerLoc != null) {
            event.blockList().removeIf(b -> isInEventRegion(b.getLocation()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getClickedBlock() == null || shulkerLoc == null) return;
        if (!event.getClickedBlock().getLocation().equals(shulkerLoc)) return;

        Player player = event.getPlayer();

        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
            handleShulkerHit(player);
            return;
        }

        if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            event.setCancelled(true);
            if (!unlocked) {
                player.sendMessage(color("&cСначала сломай шалкер! Осталось прочности: &e" + currentDurability));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                return;
            }
            player.openInventory(secretInventory);
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;

        if (secretInventory != null && event.getInventory().equals(secretInventory)) {
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || !clicked.hasItemMeta()) return;

            Integer slotId = clicked.getItemMeta().getPersistentDataContainer().get(secretSlotKey, PersistentDataType.INTEGER);
            if (slotId == null) return;

            long now = System.currentTimeMillis();
            long delayMs = getConfig().getLong("loot-delay-ms", 200L);
            long lastClick = clickCooldowns.getOrDefault(player.getUniqueId(), 0L);

            if (now - lastClick < delayMs) {
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.2f);
                player.sendActionBar(color("&cПодожди 0.2 сек. перед следующим предметом!"));
                return;
            }

            clickCooldowns.put(player.getUniqueId(), now);

            ItemStack realItem = realLootMap.remove(slotId);
            event.getInventory().setItem(event.getRawSlot(), null);

            if (realItem != null) {
                HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(realItem);
                for (ItemStack drop : leftover.values()) {
                    player.getWorld().dropItemNaturally(player.getLocation(), drop);
                }
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.3f);
            }

            if (realLootMap.isEmpty()) {
                player.closeInventory();
                Bukkit.broadcast(color("&6&l[MagmaWorld] &fВесь лут из шалкера был забран!"));
                cleanupEvent();
            }
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        String title = LegacyComponentSerializer.legacyAmpersand().serialize(event.getView().title());
        if (title.startsWith("&8Редактор лута: ")) {
            String rarity = title.replace("&8Редактор лута: ", "").trim();
            Inventory inv = event.getInventory();
            for (int i = 0; i < 27; i++) {
                ItemStack item = inv.getItem(i);
                lootConfig.set(rarity + "." + i, (item != null && item.getType() != Material.AIR) ? item : null);
            }
            try {
                lootConfig.save(lootFile);
                event.getPlayer().sendMessage(color("&aЛут для редкости &e" + rarity + " &aуспешно сохранён!"));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    @EventHandler
    public void onBossSuffocate(EntityDamageEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(bossKey, PersistentDataType.BYTE)) {
            if (event.getCause() == EntityDamageEvent.DamageCause.SUFFOCATION || event.getCause() == EntityDamageEvent.DamageCause.FALL) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler
    public void onBossDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof WitherSkeleton skeleton)) return;
        if (!skeleton.getPersistentDataContainer().has(bossKey, PersistentDataType.BYTE)) return;

        if (!skeleton.hasAI()) {
            skeleton.setAI(true);
        }

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (skeleton.isValid() && !skeleton.isDead() && activeRarity != null) {
                String name = getConfig().getString("rarities." + activeRarity + ".boss-name", "&cСтраж");
                skeleton.customName(color(name + " &c[" + (int) Math.ceil(skeleton.getHealth()) + "❤]"));
            }
        }, 1L);
    }

    @EventHandler
    public void onBossDeath(EntityDeathEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(bossKey, PersistentDataType.BYTE)) {
            event.getDrops().clear();
            Bukkit.broadcast(color("&6&l[MagmaWorld] &fСтраж шалкера был повержен!"));
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("magmashulker.admin")) {
            sender.sendMessage(color("&cНет прав!"));
            return true;
        }

        if (args.length == 0) {
            sender.sendMessage(color("&6/msb start [common|rare|epic|legendary] &7- Запустить ивент"));
            sender.sendMessage(color("&6/msb edit <common|rare|epic|legendary> &7- Настроить лут"));
            sender.sendMessage(color("&6/msb pos1 / pos2 / center &7- Выделить постройку и точку шалкера"));
            sender.sendMessage(color("&6/msb savebuild <default|common|rare|epic|legendary> &7- Сохранить постройку"));
            sender.sendMessage(color("&6/msb testregion &7- Проверить защиту региона 50x50 (игнорирует OP)"));
            sender.sendMessage(color("&6/msb stop &7- Остановить активный ивент"));
            sender.sendMessage(color("&6/msb reload &7- Перезагрузить конфиг"));
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "start" -> {
                String rarity = args.length > 1 ? args[1] : null;
                if (startEvent(rarity)) {
                    sender.sendMessage(color("&aИвент успешно запущен!"));
                } else {
                    sender.sendMessage(color("&cНе удалось найти безопасное место или неверная редкость."));
                }
            }
            case "edit" -> {
                if (!(sender instanceof Player player)) return true;
                if (args.length < 2) {
                    player.sendMessage(color("&cУкажи редкость: common, rare, epic или legendary"));
                    return true;
                }
                String rarity = args[1].toLowerCase();
                if (!getConfig().contains("rarities." + rarity)) {
                    player.sendMessage(color("&cТакой редкости нет в config.yml!"));
                    return true;
                }
                Inventory editor = Bukkit.createInventory(null, 27, color("&8Редактор лута: " + rarity));
                for (int i = 0; i < 27; i++) {
                    ItemStack saved = lootConfig.getItemStack(rarity + "." + i);
                    if (saved != null) editor.setItem(i, saved);
                }
                player.openInventory(editor);
            }
            case "pos1" -> {
                if (!(sender instanceof Player player)) return true;
                pos1Map.put(player.getUniqueId(), player.getLocation().getBlock().getLocation());
                player.sendMessage(color("&aТочка 1 (угол постройки) установлена на твоих ногах!"));
            }
            case "pos2" -> {
                if (!(sender instanceof Player player)) return true;
                pos2Map.put(player.getUniqueId(), player.getLocation().getBlock().getLocation());
                player.sendMessage(color("&aТочка 2 (противоположный угол) установлена на твоих ногах!"));
            }
            case "center" -> {
                if (!(sender instanceof Player player)) return true;
                centerMap.put(player.getUniqueId(), player.getLocation().getBlock().getLocation());
                player.sendMessage(color("&aЦентр (место спавна шалкера) установлен на твоих ногах!"));
            }
            case "savebuild" -> {
                if (!(sender instanceof Player player)) return true;
                if (args.length < 2) {
                    player.sendMessage(color("&cУкажи тип: default (для всех) или common, rare, epic, legendary"));
                    return true;
                }
                UUID id = player.getUniqueId();
                if (!pos1Map.containsKey(id) || !pos2Map.containsKey(id) || !centerMap.containsKey(id)) {
                    player.sendMessage(color("&cСначала установи /msb pos1, /msb pos2 и /msb center!"));
                    return true;
                }
                Location p1 = pos1Map.get(id);
                Location p2 = pos2Map.get(id);
                Location center = centerMap.get(id);

                if (!Objects.equals(p1.getWorld(), p2.getWorld()) || !Objects.equals(p1.getWorld(), center.getWorld())) {
                    player.sendMessage(color("&cВсе 3 точки должны быть в одном мире!"));
                    return true;
                }

                int minX = Math.min(p1.getBlockX(), p2.getBlockX());
                int maxX = Math.max(p1.getBlockX(), p2.getBlockX());
                int minY = Math.min(p1.getBlockY(), p2.getBlockY());
                int maxY = Math.max(p1.getBlockY(), p2.getBlockY());
                int minZ = Math.min(p1.getBlockZ(), p2.getBlockZ());
                int maxZ = Math.max(p1.getBlockZ(), p2.getBlockZ());

                List<String> serializedBlocks = new ArrayList<>();
                for (int x = minX; x <= maxX; x++) {
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            Block b = center.getWorld().getBlockAt(x, y, z);
                            if (b.getType() == Material.AIR) continue;
                            int dx = x - center.getBlockX();
                            int dy = y - center.getBlockY();
                            int dz = z - center.getBlockZ();
                            serializedBlocks.add(dx + ";" + dy + ";" + dz + ";" + b.getBlockData().getAsString());
                        }
                    }
                }

                String targetKey = args[1].toLowerCase();
                buildsConfig.set(targetKey, serializedBlocks);
                try {
                    buildsConfig.save(buildsFile);
                    player.sendMessage(color("&aПостройка для &e" + targetKey + " &aсохранена! (Блоков: " + serializedBlocks.size() + ")"));
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }
            case "testregion" -> {
                if (!(sender instanceof Player player)) return true;
                if (regionTestMode.contains(player.getUniqueId())) {
                    regionTestMode.remove(player.getUniqueId());
                    player.sendMessage(color("&aРежим теста региона ВЫКЛЮЧЕН."));
                } else {
                    regionTestMode.add(player.getUniqueId());
                    player.sendMessage(color("&eРежим теста региона ВКЛЮЧЕН (50x50 защищён от тебя)."));
                }
            }
            case "stop" -> {
                cleanupEvent();
                sender.sendMessage(color("&eАктивный ивент остановлен, постройка убрана."));
            }
            case "reload" -> {
                reloadConfig();
                setupFiles();
                sender.sendMessage(color("&aКонфиг, лут и постройки перезагружены!"));
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("magmashulker.admin")) return Collections.emptyList();
        if (args.length == 1) {
            return List.of("start", "edit", "pos1", "pos2", "center", "savebuild", "testregion", "stop", "reload");
        }
        if (args.length == 2) {
            if (args[0].equalsIgnoreCase("start") || args[0].equalsIgnoreCase("edit")) {
                return List.of("common", "rare", "epic", "legendary");
            }
            if (args[0].equalsIgnoreCase("savebuild")) {
                return List.of("default", "common", "rare", "epic", "legendary");
            }
        }
                return Collections.emptyList();
    }
}
}
                            
