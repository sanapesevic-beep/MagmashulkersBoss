package ru.magmaworld.shulkerboss;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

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
    private boolean lootEmptiedTimer = false;
    private int secondsLeft = 0;
    private int remainingRolls = 0;
    private UUID bossUuid;
    private UUID hologramUuid;
    private Inventory secretInventory;

    private BukkitTask lootAnimTask;
    private boolean lootAnimationStarted = false;
    private boolean lootAnimationRunning = false;
    private int lootAnimIndex = 0;
    private List<Integer> lootAnimOrder = Collections.emptyList();

    private final List<LootEntry> lootPool = new ArrayList<>();
    private final Map<UUID, Long> clickCooldowns = new HashMap<>();
    private final Map<UUID, Long> breakCooldowns = new HashMap<>();
    private final Map<UUID, Long> regionMsgCooldowns = new HashMap<>();
    private final Map<Location, BlockData> backupBlocks = new LinkedHashMap<>();
    private final Map<String, Double> editorChances = new HashMap<>();
    private final Map<UUID, PendingChance> pendingChances = new HashMap<>();

    private NamespacedKey bossKey;
    private NamespacedKey holoKey;
    private NamespacedKey secretSlotKey;

    private record LootEntry(ItemStack item, double chance) {}
    private record PendingChance(String rarity, int slot) {}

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
        pendingChances.clear();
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

    private void sendEventRegionMessage(Player player) {
        long now = System.currentTimeMillis();
        if (now - regionMsgCooldowns.getOrDefault(player.getUniqueId(), 0L) < 1200L) return;
        regionMsgCooldowns.put(player.getUniqueId(), now);
        player.sendActionBar(color("&cЗона ивента запривачена!"));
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
                    if (lootEmptiedTimer) {
                        Bukkit.broadcast(color("&6&l[MagmaWorld] &fЛут забран, шалкер исчез спустя 5 минут."));
                    } else if (!unlocked) {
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

        String worldName = getConfig().getString("world", getConfig().getString("World", "world"));
        World world = Bukkit.getWorld(worldName);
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
        this.lootEmptiedTimer = false;
        this.secondsLeft = getConfig().getInt("break-timeout-seconds", 600);
        this.lootAnimationStarted = false;
        this.lootAnimationRunning = false;
        this.lootAnimIndex = 0;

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

        System.setProperty("magmaevents.last_coords", this.shulkerLoc.getBlockX() + " " + this.shulkerLoc.getBlockY() + " " + this.shulkerLoc.getBlockZ());
        String display = getConfig().getString("rarities." + rarity + ".display", rarity);
        Bukkit.broadcast(color("&6&l[MagmaWorld] &fПоявился " + display + " &fна координатах: &e"
                + this.shulkerLoc.getBlockX() + " " + this.shulkerLoc.getBlockY() + " " + this.shulkerLoc.getBlockZ() + " &7(10 мин. на взлом)"));

        return true;
    }

    private void pasteBuild(Location center, String rarity) {
        List<String> blockList = buildsConfig.getStringList(rarity);
        if (blockList.isEmpty()) blockList = buildsConfig.getStringList("default");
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
        for (int i = 0; i < 120; i++) {
            int x = ThreadLocalRandom.current().nextInt(min, max + 1) * (ThreadLocalRandom.current().nextBoolean() ? 1 : -1);
            int z = ThreadLocalRandom.current().nextInt(min, max + 1) * (ThreadLocalRandom.current().nextBoolean() ? 1 : -1);
            int centerY = world.getHighestBlockYAt(x, z);
            Block ground = world.getBlockAt(x, centerY, z);
            if (!ground.getType().isSolid() || ground.isLiquid()) continue;

            boolean isFlat = true;
            for (int dx = -6; dx <= 6; dx += 2) {
                for (int dz = -6; dz <= 6; dz += 2) {
                    int checkY = world.getHighestBlockYAt(x + dx, z + dz);
                    Block checkBlock = world.getBlockAt(x + dx, checkY, z + dz);
                    if (!checkBlock.getType().isSolid() || checkBlock.isLiquid() || Math.abs(checkY - centerY) > 1) {
                        isFlat = false;
                        break;
                    }
                }
                if (!isFlat) break;
            }
            if (isFlat) return new Location(world, x, centerY + 1, z);
        }
        return null;
    }

    private void spawnHologram() {
        if (shulkerLoc == null || shulkerLoc.getWorld() == null) return;

        for (Entity nearby : shulkerLoc.getWorld().getNearbyEntities(shulkerLoc, 4, 4, 4)) {
            if (nearby.getPersistentDataContainer().has(holoKey, PersistentDataType.BYTE)) nearby.remove();
        }

        Location holoLoc = shulkerLoc.clone().add(0.5, 1.5, 0.5);
        TextDisplay display = (TextDisplay) shulkerLoc.getWorld().spawnEntity(holoLoc, EntityType.TEXT_DISPLAY);
        display.setBillboard(Display.Billboard.CENTER);
        display.setAlignment(TextDisplay.TextAlignment.CENTER);
        display.setViewRange(64.0f);
        display.setShadowed(true);
        display.getPersistentDataContainer().set(holoKey, PersistentDataType.BYTE, (byte) 1);
        this.hologramUuid = display.getUniqueId();
        updateHologram();
    }

    private String formatTime(int totalSeconds) {
        return String.format("%02d:%02d", totalSeconds / 60, totalSeconds % 60);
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

        if (lootEmptiedTimer) {
            hologram.text(color(display + "\n&7Лут забран\n&7Исчезнет: &e" + timeStr));
        } else if (!unlocked) {
            hologram.text(color(display + "\n&fПрочность: &c" + currentDurability + "&7/&a" + maxDurability + "\n&7Таймер: &e" + timeStr));
        } else {
            hologram.text(color(display + "\n&aОТКРЫТО &7— &fПКМ\n&7Таймер: &c" + timeStr));
        }
    }

    private void spawnBoss(Location loc, String rarity) {
        WitherSkeleton boss = (WitherSkeleton) loc.getWorld().spawnEntity(loc, EntityType.WITHER_SKELETON);
        String name = getConfig().getString("rarities." + rarity + ".boss-name", "&cСтраж");
        double hp = Math.max(20.0, getConfig().getDouble("rarities." + rarity + ".boss-hp", 50.0)) * 2.0;
        double scale = Math.max(0.5, getConfig().getDouble("rarities." + rarity + ".boss-scale", 1.0));
        double dmg = Math.max(2.0, getConfig().getDouble("rarities." + rarity + ".boss-damage", 10.0)) * 4.0;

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
        lootPool.clear();
        String display = getConfig().getString("rarities." + rarity + ".display", "Шалкер");
        secretInventory = Bukkit.createInventory(null, 54, color("&8Тайник: " + display));

        for (int i = 0; i < 54; i++) {
            ItemStack realItem = lootConfig.getItemStack(rarity + "." + i + ".item");
            if (realItem == null) realItem = lootConfig.getItemStack(rarity + "." + i);
            double chance = Math.max(0.01, Math.min(100.0, lootConfig.getDouble(rarity + "." + i + ".chance", 100.0)));

            if (realItem != null && realItem.getType() != Material.AIR) {
                lootPool.add(new LootEntry(realItem.clone(), chance));
            }
        }

        lootAnimOrder = buildSpiralOrder54();
        lootAnimIndex = 0;
        this.remainingRolls = lootPool.isEmpty() ? 0 : Math.max(1, getConfig().getInt("rarities." + rarity + ".rolls", 54));
    }

    private void startSharedLootAnimation() {
        if (lootAnimationStarted || lootAnimationRunning || lootPool.isEmpty() || secretInventory == null) return;
        lootAnimationStarted = true;
        lootAnimationRunning = true;
        lootAnimIndex = 0;

        lootAnimTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (shulkerLoc == null || secretInventory == null) {
                stopLootAnimationTask();
                return;
            }

            int perTick = 3;
            for (int k = 0; k < perTick && lootAnimIndex < lootAnimOrder.size(); k++, lootAnimIndex++) {
                int slot = lootAnimOrder.get(lootAnimIndex);
                ItemStack mask = new ItemStack(ThreadLocalRandom.current().nextBoolean() ? Material.MAGMA_CREAM : Material.BLAZE_ROD);
                ItemMeta meta = mask.getItemMeta();
                meta.displayName(color("&6&lЗасекреченный предмет"));
                meta.lore(List.of(color("&7Нажми, чтобы забрать лут!"), color("&8Задержка: 0.2 сек.")));
                meta.getPersistentDataContainer().set(secretSlotKey, PersistentDataType.INTEGER, slot);
                mask.setItemMeta(meta);
                secretInventory.setItem(slot, mask);
            }

            if (shulkerLoc != null && shulkerLoc.getWorld() != null) {
                shulkerLoc.getWorld().playSound(shulkerLoc, Sound.UI_BUTTON_CLICK, 0.35f, 1.4f + (lootAnimIndex / 54.0f) * 0.5f);
            }

            if (lootAnimIndex >= lootAnimOrder.size()) {
                lootAnimationRunning = false;
                if (shulkerLoc != null && shulkerLoc.getWorld() != null) {
                    shulkerLoc.getWorld().playSound(shulkerLoc, Sound.BLOCK_CHEST_OPEN, 0.6f, 1.2f);
                }
                stopLootAnimationTask();
            }
        }, 1L, 2L);
    }

    private void stopLootAnimationTask() {
        if (lootAnimTask != null) {
            lootAnimTask.cancel();
            lootAnimTask = null;
        }
        lootAnimationRunning = false;
    }
        private List<Integer> buildSpiralOrder54() {
        boolean[][] visited = new boolean[6][9];
        List<Integer> result = new ArrayList<>(54);
        int top = 0, bottom = 5, left = 0, right = 8;

        while (top <= bottom && left <= right) {
            for (int c = left; c <= right; c++) addSlot(visited, result, top, c);
            top++;
            for (int r = top; r <= bottom; r++) addSlot(visited, result, r, right);
            right--;
            if (top <= bottom) {
                for (int c = right; c >= left; c--) addSlot(visited, result, bottom, c);
                bottom--;
            }
            if (left <= right) {
                for (int r = bottom; r >= top; r--) addSlot(visited, result, r, left);
                left++;
            }
        }
        return result;
    }

    private void addSlot(boolean[][] visited, List<Integer> result, int r, int c) {
        if (!visited[r][c]) {
            visited[r][c] = true;
            result.add(r * 9 + c);
        }
    }

    public void cleanupEvent() {
        stopLootAnimationTask();
        lootAnimationStarted = false;
        lootAnimIndex = 0;

        if (shulkerLoc != null && shulkerLoc.getWorld() != null) {
            shulkerLoc.getChunk().removePluginChunkTicket(this);
            for (Entity nearby : shulkerLoc.getWorld().getNearbyEntities(shulkerLoc, 5, 5, 5)) {
                if (nearby.getPersistentDataContainer().has(holoKey, PersistentDataType.BYTE)) nearby.remove();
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
        lootEmptiedTimer = false;
        remainingRolls = 0;
        lootPool.clear();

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
        unlocked = false;
    }

    private void handleShulkerBreak(Player player) {
        if (shulkerLoc == null) return;

        if (unlocked) {
            player.sendActionBar(color("&aШалкер открыт! Нажми ПКМ, чтобы забрать лут."));
            return;
        }

        long now = System.currentTimeMillis();
        long lastBreak = breakCooldowns.getOrDefault(player.getUniqueId(), 0L);
        if (now - lastBreak < 180L) return;
        breakCooldowns.put(player.getUniqueId(), now);

        currentDurability--;
        shulkerLoc.getWorld().playSound(shulkerLoc, Sound.BLOCK_ANVIL_LAND, 0.4f, 1.8f);
        shulkerLoc.getWorld().spawnParticle(Particle.FLAME, shulkerLoc.clone().add(0.5, 0.5, 0.5), 8, 0.3, 0.3, 0.3, 0.02);

        if (currentDurability <= 0) {
            currentDurability = 0;
            unlocked = true;
            lootEmptiedTimer = false;
            secondsLeft = getConfig().getInt("open-timeout-seconds", 300);
            shulkerLoc.getWorld().playSound(shulkerLoc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.2f);
            Bukkit.broadcast(color("&6&l[MagmaWorld] &e" + player.getName() + " &fвзломал шалкер! Он исчезнет через &e5 минут&f!"));
        } else {
            player.sendActionBar(color("&6Прочность шалкера: &c" + currentDurability + "&7/&a" + maxDurability));
        }

        updateHologram();
    }

    private boolean isBlockedSpecialItem(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return false;

        Set<String> blockedMaterials = new HashSet<>(getConfig().getStringList("blocked-items.materials"));
        if (blockedMaterials.isEmpty()) {
            blockedMaterials.addAll(List.of("MAGMA_BLOCK", "FIRE_CHARGE"));
        }
        if (blockedMaterials.contains(item.getType().name())) return true;

        List<String> keywords = getConfig().getStringList("blocked-items.name-contains");
        if (keywords.isEmpty()) {
            keywords = List.of("магм", "трап", "клетк", "феникс", "платформ");
        }

        if (item.hasItemMeta()) {
            ItemMeta meta = item.getItemMeta();
            if (meta.hasDisplayName()) {
                String plain = PlainTextComponentSerializer.plainText().serialize(meta.displayName()).toLowerCase(Locale.ROOT);
                for (String kw : keywords) {
                    if (plain.contains(kw.toLowerCase(Locale.ROOT))) return true;
                }
            }
            if (meta.hasLore() && meta.lore() != null) {
                String lorePlain = meta.lore().stream()
                        .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                        .collect(Collectors.joining(" "))
                        .toLowerCase(Locale.ROOT);
                for (String kw : keywords) {
                    if (lorePlain.contains(kw.toLowerCase(Locale.ROOT))) return true;
                }
            }
            String pdcDump = meta.getPersistentDataContainer().toString().toLowerCase(Locale.ROOT);
            if (pdcDump.contains("magma_cage") || pdcDump.contains("phoenix_platform")) {
                return true;
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockBreak(BlockBreakEvent event) {
        if (shulkerLoc == null) return;
        Location blockLoc = event.getBlock().getLocation();

        if (blockLoc.equals(shulkerLoc)) {
            event.setCancelled(true);
            event.setDropItems(false);

            Bukkit.getScheduler().runTask(this, () -> {
                if (shulkerLoc != null && activeShulkerMat != null) {
                    shulkerLoc.getBlock().setType(activeShulkerMat);
                }
            });

            handleShulkerBreak(event.getPlayer());
            return;
        }

        if (isInEventRegion(blockLoc)) {
            event.setCancelled(true);
            event.setDropItems(false);
            sendEventRegionMessage(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (shulkerLoc == null) return;
        Location blockLoc = event.getBlock().getLocation();
        if (isInEventRegion(blockLoc)) {
            event.setCancelled(true);
            sendEventRegionMessage(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (shulkerLoc != null && isInEventRegion(event.getBlock().getLocation())) {
            event.setCancelled(true);
            sendEventRegionMessage(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (shulkerLoc != null && isInEventRegion(event.getBlock().getLocation())) {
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
        if (shulkerLoc != null) event.blockList().removeIf(b -> isInEventRegion(b.getLocation()));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (shulkerLoc != null) event.blockList().removeIf(b -> isInEventRegion(b.getLocation()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (shulkerLoc == null) return;
        if (event.getEntity().getShooter() instanceof Player player && isInEventRegion(player.getLocation())) {
            ItemStack main = player.getInventory().getItemInMainHand();
            ItemStack off = player.getInventory().getItemInOffHand();
            if (isBlockedSpecialItem(main) || isBlockedSpecialItem(off)) {
                event.setCancelled(true);
                sendEventRegionMessage(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND && event.getHand() != EquipmentSlot.OFF_HAND) return;
        if (shulkerLoc == null) return;

        Player player = event.getPlayer();
        Location checkLoc = event.getClickedBlock() != null ? event.getClickedBlock().getLocation() : player.getLocation();

        ItemStack handItem = event.getHand() == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();

        if (isInEventRegion(checkLoc) && (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK)) {
            if (isBlockedSpecialItem(handItem)) {
                event.setCancelled(true);
                event.setUseItemInHand(Event.Result.DENY);
                player.sendActionBar(color("&cЭтот предмет нельзя использовать в зоне ивента!"));
                return;
            }
        }

        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getClickedBlock() == null || !event.getClickedBlock().getLocation().equals(shulkerLoc)) return;

        if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            event.setCancelled(true);
            if (!unlocked) {
                player.sendMessage(color("&cСначала сломай шалкер! Осталось прочности: &e" + currentDurability));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                return;
            }
            if (secretInventory == null) {
                prepareSecretLoot(activeRarity);
            }
            player.openInventory(secretInventory);
            startSharedLootAnimation();
        }
    }
        private LootEntry rollLootEntry() {
        if (lootPool.isEmpty()) return null;
        double totalWeight = 0.0;
        for (LootEntry entry : lootPool) {
            totalWeight += Math.max(0.01, entry.chance());
        }
        double roll = ThreadLocalRandom.current().nextDouble() * totalWeight;
        double acc = 0.0;
        for (LootEntry entry : lootPool) {
            acc += Math.max(0.01, entry.chance());
            if (roll < acc) return entry;
        }
        return lootPool.get(lootPool.size() - 1);
    }

    private void openLootEditor(Player player, String rarity) {
        String title = "&8Редактор лута: " + rarity;
        Inventory editor = Bukkit.createInventory(null, 54, color(title));
        for (int i = 0; i < 54; i++) {
            ItemStack saved = lootConfig.getItemStack(rarity + "." + i + ".item");
            if (saved == null) saved = lootConfig.getItemStack(rarity + "." + i);
            double chance = Math.max(0.01, Math.min(100.0, lootConfig.getDouble(rarity + "." + i + ".chance", 100.0)));
            if (saved != null && saved.getType() != Material.AIR) {
                editor.setItem(i, saved.clone());
                editorChances.put(rarity + ":" + i, chance);
            }
        }
        player.openInventory(editor);
    }

    private void saveEditorInventory(Player player, String rarity, Inventory inv) {
        String prefix = rarity + ":";
        for (int i = 0; i < 54; i++) {
            ItemStack item = inv.getItem(i);
            if (item != null && item.getType() != Material.AIR) {
                double chance = Math.max(0.01, Math.min(100.0, editorChances.getOrDefault(prefix + i, 100.0)));
                lootConfig.set(rarity + "." + i + ".item", item.clone());
                lootConfig.set(rarity + "." + i + ".chance", chance);
                editorChances.put(prefix + i, chance);
            } else {
                lootConfig.set(rarity + "." + i, null);
                editorChances.remove(prefix + i);
            }
        }
        try {
            lootConfig.save(lootFile);
            if (player != null) {
                player.sendMessage(color("&aЛут для редкости &e" + rarity + " &aсохранён (54 слота, точные шансы)!"));
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;

        String title = LegacyComponentSerializer.legacyAmpersand().serialize(event.getView().title());
        if (title.startsWith("&8Редактор лута: ")) {
            int rawSlot = event.getRawSlot();
            if (rawSlot < 0 || rawSlot >= 54) return;

            String rarity = title.replace("&8Редактор лута: ", "").trim();
            if (event.getClick().isRightClick() && !event.isShiftClick()) {
                ItemStack current = event.getCurrentItem();
                if (current != null && current.getType() != Material.AIR) {
                    event.setCancelled(true);
                    saveEditorInventory(player, rarity, event.getInventory());
                    pendingChances.put(player.getUniqueId(), new PendingChance(rarity, rawSlot));
                    player.closeInventory();
                    player.sendMessage(color("&eВведите шанс от 0.01 до 100 в чат (или &fcancel&e):"));
                }
            } else if (event.getCursor().getType() != Material.AIR) {
                editorChances.putIfAbsent(rarity + ":" + rawSlot, 100.0);
            }
            return;
        }

        if (secretInventory != null && event.getInventory().equals(secretInventory)) {
            event.setCancelled(true);
            if (lootAnimationRunning) return;

            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || !clicked.hasItemMeta()) return;

            Integer slotId = clicked.getItemMeta().getPersistentDataContainer().get(secretSlotKey, PersistentDataType.INTEGER);
            if (slotId == null) return;

            long now = System.currentTimeMillis();
            long delayMs = getConfig().getLong("loot-delay-ms", 200L);
            if (now - clickCooldowns.getOrDefault(player.getUniqueId(), 0L) < delayMs) {
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.2f);
                player.sendActionBar(color("&cПодожди 0.2 сек. перед следующим предметом!"));
                return;
            }
            clickCooldowns.put(player.getUniqueId(), now);

            LootEntry rolled = rollLootEntry();
            if (rolled != null) {
                HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(rolled.item().clone());
                for (ItemStack drop : leftover.values()) {
                    player.getWorld().dropItemNaturally(player.getLocation(), drop);
                }
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.3f);
            }

            remainingRolls--;
            event.getInventory().setItem(event.getRawSlot(), null);

            if (remainingRolls <= 0 && !lootEmptiedTimer) {
                lootEmptiedTimer = true;
                secondsLeft = 300;
                player.closeInventory();
                Bukkit.broadcast(color("&6&l[MagmaWorld] &fВесь лут из шалкера забран! Он исчезнет через &e5 минут&f."));
                updateHologram();
            }
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        String title = LegacyComponentSerializer.legacyAmpersand().serialize(event.getView().title());
        if (title.startsWith("&8Редактор лута: ") && !pendingChances.containsKey(player.getUniqueId())) {
            String rarity = title.replace("&8Редактор лута: ", "").trim();
            saveEditorInventory(player, rarity, event.getInventory());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        pendingChances.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onEditorChat(AsyncPlayerChatEvent event) {
        PendingChance target = pendingChances.remove(event.getPlayer().getUniqueId());
        if (target == null) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        String raw = event.getMessage().trim();

        Bukkit.getScheduler().runTask(this, () -> {
            if (raw.equalsIgnoreCase("cancel")) {
                player.sendMessage(color("&7Изменение шанса отменено."));
                openLootEditor(player, target.rarity());
                return;
            }
            try {
                double chance = Double.parseDouble(raw.replace(',', '.'));
                if (chance < 0.01 || chance > 100.0) throw new NumberFormatException();
                lootConfig.set(target.rarity() + "." + target.slot() + ".chance", chance);
                lootConfig.save(lootFile);
                editorChances.put(target.rarity() + ":" + target.slot(), chance);
                player.sendMessage(color("&aШанс обновлён: &e" + chance + "%"));
                openLootEditor(player, target.rarity());
            } catch (NumberFormatException | IOException ex) {
                player.sendMessage(color("&cНеверный шанс! Введите число от 0.01 до 100 или &fcancel&c."));
                pendingChances.put(player.getUniqueId(), target);
            }
        });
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
            sender.sendMessage(color("&6/msb edit <common|rare|epic|legendary> &7- Настроить лут (54 слота)"));
            sender.sendMessage(color("&6/msb pos1 / pos2 / center &7- Выделить постройку и точку шалкера"));
            sender.sendMessage(color("&6/msb savebuild <default|common|rare|epic|legendary> &7- Сохранить постройку"));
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
                openLootEditor(player, rarity);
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
            return List.of("start", "edit", "pos1", "pos2", "center", "savebuild", "stop", "reload");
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
