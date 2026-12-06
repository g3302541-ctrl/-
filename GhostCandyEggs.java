package net.ghostcandy.eggs;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * GhostCandyEggs for Paper 1.21.4.
 * Eggs remain physical inventory items. The pickaxe is a persistent virtual unlock.
 * Hatching is shown in a GUI using an animated item texture from the companion resource-pack patch.
 * Reward order is deterministic (rotation through the two configured pets), not a paid random draw.
 */
public final class GhostCandyEggs extends JavaPlugin implements Listener {
    private static final String[] TIERS = {"common", "rare", "mythic", "legendary"};
    private static final int HATCH_FRAME_COUNT = 11;
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final Set<UUID> opening = new HashSet<>();
    private final Map<UUID, BukkitTask> hatchTasks = new HashMap<>();

    private NamespacedKey eggTierKey;
    private NamespacedKey legacyPickaxeKey;
    private File playerDataFile;
    private FileConfiguration playerData;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        eggTierKey = new NamespacedKey(this, "egg_tier");
        // Kept to migrate the old physical pickaxe item into the new virtual unlock.
        legacyPickaxeKey = new NamespacedKey(this, "egg_pickaxe");
        loadPlayerData();
        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("egg") != null) {
            getCommand("egg").setExecutor(this::handleCommand);
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
            getLogger().warning("EcoPets не найден. Яйца можно хранить, но получить питомца пока нельзя.");
        }
        getLogger().info("GhostCandyEggs 2.0.1 загружен: виртуальная кирка и GUI-вскрытие активны.");
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : hatchTasks.values()) task.cancel();
        hatchTasks.clear();
        opening.clear();
        savePlayerData();
    }

    private boolean handleCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("open")) {
            if (!(sender instanceof Player player)) {
                send(sender, "player-only");
                return true;
            }
            if (!player.hasPermission("ghostcandyeggs.use")) {
                send(player, "no-permission");
                return true;
            }
            if (opening.contains(player.getUniqueId())) {
                send(player, "already-opening");
                return true;
            }
            openMainMenu(player);
            return true;
        }

        if (args[0].equalsIgnoreCase("give")) {
            if (!sender.hasPermission("ghostcandyeggs.admin")) {
                send(sender, "no-permission");
                return true;
            }
            if (args.length < 3) {
                send(sender, "usage");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                send(sender, "player-not-found");
                return true;
            }
            String type = normalizeType(args[2]);
            if (type == null) {
                send(sender, "invalid-type");
                return true;
            }
            int amount = 1;
            if (args.length >= 4) {
                try {
                    amount = Integer.parseInt(args[3]);
                } catch (NumberFormatException exception) {
                    send(sender, "invalid-amount");
                    return true;
                }
            }
            if (amount < 1 || amount > 64) {
                send(sender, "invalid-amount");
                return true;
            }

            if (type.equals("pickaxe")) {
                unlockVirtualPickaxe(target);
                send(sender, "pickaxe-unlocked", "%player%", target.getName());
            } else {
                giveItem(target, createEgg(type, amount));
                send(sender, "given", "%player%", target.getName());
            }
            return true;
        }

        if (args[0].equalsIgnoreCase("take") && args.length >= 3 && args[2].equalsIgnoreCase("pickaxe")) {
            if (!sender.hasPermission("ghostcandyeggs.admin")) {
                send(sender, "no-permission");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                send(sender, "player-not-found");
                return true;
            }
            playerData.set(playerPath(target.getUniqueId()) + ".virtual-pickaxe", false);
            savePlayerData();
            send(sender, "pickaxe-taken", "%player%", target.getName());
            return true;
        }

        if (args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("ghostcandyeggs.admin")) {
                send(sender, "no-permission");
                return true;
            }
            reloadConfig();
            send(sender, "reloaded");
            return true;
        }

        send(sender, "usage");
        return true;
    }

    private String normalizeType(String input) {
        String value = input.toLowerCase(Locale.ROOT);
        if (value.equals("pickaxe") || value.equals("key") || value.equals("кирка")) return "pickaxe";
        if (value.equals("common") || value.equals("обычное")) return "common";
        if (value.equals("rare") || value.equals("редкое")) return "rare";
        if (value.equals("mythic") || value.equals("мифическое")) return "mythic";
        if (value.equals("legendary") || value.equals("легендарное")) return "legendary";
        return null;
    }

    private void openMainMenu(Player player) {
        migrateLegacyPickaxe(player);
        UUID uuid = player.getUniqueId();
        String pendingPet = playerData.getString(playerPath(uuid) + ".pending.pet");
        String pendingTier = playerData.getString(playerPath(uuid) + ".pending.tier");
        if (pendingPet != null && pendingTier != null) {
            openResultMenu(player, pendingTier, pendingPet);
            return;
        }

        EggMenuHolder holder = new EggMenuHolder(uuid);
        Inventory inventory = Bukkit.createInventory(holder, 54, component(getConfig().getString("gui.title", "&8GhostCandy &7| &dЯйца питомцев")));
        holder.setInventory(inventory);

        Material background = Material.matchMaterial(getConfig().getString("gui.background-material", "BLACK_STAINED_GLASS_PANE"));
        if (background == null) background = Material.BLACK_STAINED_GLASS_PANE;
        ItemStack filler = simpleItem(background, " ", List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int row = slot / 9;
            int col = slot % 9;
            if (row == 0 || row == 5 || ((col == 0 || col == 8) && row != 2)) inventory.setItem(slot, filler);
        }

        ConfigurationSection slots = getConfig().getConfigurationSection("gui.egg-slots");
        for (String tier : TIERS) {
            int slot = slots == null ? defaultSlot(tier) : slots.getInt(tier, defaultSlot(tier));
            holder.tierSlots.put(slot, tier);
            inventory.setItem(slot, createMenuEgg(tier, countEggs(player, tier)));
        }

        int keySlot = getConfig().getInt("gui.pickaxe-slot", 31);
        inventory.setItem(keySlot, createVirtualPickaxeDisplay(hasVirtualPickaxe(uuid)));

        int infoSlot = getConfig().getInt("gui.info-slot", 40);
        inventory.setItem(infoSlot, simpleItem(Material.BOOK,
                getConfig().getString("items.info-name", "&dКак открыть яйцо"),
                getConfig().getStringList("items.info-lore")));

        int closeSlot = getConfig().getInt("gui.close-slot", 49);
        inventory.setItem(closeSlot, simpleItem(Material.BARRIER,
                getConfig().getString("items.close-name", "&cЗакрыть"),
                List.of("&7Нажмите, чтобы закрыть меню.")));

        player.openInventory(inventory);
    }

    private int defaultSlot(String tier) {
        return switch (tier) {
            case "common" -> 19;
            case "rare" -> 21;
            case "mythic" -> 23;
            case "legendary" -> 25;
            default -> 31;
        };
    }

    private ItemStack createMenuEgg(String tier, int amount) {
        ItemStack item = createEgg(tier, 1);
        ItemMeta meta = item.getItemMeta();
        String label = getConfig().getString("tiers." + tier + ".display-name", "&fЯйцо питомца");
        List<String> lore = new ArrayList<>();
        lore.add("&7В инвентаре: &f" + amount);
        lore.add("");
        lore.addAll(getConfig().getStringList("tiers." + tier + ".contents-lore"));
        lore.add("");
        lore.add("&eНажмите, чтобы начать открытие.");
        meta.setDisplayName(color(label));
        meta.setLore(color(lore));
        applyItemModel(meta, getConfig().getString("tiers." + tier + ".menu-item-model", "ghostcandy:eggmenu_egg_" + tier));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createEgg(String tier, int amount) {
        String model = getConfig().getString("tiers." + tier + ".item-model", "ghostcandy:pet_egg_" + tier);
        String name = getConfig().getString("tiers." + tier + ".display-name", "&fЯйцо питомца");
        ItemStack item = new ItemStack(Material.PAPER, amount);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, model);
        meta.setDisplayName(color(name));
        meta.setLore(color(List.of("&7Яйцо питомца GhostCandy.", "&7Откройте через команду &f/egg&7.")));
        meta.getPersistentDataContainer().set(eggTierKey, PersistentDataType.STRING, tier);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createVirtualPickaxeDisplay(boolean unlocked) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, "ghostcandy:eggmenu_pickaxe");
        meta.setDisplayName(color(unlocked
                ? getConfig().getString("items.pickaxe-name", "&6Золотая кирка для яиц")
                : getConfig().getString("items.no-pickaxe-name", "&cЗолотая кирка — не куплена")));
        List<String> lore = unlocked
                ? List.of("&aКирка разблокирована", "&7Она хранится виртуально и не занимает слот инвентаря.", "&7При открытии яйца не расходуется.")
                : getConfig().getStringList("items.no-pickaxe-lore");
        meta.setLore(color(lore));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack simpleItem(Material material, String displayName, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(displayName));
        meta.setLore(color(lore));
        item.setItemMeta(meta);
        return item;
    }

    private void applyItemModel(ItemMeta meta, String model) {
        NamespacedKey key = NamespacedKey.fromString(model);
        if (key != null) meta.setItemModel(key);
    }

    private int countEggs(Player player, String tier) {
        int amount = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (tier.equals(getEggTier(item))) amount += item.getAmount();
        }
        return amount;
    }

    private String getEggTier(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(eggTierKey, PersistentDataType.STRING);
    }

    private boolean takeOneEgg(Player player, String tier) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (tier.equals(getEggTier(item))) {
                if (item.getAmount() <= 1) player.getInventory().setItem(slot, null);
                else item.setAmount(item.getAmount() - 1);
                return true;
            }
        }
        return false;
    }

    private void giveItem(Player player, ItemStack item) {
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(item);
        if (!leftovers.isEmpty()) {
            leftovers.values().forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));
            send(player, "inventory-full");
        }
    }

    private void unlockVirtualPickaxe(Player player) {
        migrateLegacyPickaxe(player);
        playerData.set(playerPath(player.getUniqueId()) + ".virtual-pickaxe", true);
        savePlayerData();
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.75f, 1.2f);
        player.sendMessage(color(getConfig().getString("messages.prefix", "&dGhostCandy &8» &r")
                + getConfig().getString("messages.virtual-pickaxe-ready", "&aЗолотая кирка разблокирована виртуально!")));
    }

    private boolean hasVirtualPickaxe(UUID uuid) {
        return playerData.getBoolean(playerPath(uuid) + ".virtual-pickaxe", false);
    }

    private void migrateLegacyPickaxe(Player player) {
        boolean found = false;
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (isLegacyPickaxe(item)) {
                player.getInventory().setItem(slot, null);
                found = true;
            }
        }
        if (found) {
            playerData.set(playerPath(player.getUniqueId()) + ".virtual-pickaxe", true);
            savePlayerData();
            send(player, "legacy-pickaxe-migrated");
        }
    }

    private boolean isLegacyPickaxe(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        Byte marker = item.getItemMeta().getPersistentDataContainer().get(legacyPickaxeKey, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory top = event.getView().getTopInventory();
        int rawSlot = event.getRawSlot();

        if (top.getHolder() instanceof HatchMenuHolder || top.getHolder() instanceof ResultMenuHolder) {
            event.setCancelled(true);
            if (rawSlot < 0 || rawSlot >= top.getSize()) return;
            if (top.getHolder() instanceof ResultMenuHolder holder) {
                if (!holder.owner.equals(player.getUniqueId())) return;
                if (rawSlot == getConfig().getInt("result-gui.claim-slot", 22)) {
                    claimPet(player, holder.tier, holder.petId);
                }
            }
            return;
        }

        if (!(top.getHolder() instanceof EggMenuHolder holder)) return;
        event.setCancelled(true);
        if (rawSlot < 0 || rawSlot >= top.getSize()) return;
        if (!holder.owner.equals(player.getUniqueId())) return;

        String tier = holder.tierSlots.get(rawSlot);
        if (tier != null) {
            if (opening.contains(player.getUniqueId())) {
                send(player, "already-opening");
                return;
            }
            if (!hasVirtualPickaxe(player.getUniqueId())) {
                send(player, "need-pickaxe");
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1.0f);
                return;
            }
            if (countEggs(player, tier) < 1) {
                send(player, "no-eggs");
                return;
            }
            if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
                send(player, "ecopets-missing");
                return;
            }
            if (!hasRewards(tier)) {
                send(player, "no-rewards");
                return;
            }
            beginHatch(player, tier);
            return;
        }

        if (rawSlot == getConfig().getInt("gui.close-slot", 49)) {
            player.closeInventory();
        } else if (rawSlot == getConfig().getInt("gui.pickaxe-slot", 31)) {
            send(player, hasVirtualPickaxe(player.getUniqueId()) ? "key-status-yes" : "key-status-no");
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof EggMenuHolder || holder instanceof HatchMenuHolder || holder instanceof ResultMenuHolder) {
            event.setCancelled(true);
        }
    }

    private boolean hasRewards(String tier) {
        return !getRewardIds(tier).isEmpty();
    }

    private List<String> getRewardIds(String tier) {
        List<String> ids = getConfig().getStringList("tiers." + tier + ".rewards");
        if (!ids.isEmpty()) return ids.stream().filter(id -> id.matches("[a-z0-9_]+" )).toList();
        // Backwards compatibility with the first config format: rewards: { tiger: 70, skeleton: 30 }
        ConfigurationSection section = getConfig().getConfigurationSection("tiers." + tier + ".rewards");
        if (section == null) return List.of();
        List<String> legacyIds = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            if (id.matches("[a-z0-9_]+")) legacyIds.add(id);
        }
        return legacyIds;
    }

    /**
     * Safe, transparent reward order: configured pets are granted in order, one by one.
     * This keeps the hatch outcome fixed before the player sees the GUI and avoids a paid
     * chance-based prize. The cursor is saved per player and per egg tier.
     */
    private String nextConfiguredPet(Player player, String tier) {
        List<String> rewards = getRewardIds(tier);
        if (rewards.isEmpty()) return null;
        List<String> alreadyClaimed = getClaimedPetIds(player.getUniqueId());
        String cursorPath = playerPath(player.getUniqueId()) + ".reward-cursor." + tier;
        int start = Math.floorMod(playerData.getInt(cursorPath, 0), rewards.size());
        for (int offset = 0; offset < rewards.size(); offset++) {
            int index = (start + offset) % rewards.size();
            String petId = rewards.get(index);
            if (!alreadyClaimed.contains(petId)) {
                playerData.set(playerPath(player.getUniqueId()) + ".pending.reward-index", index);
                return petId;
            }
        }
        return null;
    }

    private void beginHatch(Player player, String tier) {
        UUID uuid = player.getUniqueId();
        String petId = nextConfiguredPet(player, tier);
        if (petId == null) {
            send(player, "no-rewards");
            return;
        }

        // The egg is not consumed here. It is consumed only after the claim command is accepted.
        playerData.set(playerPath(uuid) + ".pending.tier", tier);
        playerData.set(playerPath(uuid) + ".pending.pet", petId);
        playerData.set(playerPath(uuid) + ".pending.stage", "hatching");
        savePlayerData();
        opening.add(uuid);
        openHatchMenu(player, tier);

        long duration = Math.max(HATCH_FRAME_COUNT, getConfig().getLong("animation.duration-ticks", 64L));
        long frameStep = Math.max(1L, (long) Math.ceil((double) duration / HATCH_FRAME_COUNT));
        BukkitTask task = new BukkitRunnable() {
            private long elapsed = 0;
            private int lastFrame = 0;

            @Override
            public void run() {
                if (!player.isOnline()) {
                    cancelHatchTask(uuid);
                    return;
                }
                elapsed++;
                int frame = (int) Math.min(HATCH_FRAME_COUNT - 1, elapsed / frameStep);
                if (frame != lastFrame) {
                    if (isViewingHatchMenu(player)) updateHatchFrame(player, tier, frame);
                    lastFrame = frame;
                }
                if (elapsed >= duration) {
                    cancelHatchTask(uuid);
                    if (isViewingHatchMenu(player)) {
                        playerData.set(playerPath(uuid) + ".pending.stage", "claim");
                        savePlayerData();
                        openResultMenu(player, tier, petId);
                    }
                }
            }
        }.runTaskTimer(this, 1L, 1L);
        hatchTasks.put(uuid, task);
    }

    private void openHatchMenu(Player player, String tier) {
        HatchMenuHolder holder = new HatchMenuHolder(player.getUniqueId(), tier);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                component(getConfig().getString("hatch-gui.title", "&8GhostCandy &7| &dВскрытие яйца")));
        holder.setInventory(inventory);
        fillHatchFrame(inventory);

        inventory.setItem(13, createHatchFrameItem(tier, 0));

        inventory.setItem(22, simpleItem(Material.AMETHYST_SHARD, "&dВскрытие...",
                List.of("&7Яйцо трескается и раскрывается.", "&7Результат появится здесь же.")));
        player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.75f, 0.9f);
        player.openInventory(inventory);
    }


    private ItemStack createHatchFrameItem(String tier, int frame) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, "ghostcandy:hatch_egg_" + tier + "_frame_" + frame);
        meta.setDisplayName(color(getConfig().getString("hatch-gui.egg-name", "&dЯйцо раскрывается...")));
        meta.setLore(color(List.of("&7Подождите немного.", "&8Анимация проигрывается в этом меню.")));
        item.setItemMeta(meta);
        return item;
    }

    private void updateHatchFrame(Player player, String tier, int frame) {
        Inventory top = player.getOpenInventory().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (holder instanceof HatchMenuHolder hatchHolder
                && hatchHolder.owner.equals(player.getUniqueId())
                && hatchHolder.tier.equals(tier)) {
            top.setItem(13, createHatchFrameItem(tier, frame));
            player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.18f, 0.8f + (frame * 0.045f));
            if (frame == 4 || frame == 7) {
                player.getWorld().spawnParticle(Particle.END_ROD,
                        player.getLocation().add(0, 1.0, 0), 5, 0.18, 0.22, 0.18, 0.01);
            }
        }
    }

    private void fillHatchFrame(Inventory inventory) {
        ItemStack frame = simpleItem(Material.PURPLE_STAINED_GLASS_PANE, " ", List.of());
        ItemStack trim = simpleItem(Material.MAGENTA_STAINED_GLASS_PANE, " ", List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int row = slot / 9;
            int col = slot % 9;
            inventory.setItem(slot, (row == 0 || row == 2 || col == 0 || col == 8) ? trim : frame);
        }
    }

    private void openResultMenu(Player player, String tier, String petId) {
        ResultMenuHolder holder = new ResultMenuHolder(player.getUniqueId(), tier, petId);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                component(getConfig().getString("result-gui.title", "&8GhostCandy &7| &aВаш питомец")));
        holder.setInventory(inventory);
        fillHatchFrame(inventory);

        String display = getConfig().getString("pet-display-names." + petId, petId);
        ItemStack reward = new ItemStack(Material.PAPER);
        ItemMeta rewardMeta = reward.getItemMeta();
        applyItemModel(rewardMeta, "ghostcandy:pet_" + petId);
        rewardMeta.setDisplayName(color(display));
        rewardMeta.setLore(color(List.of("&7Этот питомец выпал из яйца.", "&7Нажмите кнопку ниже, чтобы забрать его.")));
        reward.setItemMeta(rewardMeta);
        inventory.setItem(13, reward);

        inventory.setItem(getConfig().getInt("result-gui.claim-slot", 22), simpleItem(Material.LIME_DYE,
                getConfig().getString("result-gui.claim-name", "&a&lЗАБРАТЬ ПИТОМЦА"),
                getConfig().getStringList("result-gui.claim-lore")));
        inventory.setItem(18, simpleItem(Material.BOOK, "&dРезультат открытия",
                List.of("&7Яйцо: " + getConfig().getString("tiers." + tier + ".display-name", tier),
                        "&7Питомец: " + display,
                        "&8Яйцо спишется после нажатия «Забрать».")));
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.15f);
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.0, 0), 16, 0.35, 0.4, 0.35, 0.02);
        player.openInventory(inventory);
    }

    private void claimPet(Player player, String tier, String petId) {
        UUID uuid = player.getUniqueId();
        String path = playerPath(uuid);
        String pendingTier = playerData.getString(path + ".pending.tier");
        String pendingPet = playerData.getString(path + ".pending.pet");
        if (pendingTier == null || pendingPet == null || !pendingTier.equals(tier) || !pendingPet.equals(petId)) {
            send(player, "no-pending-reward");
            player.closeInventory();
            openMainMenu(player);
            return;
        }
        if (!hasVirtualPickaxe(uuid)) {
            send(player, "need-pickaxe");
            return;
        }
        if (countEggs(player, tier) < 1) {
            send(player, "no-eggs");
            return;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
            send(player, "ecopets-missing");
            return;
        }
        if (!hasEcoPetsDefinition(petId)) {
            send(player, "pet-config-missing", "%pet%", petId);
            return;
        }

        List<String> claimed = new ArrayList<>(getClaimedPetIds(uuid));
        if (claimed.contains(petId)) {
            send(player, "pet-already-claimed");
            return;
        }

        // Official EcoPets admin command: /ecopets give <player> <pet-id>.
        boolean dispatched = Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                "ecopets give " + player.getName() + " " + petId);
        if (!dispatched) {
            send(player, "grant-failed");
            return;
        }

        if (!takeOneEgg(player, tier)) {
            // Should not occur because the count is checked above; keep the claim pending if it does.
            send(player, "no-eggs");
            return;
        }

        claimed.add(petId);
        playerData.set(path + ".claimed-pets", claimed);
        // Keep the legacy key in sync for players upgrading from v1.
        playerData.set(path + ".pets", claimed);
        int rewardIndex = playerData.getInt(path + ".pending.reward-index", 0);
        List<String> rewardIds = getRewardIds(tier);
        int nextIndex = rewardIds.isEmpty() ? 0 : (rewardIndex + 1) % rewardIds.size();
        playerData.set(path + ".reward-cursor." + tier, nextIndex);
        playerData.set(path + ".pending", null);
        savePlayerData();
        opening.remove(uuid);
        cancelHatchTask(uuid);

        String display = getConfig().getString("pet-display-names." + petId, petId);
        send(player, "reward", "%pet%", color(display));
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.15f);
        player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, player.getLocation().add(0, 1.0, 0), 24, 0.55, 0.7, 0.55, 0.08);
        player.closeInventory();
        scheduleMainMenu(player);
    }


    private List<String> getClaimedPetIds(UUID uuid) {
        String path = playerPath(uuid);
        Set<String> combined = new java.util.LinkedHashSet<>();
        combined.addAll(playerData.getStringList(path + ".claimed-pets"));
        // v1 stored successful rewards under "pets". Import them to avoid re-granting.
        combined.addAll(playerData.getStringList(path + ".pets"));
        return new ArrayList<>(combined);
    }

    private boolean hasEcoPetsDefinition(String petId) {
        Plugin ecoPets = Bukkit.getPluginManager().getPlugin("EcoPets");
        if (ecoPets == null) return false;
        File petsFolder = new File(ecoPets.getDataFolder(), "pets");
        if (!petsFolder.isDirectory()) return false;
        try (Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(petsFolder.toPath())) {
            return paths.anyMatch(path -> path.getFileName().toString().equalsIgnoreCase(petId + ".yml"));
        } catch (IOException exception) {
            getLogger().warning("Не удалось проверить конфиг EcoPets для " + petId + ": " + exception.getMessage());
            return false;
        }
    }

    private void cancelHatchTask(UUID uuid) {
        BukkitTask task = hatchTasks.remove(uuid);
        if (task != null) task.cancel();
        opening.remove(uuid);
    }

    private boolean isViewingHatchMenu(Player player) {
        InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder();
        return holder instanceof HatchMenuHolder hatchHolder && hatchHolder.owner.equals(player.getUniqueId());
    }

    private void scheduleMainMenu(Player player) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (player.isOnline()) openMainMenu(player);
            }
        }.runTaskLater(this, 30L);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline()) return;
            migrateLegacyPickaxe(player);
            String pendingPet = playerData.getString(playerPath(player.getUniqueId()) + ".pending.pet");
            if (pendingPet != null) send(player, "pending-reward-on-join");
        }, 1L);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        // The pending tier and reward are saved. Reopening /egg will restore the claim menu.
        cancelHatchTask(event.getPlayer().getUniqueId());
    }

    private String playerPath(UUID uuid) {
        return "players." + uuid;
    }

    private void loadPlayerData() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().warning("Не удалось создать папку данных GhostCandyEggs.");
        }
        playerDataFile = new File(getDataFolder(), "players.yml");
        if (!playerDataFile.exists()) {
            try {
                if (!playerDataFile.createNewFile()) getLogger().warning("Не удалось создать players.yml.");
            } catch (IOException exception) {
                getLogger().severe("Не удалось создать players.yml: " + exception.getMessage());
            }
        }
        playerData = YamlConfiguration.loadConfiguration(playerDataFile);
    }

    private void savePlayerData() {
        if (playerData == null || playerDataFile == null) return;
        try {
            playerData.save(playerDataFile);
        } catch (IOException exception) {
            getLogger().severe("Не удалось сохранить players.yml: " + exception.getMessage());
        }
    }

    private void send(CommandSender sender, String messageKey) {
        send(sender, messageKey, null, null);
    }

    private void send(CommandSender sender, String messageKey, String placeholder, String value) {
        String prefix = getConfig().getString("messages.prefix", "&dGhostCandy &8» &r");
        String message = getConfig().getString("messages." + messageKey, "&cСообщение не найдено: " + messageKey);
        if (placeholder != null && value != null) message = message.replace(placeholder, value);
        sender.sendMessage(color(prefix + message));
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private List<String> color(List<String> lines) {
        List<String> translated = new ArrayList<>();
        for (String line : lines) translated.add(color(line));
        return translated;
    }

    private Component component(String text) {
        return LEGACY.deserialize(text == null ? "" : text);
    }

    private static final class EggMenuHolder implements InventoryHolder {
        private final UUID owner;
        private final Map<Integer, String> tierSlots = new HashMap<>();
        private Inventory inventory;

        private EggMenuHolder(UUID owner) { this.owner = owner; }
        private void setInventory(Inventory inventory) { this.inventory = inventory; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final class HatchMenuHolder implements InventoryHolder {
        private final UUID owner;
        private final String tier;
        private Inventory inventory;

        private HatchMenuHolder(UUID owner, String tier) { this.owner = owner; this.tier = tier; }
        private void setInventory(Inventory inventory) { this.inventory = inventory; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final class ResultMenuHolder implements InventoryHolder {
        private final UUID owner;
        private final String tier;
        private final String petId;
        private Inventory inventory;

        private ResultMenuHolder(UUID owner, String tier, String petId) {
            this.owner = owner;
            this.tier = tier;
            this.petId = petId;
        }
        private void setInventory(Inventory inventory) { this.inventory = inventory; }
        @Override public Inventory getInventory() { return inventory; }
    }
}
