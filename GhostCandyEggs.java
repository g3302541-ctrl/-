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
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * GhostCandyEggs 2.2.2 — Paper 1.21.4 / Java 21.
 * Eggs are physical inventory items. The pickaxe is a stack of virtual one-use keys.
 * GUI egg/pickaxe models deliberately reuse the exact models used by the DeluxeMenus shop.
 */
public final class GhostCandyEggs extends JavaPlugin implements Listener {
    private static final String[] TIERS = {"common", "rare", "mythic", "legendary"};
    private static final int HATCH_FRAME_COUNT = 11;
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final Set<UUID> opening = new HashSet<>();
    private final Set<UUID> claiming = new HashSet<>();
    private final Map<UUID, BukkitTask> hatchTasks = new HashMap<>();

    private NamespacedKey eggTierKey;
    private NamespacedKey legacyPickaxeKey;
    private File playerDataFile;
    private FileConfiguration playerData;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        eggTierKey = new NamespacedKey(this, "egg_tier");
        legacyPickaxeKey = new NamespacedKey(this, "egg_pickaxe");
        loadPlayerData();
        migrateOldKeyFields();
        installMissingEcoPetsDefinitions();
        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("egg") != null) getCommand("egg").setExecutor(this::handleCommand);
        getLogger().info("GhostCandyEggs 2.2.2 enabled. GUI uses the same shop_egg_* models; pickaxe is virtual and single-use.");
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : hatchTasks.values()) task.cancel();
        hatchTasks.clear();
        opening.clear();
        claiming.clear();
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

        if (args[0].equalsIgnoreCase("version")) {
            send(sender, "version", "%version%", getDescription().getVersion());
            return true;
        }

        if (args[0].equalsIgnoreCase("status") && sender instanceof Player player) {
            send(player, "status-eggs", "%common%", String.valueOf(countEggs(player, "common")),
                    "%rare%", String.valueOf(countEggs(player, "rare")),
                    "%mythic%", String.valueOf(countEggs(player, "mythic")),
                    "%legendary%", String.valueOf(countEggs(player, "legendary")),
                    "%keys%", String.valueOf(getVirtualKeyCharges(player.getUniqueId())));
            List<String> missingPetIds = new ArrayList<>();
            for (String tier : TIERS) {
                for (String petId : configuredRewards(tier)) {
                    if (!hasEcoPetsDefinition(petId)) missingPetIds.add(petId);
                }
            }
            send(player, "status-pets", "%ecopets%", String.valueOf(Bukkit.getPluginManager().isPluginEnabled("EcoPets")),
                    "%missing%", missingPetIds.isEmpty() ? "нет" : String.join(", ", missingPetIds));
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
            int amount = parseAmount(args, 3, 1);
            if (amount < 1 || amount > 64) {
                send(sender, "invalid-amount");
                return true;
            }

            migrateLegacyPickaxe(target);
            if (type.equals("pickaxe")) {
                int total = addVirtualKeys(target, amount);
                send(target, "virtual-key-added", "%amount%", String.valueOf(total));
                if (!sender.equals(target)) {
                    send(sender, "given-keys", "%player%", target.getName(), "%amount%", String.valueOf(amount), "%total%", String.valueOf(total));
                }
            } else {
                giveItem(target, createEgg(type, amount));
                send(sender, "given-eggs", "%player%", target.getName(), "%amount%", String.valueOf(amount), "%type%", getConfig().getString("tiers." + type + ".display-name", type));
            }
            return true;
        }

        if (args[0].equalsIgnoreCase("take")) {
            if (!sender.hasPermission("ghostcandyeggs.admin")) {
                send(sender, "no-permission");
                return true;
            }
            if (args.length < 3 || !args[2].equalsIgnoreCase("pickaxe")) {
                send(sender, "usage");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                send(sender, "player-not-found");
                return true;
            }
            int amount = parseAmount(args, 3, 1);
            if (amount < 1 || amount > 64) {
                send(sender, "invalid-amount");
                return true;
            }
            String path = playerPath(target.getUniqueId()) + ".virtual-key-charges";
            int current = playerData.getInt(path, 0);
            int remaining = Math.max(0, current - amount);
            playerData.set(path, remaining);
            savePlayerData();
            send(sender, "taken-keys", "%player%", target.getName(), "%amount%", String.valueOf(current - remaining), "%total%", String.valueOf(remaining));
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

    private int parseAmount(String[] args, int index, int fallback) {
        if (args.length <= index) return fallback;
        try {
            return Integer.parseInt(args[index]);
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private String normalizeType(String input) {
        String value = input.toLowerCase(Locale.ROOT);
        if (value.equals("pickaxe") || value.equals("key") || value.equals("кирка") || value.equals("ключ")) return "pickaxe";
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
        int size = validGuiSize(getConfig().getInt("gui.size", 54), 54);
        Inventory inventory = Bukkit.createInventory(holder, size,
                component(getConfig().getString("gui.title", "&8GhostCandy &7| &dЯйца питомцев")));
        holder.setInventory(inventory);
        fillMainMenu(inventory);
        int headerSlot = getConfig().getInt("gui.header-slot", 4);
        inventory.setItem(headerSlot, simpleItem(Material.AMETHYST_SHARD,
                getConfig().getString("items.header-name", "&d&lGHOSTCANDY EGGS"),
                getConfig().getStringList("items.header-lore")));

        ConfigurationSection slots = getConfig().getConfigurationSection("gui.egg-slots");
        for (String tier : TIERS) {
            int slot = slots == null ? defaultSlot(tier) : slots.getInt(tier, defaultSlot(tier));
            if (slot < 0 || slot >= inventory.getSize()) continue;
            holder.tierSlots.put(slot, tier);
            inventory.setItem(slot, createMenuEgg(tier, countEggs(player, tier)));
        }

        int keySlot = getConfig().getInt("gui.pickaxe-slot", 40);
        inventory.setItem(keySlot, createVirtualPickaxeDisplay(getVirtualKeyCharges(uuid)));

        int infoSlot = getConfig().getInt("gui.info-slot", 49);
        inventory.setItem(infoSlot, simpleItem(Material.ENCHANTED_BOOK,
                getConfig().getString("items.info-name", "&dКак открыть яйцо"),
                getConfig().getStringList("items.info-lore")));

        int closeSlot = getConfig().getInt("gui.close-slot", 53);
        inventory.setItem(closeSlot, simpleItem(Material.BARRIER,
                getConfig().getString("items.close-name", "&cЗакрыть меню"),
                List.of("&7Нажмите, чтобы закрыть меню.")));

        player.openInventory(inventory);
    }

    private void fillMainMenu(Inventory inventory) {
        Material background = matchMaterial("gui.background-material", Material.BLACK_STAINED_GLASS_PANE);
        Material trim = matchMaterial("gui.trim-material", Material.PURPLE_STAINED_GLASS_PANE);
        ItemStack filler = simpleItem(background, " ", List.of());
        ItemStack border = simpleItem(trim, " ", List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int row = slot / 9;
            int col = slot % 9;
            boolean edge = row == 0 || row == 5 || col == 0 || col == 8;
            inventory.setItem(slot, edge ? border : filler);
        }
    }

    private Material matchMaterial(String path, Material fallback) {
        Material material = Material.matchMaterial(getConfig().getString(path, fallback.name()));
        return material == null ? fallback : material;
    }

    private int validGuiSize(int requested, int fallback) {
        return requested >= 9 && requested <= 54 && requested % 9 == 0 ? requested : fallback;
    }


    private int defaultSlot(String tier) {
        return switch (tier) {
            case "common" -> 20;
            case "rare" -> 22;
            case "mythic" -> 24;
            case "legendary" -> 26;
            default -> 31;
        };
    }

    private ItemStack createMenuEgg(String tier, int amount) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, getConfig().getString("gui.item-models." + tier, "ghostcandy:shop_egg_" + tier));
        String display = getConfig().getString("tiers." + tier + ".display-name", "&fЯйцо питомца");
        meta.setDisplayName(color(display));
        List<String> lore = new ArrayList<>();
        lore.add("&7В инвентаре: &f" + amount);
        lore.add("");
        lore.addAll(getConfig().getStringList("tiers." + tier + ".contents-lore"));
        lore.add("");
        lore.add(amount > 0 ? "&aНажмите, чтобы открыть яйцо." : "&cУ вас пока нет такого яйца.");
        lore.add("&7Требуется один виртуальный ключ.");
        meta.setLore(color(lore));
        item.setItemMeta(meta);
        return item;
    }

    /** The pickaxe icon exists only inside this GUI. No pickaxe ItemStack is ever given to a player. */
    private ItemStack createVirtualPickaxeDisplay(int charges) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, getConfig().getString("gui.item-models.pickaxe", "ghostcandy:shop_egg_pickaxe"));
        meta.setDisplayName(color(charges > 0
                ? getConfig().getString("items.key-ready-name", "&6Виртуальная золотая кирка")
                : getConfig().getString("items.key-locked-name", "&cВиртуальных ключей нет")));
        List<String> lore = new ArrayList<>();
        lore.add(charges > 0 ? "&aДоступно ключей: &f" + charges : "&cДоступно ключей: &f0");
        lore.add("");
        lore.add("&7Это виртуальная кирка — не предмет.");
        lore.add("&7Один заряд открывает одно яйцо.");
        lore.add("&7Заряд списывается после получения питомца.");
        meta.setLore(color(lore));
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
        if (key == null) {
            getLogger().warning("Некорректный item model в config.yml: " + model);
            return;
        }
        meta.setItemModel(key);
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
        ItemMeta meta = item.getItemMeta();
        String tagged = meta.getPersistentDataContainer().get(eggTierKey, PersistentDataType.STRING);
        if (isTier(tagged)) return tagged;

        NamespacedKey model = meta.getItemModel();
        if (model != null && model.getNamespace().equalsIgnoreCase("ghostcandy")) {
            String path = model.getKey().toLowerCase(Locale.ROOT);
            for (String tier : TIERS) {
                if (path.equals("pet_egg_" + tier) || path.equals("shop_egg_" + tier)) {
                    meta.getPersistentDataContainer().set(eggTierKey, PersistentDataType.STRING, tier);
                    item.setItemMeta(meta);
                    return tier;
                }
            }
        }

        // Compatibility with older server-side egg stacks that had a name but no PDC tag.
        if (meta.hasDisplayName()) {
            String name = ChatColor.stripColor(meta.getDisplayName()).toLowerCase(Locale.ROOT);
            if (name.contains("обычное яйцо")) return "common";
            if (name.contains("редкое яйцо")) return "rare";
            if (name.contains("мифическое яйцо")) return "mythic";
            if (name.contains("легендарное яйцо")) return "legendary";
        }
        return null;
    }

    private boolean isTier(String tier) {
        if (tier == null) return false;
        for (String candidate : TIERS) if (candidate.equals(tier)) return true;
        return false;
    }

    private boolean takeOneEgg(Player player, String tier) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (!tier.equals(getEggTier(item))) continue;
            if (item == null) continue;
            ItemStack updated = item.clone();
            ItemMeta meta = updated.getItemMeta();
            meta.getPersistentDataContainer().set(eggTierKey, PersistentDataType.STRING, tier);
            updated.setItemMeta(meta);
            if (updated.getAmount() <= 1) player.getInventory().setItem(slot, null);
            else {
                updated.setAmount(updated.getAmount() - 1);
                player.getInventory().setItem(slot, updated);
            }
            return true;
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

    private int getVirtualKeyCharges(UUID uuid) {
        return Math.max(0, playerData.getInt(playerPath(uuid) + ".virtual-key-charges", 0));
    }

    private int addVirtualKeys(Player player, int amount) {
        String path = playerPath(player.getUniqueId()) + ".virtual-key-charges";
        int total = Math.min(1_000_000, getVirtualKeyCharges(player.getUniqueId()) + amount);
        playerData.set(path, total);
        savePlayerData();
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.65f, 1.15f);
        return total;
    }

    private boolean consumeVirtualKey(UUID uuid) {
        String path = playerPath(uuid) + ".virtual-key-charges";
        int charges = getVirtualKeyCharges(uuid);
        if (charges <= 0) return false;
        playerData.set(path, charges - 1);
        return true;
    }

    private void migrateOldKeyFields() {
        ConfigurationSection players = playerData.getConfigurationSection("players");
        if (players == null) return;
        boolean changed = false;
        for (String uuid : players.getKeys(false)) {
            String base = "players." + uuid;
            if (!playerData.contains(base + ".virtual-key-charges") && playerData.getBoolean(base + ".virtual-pickaxe", false)) {
                playerData.set(base + ".virtual-key-charges", 1);
                changed = true;
            }
            if (playerData.contains(base + ".virtual-pickaxe")) {
                playerData.set(base + ".virtual-pickaxe", null);
                changed = true;
            }
            // Old v2 stored pet unlocks in `pets`; preserve them to avoid re-granting duplicates.
            List<String> oldPets = playerData.getStringList(base + ".pets");
            List<String> newPets = playerData.getStringList(base + ".claimed-pets");
            if (!oldPets.isEmpty()) {
                Set<String> merged = new LinkedHashSet<>(newPets);
                merged.addAll(oldPets);
                playerData.set(base + ".claimed-pets", new ArrayList<>(merged));
                changed = true;
            }
        }
        if (changed) savePlayerData();
    }

    /** Convert old physical GhostCandy pickaxes into virtual charges and remove the actual item. */
    private void migrateLegacyPickaxe(Player player) {
        int removedAmount = 0;
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (isLegacyPickaxe(item)) {
                removedAmount += Math.max(1, item.getAmount());
                player.getInventory().setItem(slot, null);
            }
        }
        ItemStack[] enderContents = player.getEnderChest().getContents();
        for (int slot = 0; slot < enderContents.length; slot++) {
            ItemStack item = enderContents[slot];
            if (isLegacyPickaxe(item)) {
                removedAmount += Math.max(1, item.getAmount());
                player.getEnderChest().setItem(slot, null);
            }
        }
        String base = playerPath(player.getUniqueId());
        int oldVirtual = playerData.getBoolean(base + ".virtual-pickaxe", false) ? 1 : 0;
        int current = getVirtualKeyCharges(player.getUniqueId());
        if (removedAmount > 0 || oldVirtual > 0) {
            int migrated = Math.max(current, oldVirtual) + removedAmount;
            playerData.set(base + ".virtual-key-charges", migrated);
            playerData.set(base + ".virtual-pickaxe", null);
            savePlayerData();
            send(player, "legacy-pickaxe-migrated", "%amount%", String.valueOf(migrated));
        }
    }

    private boolean isLegacyPickaxe(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        Byte marker = meta.getPersistentDataContainer().get(legacyPickaxeKey, PersistentDataType.BYTE);
        if (marker != null && marker == (byte) 1) return true;
        NamespacedKey model = meta.getItemModel();
        if (model != null && model.getNamespace().equalsIgnoreCase("ghostcandy")
                && (model.getKey().equalsIgnoreCase("pet_pickaxe") || model.getKey().equalsIgnoreCase("shop_egg_pickaxe"))) return true;
        if (item.getType() == Material.GOLDEN_PICKAXE) {
            String name = meta.hasDisplayName()
                    ? ChatColor.stripColor(meta.getDisplayName()).toLowerCase(Locale.ROOT) : "";
            if (name.contains("ghostcandy") || name.contains("для яиц") || name.contains("egg pickaxe")
                    || name.equals("золотая кирка") || name.contains("виртуальная кирка")) return true;
            if (meta.hasLore()) {
                for (String line : meta.getLore()) {
                    String plain = ChatColor.stripColor(line).toLowerCase(Locale.ROOT);
                    if (plain.contains("ghostcandy") || plain.contains("открытия яиц") || plain.contains("egg pickaxe")) return true;
                }
            }
        }
        return false;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Player player = event.getPlayer();
            if (!player.isOnline()) return;
            migrateLegacyPickaxe(player);
            String pending = playerData.getString(playerPath(player.getUniqueId()) + ".pending.pet");
            if (pending != null) send(player, "pending-reward-on-join");
        }, 1L);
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
                if (rawSlot == getConfig().getInt("result-gui.claim-slot", 22)) claimPet(player, holder.tier, holder.petId);
            }
            return;
        }

        if (!(top.getHolder() instanceof EggMenuHolder holder)) return;
        event.setCancelled(true);
        if (rawSlot < 0 || rawSlot >= top.getSize()) return;
        if (!holder.owner.equals(player.getUniqueId())) return;

        String tier = holder.tierSlots.get(rawSlot);
        if (tier != null) {
            if (playerData.getString(playerPath(player.getUniqueId()) + ".pending.pet") != null) {
                openMainMenu(player);
                return;
            }
            if (countEggs(player, tier) < 1) {
                send(player, "no-eggs");
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.55f, 1.0f);
                return;
            }
            if (getVirtualKeyCharges(player.getUniqueId()) < 1) {
                send(player, "need-key");
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.55f, 1.0f);
                return;
            }
            if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
                send(player, "ecopets-missing");
                return;
            }
            beginHatch(player, tier);
            return;
        }

        if (rawSlot == getConfig().getInt("gui.close-slot", 53)) {
            player.closeInventory();
        } else if (rawSlot == getConfig().getInt("gui.pickaxe-slot", 40)) {
            send(player, "key-status", "%amount%", String.valueOf(getVirtualKeyCharges(player.getUniqueId())));
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof EggMenuHolder || holder instanceof HatchMenuHolder || holder instanceof ResultMenuHolder) {
            event.setCancelled(true);
        }
    }

    private List<String> configuredRewards(String tier) {
        List<String> ids = getConfig().getStringList("pets.rewards." + tier);
        if (!ids.isEmpty()) return ids.stream().filter(id -> id.matches("[a-z0-9_]+" )).toList();
        // Backward compatibility with old list and weighted-map config formats.
        List<String> legacyList = getConfig().getStringList("tiers." + tier + ".rewards");
        if (!legacyList.isEmpty()) return legacyList.stream().filter(id -> id.matches("[a-z0-9_]+" )).toList();
        ConfigurationSection legacyMap = getConfig().getConfigurationSection("tiers." + tier + ".rewards");
        if (legacyMap != null) return legacyMap.getKeys(false).stream().filter(id -> id.matches("[a-z0-9_]+" )).toList();
        return List.of();
    }

    private List<String> getClaimedPetIds(UUID uuid) {
        Set<String> combined = new LinkedHashSet<>(playerData.getStringList(playerPath(uuid) + ".claimed-pets"));
        return new ArrayList<>(combined);
    }

    private File getEcoPetsPetsFolder() {
        Plugin ecoPets = Bukkit.getPluginManager().getPlugin("EcoPets");
        if (ecoPets == null) return null;
        return new File(ecoPets.getDataFolder(), "pets");
    }

    /**
     * Install the eight pet YAML files shipped with this plugin when EcoPets does not
     * already have them. Existing server-side pet configs are never overwritten.
     */
    private void installMissingEcoPetsDefinitions() {
        Plugin ecoPets = Bukkit.getPluginManager().getPlugin("EcoPets");
        if (ecoPets == null || !ecoPets.isEnabled()) {
            getLogger().warning("EcoPets is not enabled. Pet definitions cannot be installed yet.");
            return;
        }
        File folder = new File(ecoPets.getDataFolder(), "pets");
        if (!folder.exists() && !folder.mkdirs()) {
            getLogger().severe("Could not create EcoPets pets folder: " + folder.getAbsolutePath());
            return;
        }
        String[] ids = {"tiger", "skeleton", "blaze", "sea_serpent", "ravager", "vampire", "mancubus", "ghost_wisp"};
        int installed = 0;
        for (String id : ids) {
            File target = new File(folder, id + ".yml");
            if (target.exists()) continue;
            try (InputStream input = getResource("ecopets-pets/" + id + ".yml")) {
                if (input == null) {
                    getLogger().warning("Bundled EcoPets definition is missing: " + id + ".yml");
                    continue;
                }
                java.nio.file.Files.copy(input, target.toPath());
                installed++;
                getLogger().info("Installed missing EcoPets pet config: " + id + ".yml");
            } catch (IOException exception) {
                getLogger().severe("Could not install EcoPets pet config " + id + ": " + exception.getMessage());
            }
        }
        final int installedCount = installed;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
                boolean accepted = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ecopets reload");
                getLogger().info("Requested EcoPets pet-config reload. Newly installed files: " + installedCount + " (command accepted=" + accepted + ").");
            }
        }, 1L);
    }

    
    private boolean hasEcoPetsDefinition(String petId) {
        File folder = getEcoPetsPetsFolder();
        if (folder == null || !folder.isDirectory()) return false;
        try (Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(folder.toPath())) {
            return paths.filter(path -> path.getFileName().toString().equalsIgnoreCase(petId + ".yml"))
                    .filter(java.nio.file.Files::isRegularFile)
                    .anyMatch(path -> YamlConfiguration.loadConfiguration(path.toFile()).contains("name"));
        } catch (IOException exception) {
            getLogger().warning("Не удалось проверить конфиг EcoPets для " + petId + ": " + exception.getMessage());
            return false;
        }
    }

    private String selectNextPet(Player player, String tier) {
        List<String> configured = configuredRewards(tier);
        if (configured.isEmpty()) return null;
        List<String> claimed = getClaimedPetIds(player.getUniqueId());
        int validConfigCount = 0;
        List<String> available = new ArrayList<>();
        for (String id : configured) {
            if (!hasEcoPetsDefinition(id)) continue;
            validConfigCount++;
            if (!claimed.contains(id)) available.add(id);
        }
        if (validConfigCount == 0) return null;
        if (available.isEmpty()) {
            return validConfigCount < configured.size() ? "__MISSING_CONFIG__" : "__ALL_CLAIMED__";
        }

        // Predictable rotation: first configured unclaimed pet, then the next. No chance roll.
        String cursorPath = playerPath(player.getUniqueId()) + ".reward-cursor." + tier;
        int cursor = Math.floorMod(playerData.getInt(cursorPath, 0), available.size());
        String selected = available.get(cursor);
        int next = (cursor + 1) % available.size();
        playerData.set(cursorPath, next);
        playerData.set(playerPath(player.getUniqueId()) + ".pending.reward-index", next);
        savePlayerData();
        return selected;
    }

    private void beginHatch(Player player, String tier) {
        UUID uuid = player.getUniqueId();
        if (countEggs(player, tier) < 1) {
            send(player, "no-eggs");
            return;
        }
        if (getVirtualKeyCharges(uuid) < 1) {
            send(player, "need-key");
            return;
        }
        String petId = selectNextPet(player, tier);
        if (petId == null) {
            List<String> ids = configuredRewards(tier);
            String missing = ids.stream().filter(id -> !hasEcoPetsDefinition(id)).findFirst().orElse(tier);
            send(player, ids.isEmpty() ? "all-pet-configs-missing" : "pet-config-missing", "%pet%", missing);
            return;
        }
        if (petId.equals("__MISSING_CONFIG__")) {
            send(player, "some-pet-configs-missing");
            return;
        }
        if (petId.equals("__ALL_CLAIMED__")) {
            send(player, "all-pets-unlocked");
            return;
        }
        String path = playerPath(uuid) + ".pending";
        playerData.set(path + ".tier", tier);
        playerData.set(path + ".pet", petId);
        playerData.set(path + ".stage", "hatching");
        savePlayerData();
        opening.add(uuid);
        openHatchMenu(player, tier);

        int interval = Math.max(1, getConfig().getInt("animation.frame-interval-ticks", 4));
        BukkitTask task = new BukkitRunnable() {
            private int frame = 1;

            @Override
            public void run() {
                if (!player.isOnline()) {
                    cancelHatchTask(uuid);
                    return;
                }
                if (frame < HATCH_FRAME_COUNT) {
                    if (isViewingHatchMenu(player)) updateHatchFrame(player, tier, frame);
                    frame++;
                    return;
                }
                cancelHatchTask(uuid);
                playerData.set(path + ".stage", "claim");
                savePlayerData();
                if (isViewingHatchMenu(player)) openResultMenu(player, tier, petId);
            }
        }.runTaskTimer(this, interval, interval);
        hatchTasks.put(uuid, task);
    }

    private void openHatchMenu(Player player, String tier) {
        HatchMenuHolder holder = new HatchMenuHolder(player.getUniqueId(), tier);
        int size = validGuiSize(getConfig().getInt("hatch-gui.size", 27), 27);
        Inventory inventory = Bukkit.createInventory(holder, size,
                component(getConfig().getString("hatch-gui.title", "&8GhostCandy &7| &dРазбитие яйца")));
        holder.setInventory(inventory);
        fillDecorativeFrame(inventory);
        inventory.setItem(getConfig().getInt("hatch-gui.frame-slot", 13), createHatchFrameItem(tier, 0));
        inventory.setItem(22, simpleItem(Material.CLOCK, "&dЯйцо раскрывается...", List.of("&7Анимация идёт прямо в этом меню.", "&7Подождите завершения.")));
        player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.75f, 0.9f);
        player.openInventory(inventory);
    }

    private void fillDecorativeFrame(Inventory inventory) {
        ItemStack dark = simpleItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        ItemStack trim = simpleItem(Material.PURPLE_STAINED_GLASS_PANE, " ", List.of());
        int rows = inventory.getSize() / 9;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int row = slot / 9;
            int col = slot % 9;
            inventory.setItem(slot, (row == 0 || row == rows - 1 || col == 0 || col == 8) ? trim : dark);
        }
    }

    private ItemStack createHatchFrameItem(String tier, int frame) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, "ghostcandy:hatch_egg_" + tier + "_frame_" + frame);
        meta.setDisplayName(color(getConfig().getString("hatch-gui.frame-name", "&dЯйцо трескается...")));
        meta.setLore(color(getConfig().getStringList("hatch-gui.frame-lore")));
        item.setItemMeta(meta);
        return item;
    }

    private void updateHatchFrame(Player player, String tier, int frame) {
        Inventory top = player.getOpenInventory().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (holder instanceof HatchMenuHolder hatchHolder && hatchHolder.owner.equals(player.getUniqueId()) && hatchHolder.tier.equals(tier)) {
            top.setItem(getConfig().getInt("hatch-gui.frame-slot", 13), createHatchFrameItem(tier, frame));
            player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.16f, 0.8f + frame * 0.045f);
            if (frame == 4 || frame == 7 || frame == 9) {
                player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.0, 0), 6, 0.20, 0.22, 0.20, 0.01);
            }
        }
    }

    private void openResultMenu(Player player, String tier, String petId) {
        ResultMenuHolder holder = new ResultMenuHolder(player.getUniqueId(), tier, petId);
        int size = validGuiSize(getConfig().getInt("result-gui.size", 27), 27);
        Inventory inventory = Bukkit.createInventory(holder, size,
                component(getConfig().getString("result-gui.title", "&8GhostCandy &7| &aВаш питомец")));
        holder.setInventory(inventory);
        fillDecorativeFrame(inventory);

        String display = getConfig().getString("pet-display-names." + petId, petId);
        ItemStack reward = new ItemStack(Material.PAPER);
        ItemMeta rewardMeta = reward.getItemMeta();
        applyItemModel(rewardMeta, "ghostcandy:pet_" + petId);
        rewardMeta.setDisplayName(color(display));
        rewardMeta.setLore(color(List.of("&7Этот питомец достался из яйца.", "&7Нажмите кнопку ниже, чтобы добавить его в EcoPets.")));
        reward.setItemMeta(rewardMeta);
        inventory.setItem(getConfig().getInt("result-gui.pet-slot", 13), reward);

        inventory.setItem(getConfig().getInt("result-gui.claim-slot", 22), simpleItem(Material.LIME_DYE,
                getConfig().getString("result-gui.claim-name", "&a&lЗАБРАТЬ ПИТОМЦА"),
                getConfig().getStringList("result-gui.claim-lore")));
        inventory.setItem(getConfig().getInt("result-gui.info-slot", 18), simpleItem(Material.BOOK, "&dРезультат открытия",
                List.of("&7Яйцо: " + getConfig().getString("tiers." + tier + ".display-name", tier),
                        "&7Питомец: " + display,
                        "&8После выдачи спишутся яйцо и один ключ.")));
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.15f);
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.0, 0), 18, 0.35, 0.4, 0.35, 0.02);
        player.openInventory(inventory);
    }

    private void claimPet(Player player, String tier, String petId) {
        UUID uuid = player.getUniqueId();
        if (!claiming.add(uuid)) return;
        try {
            String path = playerPath(uuid);
            String pendingTier = playerData.getString(path + ".pending.tier");
            String pendingPet = playerData.getString(path + ".pending.pet");
            if (pendingTier == null || pendingPet == null || !pendingTier.equals(tier) || !pendingPet.equals(petId)) {
                send(player, "no-pending-reward");
                openMainMenu(player);
                return;
            }
            if (getVirtualKeyCharges(uuid) < 1) {
                send(player, "pending-key-missing");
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
            if (getClaimedPetIds(uuid).contains(petId)) {
                playerData.set(path + ".pending", null);
                savePlayerData();
                send(player, "all-pets-unlocked");
                opening.remove(uuid);
                player.closeInventory();
                openMainMenu(player);
                return;
            }

            // EcoPets documents this command as /ecopets give <player> <pet-id>.
            boolean dispatched = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ecopets give " + player.getName() + " " + petId);
            if (!dispatched) {
                send(player, "grant-failed");
                return;
            }

            // Commit costs only after the EcoPets command is accepted.
            if (!takeOneEgg(player, tier)) {
                send(player, "no-eggs");
                return;
            }
            if (!consumeVirtualKey(uuid)) {
                // Defensive rollback: restore the egg if an administrator removed the key mid-hatch.
                giveItem(player, createEgg(tier, 1));
                send(player, "pending-key-missing");
                return;
            }
            List<String> claimed = new ArrayList<>(getClaimedPetIds(uuid));
            claimed.add(petId);
            playerData.set(path + ".claimed-pets", claimed);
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
        } finally {
            claiming.remove(uuid);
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
        }.runTaskLater(this, 24L);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        cancelHatchTask(event.getPlayer().getUniqueId());
        claiming.remove(event.getPlayer().getUniqueId());
    }

    private String playerPath(UUID uuid) {
        return "players." + uuid;
    }

    private void loadPlayerData() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) getLogger().warning("Не удалось создать папку данных GhostCandyEggs.");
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
        send(sender, messageKey, new String[0]);
    }

    private void send(CommandSender sender, String messageKey, String... replacements) {
        String prefix = getConfig().getString("messages.prefix", "&dGhostCandy &8» &r");
        String message = getConfig().getString("messages." + messageKey, "&cСообщение не найдено: " + messageKey);
        for (int i = 0; i + 1 < replacements.length; i += 2) message = message.replace(replacements[i], replacements[i + 1]);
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
