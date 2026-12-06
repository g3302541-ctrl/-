package net.ghostcandy.eggs;

import net.kyori.adventure.text.Component;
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
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class GhostCandyEggs extends JavaPlugin implements Listener {
    private static final String HEADER_GLYPHS = "\uE200\uE201\uE202\uE203\uE204";
    private static final String PICKAXE_GLYPH = "\uE204";
    private static final String[] TIERS = {"common", "rare", "mythic", "legendary"};

    private final Set<UUID> opening = new HashSet<>();
    private final Map<UUID, List<String>> pendingChoices = new HashMap<>();

    private NamespacedKey eggTierKey;
    private NamespacedKey pickaxeKey;
    private File playerDataFile;
    private FileConfiguration playerData;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        eggTierKey = new NamespacedKey(this, "egg_tier");
        pickaxeKey = new NamespacedKey(this, "egg_pickaxe");
        loadPlayerData();
        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("egg") != null) {
            getCommand("egg").setExecutor(this::handleCommand);
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
            getLogger().warning("EcoPets не найден. Яйца будут отображаться, но питомцев выдать не получится.");
        }
        getLogger().info("GhostCandyEggs загружен.");
    }

    @Override
    public void onDisable() {
        savePlayerData();
        opening.clear();
        pendingChoices.clear();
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
            openMenu(player);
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
            ItemStack item = type.equals("pickaxe") ? createPickaxe(amount) : createEgg(type, amount);
            giveItem(target, item);
            send(sender, "given", "%player%", target.getName());
            return true;
        }

        if (args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("ghostcandyeggs.admin")) {
                send(sender, "no-permission");
                return true;
            }
            reloadConfig();
            loadPlayerData();
            send(sender, "reloaded");
            return true;
        }

        send(sender, "usage");
        return true;
    }

    private String normalizeType(String input) {
        String value = input.toLowerCase();
        if (value.equals("pickaxe") || value.equals("key") || value.equals("кирка")) return "pickaxe";
        if (value.equals("common") || value.equals("обычное")) return "common";
        if (value.equals("rare") || value.equals("редкое")) return "rare";
        if (value.equals("mythic") || value.equals("мифическое")) return "mythic";
        if (value.equals("legendary") || value.equals("легендарное")) return "legendary";
        return null;
    }

    private void openMenu(Player player) {
        EggMenuHolder holder = new EggMenuHolder(player.getUniqueId());
        Inventory inventory = Bukkit.createInventory(holder, 54,
                Component.text(getConfig().getString("gui.title-glyphs", HEADER_GLYPHS)));
        holder.setInventory(inventory);

        Material background = Material.matchMaterial(getConfig().getString("gui.background-material", "BLACK_STAINED_GLASS_PANE"));
        if (background == null) background = Material.BLACK_STAINED_GLASS_PANE;
        ItemStack filler = simpleItem(background, " ", List.of());
        for (int slot = 18; slot < 54; slot++) {
            int column = slot % 9;
            if (column == 0 || column == 8 || slot >= 45) inventory.setItem(slot, filler);
        }

        ConfigurationSection slots = getConfig().getConfigurationSection("gui.egg-slots");
        for (String tier : TIERS) {
            int slot = slots == null ? defaultSlot(tier) : slots.getInt(tier, defaultSlot(tier));
            holder.tierSlots.put(slot, tier);
            inventory.setItem(slot, createMenuEgg(tier, countEggs(player, tier)));
        }

        int keySlot = getConfig().getInt("gui.pickaxe-slot", 31);
        inventory.setItem(keySlot, hasPickaxe(player)
                ? createPickaxe(1)
                : simpleItem(Material.BARRIER,
                getConfig().getString("items.no-pickaxe-name", "&cКирка не куплена"),
                getConfig().getStringList("items.no-pickaxe-lore")));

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
            case "common" -> 20;
            case "rare" -> 22;
            case "mythic" -> 24;
            case "legendary" -> 26;
            default -> 31;
        };
    }

    private ItemStack createMenuEgg(String tier, int amount) {
        ItemStack item = createEgg(tier, 1);
        ItemMeta meta = item.getItemMeta();
        ConfigurationSection section = getConfig().getConfigurationSection("tiers." + tier);
        String label = section == null ? tier : section.getString("display-name", tier);
        List<String> lore = new ArrayList<>();
        lore.add("&7В инвентаре: &f" + amount);
        lore.add("");
        if (section != null) lore.addAll(section.getStringList("contents-lore"));
        lore.add("");
        lore.add("&eНажмите, чтобы открыть яйцо.");
        meta.setDisplayName(color(label));
        meta.setLore(color(lore));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createEgg(String tier, int amount) {
        ConfigurationSection section = getConfig().getConfigurationSection("tiers." + tier);
        String model = section == null ? "ghostcandy:pet_egg_common" : section.getString("item-model", "ghostcandy:pet_egg_common");
        String name = section == null ? "&fЯйцо питомца" : section.getString("display-name", "&fЯйцо питомца");
        ItemStack item = new ItemStack(Material.PAPER, amount);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, model);
        meta.setDisplayName(color(name));
        meta.setLore(color(List.of("&7Яйцо для системы питомцев GhostCandy.", "&7Откройте через команду &f/egg&7.")));
        meta.getPersistentDataContainer().set(eggTierKey, PersistentDataType.STRING, tier);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createPickaxe(int amount) {
        ItemStack item = new ItemStack(Material.PAPER, amount);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, "ghostcandy:pet_pickaxe");
        meta.setDisplayName(color(getConfig().getString("items.pickaxe-name", "&6Золотая кирка для яиц")));
        meta.setLore(color(getConfig().getStringList("items.pickaxe-lore")));
        meta.getPersistentDataContainer().set(pickaxeKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private void applyItemModel(ItemMeta meta, String model) {
        NamespacedKey key = NamespacedKey.fromString(model);
        if (key != null) meta.setItemModel(key);
    }

    private ItemStack simpleItem(Material material, String displayName, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(displayName));
        meta.setLore(color(lore));
        item.setItemMeta(meta);
        return item;
    }

    private int countEggs(Player player, String tier) {
        int amount = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (tier.equals(getEggTier(item))) amount += item.getAmount();
        }
        return amount;
    }

    private boolean hasPickaxe(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (isPickaxe(item)) return true;
        }
        return false;
    }

    private String getEggTier(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(eggTierKey, PersistentDataType.STRING);
    }

    private boolean isPickaxe(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        Byte marker = item.getItemMeta().getPersistentDataContainer().get(pickaxeKey, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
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

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory top = event.getView().getTopInventory();
        int rawSlot = event.getRawSlot();

        if (top.getHolder() instanceof ChoiceMenuHolder holder) {
            event.setCancelled(true);
            if (rawSlot < 0 || rawSlot >= top.getSize()) return;
            String petId = holder.petSlots.get(rawSlot);
            if (petId != null) {
                completeChoice(player, holder.tier, petId);
            } else if (rawSlot == 26) {
                clearOpening(player.getUniqueId());
                player.closeInventory();
                openMenu(player);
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
            if (!hasPickaxe(player)) {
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
            List<String> availablePets = getAvailablePets(player, tier);
            if (availablePets.isEmpty()) {
                send(player, "no-rewards");
                return;
            }
            startOpening(player, tier, availablePets);
            return;
        }

        if (rawSlot == getConfig().getInt("gui.close-slot", 49)) {
            player.closeInventory();
            return;
        }
        if (rawSlot == getConfig().getInt("gui.pickaxe-slot", 31)) {
            send(player, hasPickaxe(player) ? "key-status-yes" : "key-status-no");
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof EggMenuHolder
                || event.getView().getTopInventory().getHolder() instanceof ChoiceMenuHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof ChoiceMenuHolder) {
            clearOpening(event.getPlayer().getUniqueId());
        }
    }

    private List<String> getAvailablePets(Player player, String tier) {
        ConfigurationSection rewards = getConfig().getConfigurationSection("tiers." + tier + ".rewards");
        if (rewards == null) return List.of();
        Set<String> alreadyOpened = new HashSet<>(playerData.getStringList("players." + player.getUniqueId() + ".pets"));
        Set<String> available = new LinkedHashSet<>();
        for (String petId : rewards.getKeys(false)) {
            if (!alreadyOpened.contains(petId) && petId.matches("[a-z0-9_]+")) available.add(petId);
        }
        return new ArrayList<>(available);
    }

    private void startOpening(Player player, String tier, List<String> availablePets) {
        UUID uuid = player.getUniqueId();
        opening.add(uuid);
        pendingChoices.put(uuid, new ArrayList<>(availablePets));
        player.closeInventory();
        send(player, "opening");

        List<String> frames = getConfig().getStringList("animation.frames." + tier);
        if (frames.isEmpty()) frames = defaultFrames(tier);
        final List<String> animationFrames = frames;
        long period = Math.max(2L, getConfig().getLong("animation.ticks-per-frame", 7L));

        new BukkitRunnable() {
            private int index = 0;

            @Override
            public void run() {
                if (!player.isOnline()) {
                    cancel();
                    clearOpening(uuid);
                    return;
                }
                String glyph = animationFrames.get(Math.min(index, animationFrames.size() - 1));
                String subtitle = color("&d" + PICKAXE_GLYPH + " &7Кирка раскрывает яйцо...");
                player.sendTitle(glyph, subtitle, 0, (int) period + 1, 0);
                player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.55f, 0.85f + (index * 0.12f));
                player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.1, 0), 5 + index, 0.35, 0.45, 0.35, 0.02);
                index++;
                if (index >= animationFrames.size()) {
                    cancel();
                    openChoiceMenu(player, tier, pendingChoices.getOrDefault(uuid, List.of()));
                }
            }
        }.runTaskTimer(this, 0L, period);
    }

    private void openChoiceMenu(Player player, String tier, List<String> pets) {
        if (pets.isEmpty()) {
            clearOpening(player.getUniqueId());
            send(player, "no-rewards");
            openMenuLater(player);
            return;
        }

        ChoiceMenuHolder holder = new ChoiceMenuHolder(tier);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                Component.text(getConfig().getString("choice-gui.title", "Выбор питомца")));
        holder.setInventory(inventory);
        ItemStack filler = simpleItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);

        int[] choiceSlots = pets.size() == 1 ? new int[]{13} : new int[]{11, 15};
        for (int i = 0; i < Math.min(pets.size(), choiceSlots.length); i++) {
            String petId = pets.get(i);
            int slot = choiceSlots[i];
            holder.petSlots.put(slot, petId);
            inventory.setItem(slot, createPetChoiceItem(petId));
        }

        inventory.setItem(22, simpleItem(Material.BOOK,
                "&dВыбери питомца",
                getConfig().getStringList("choice-gui.info-lore")));
        inventory.setItem(26, simpleItem(Material.BARRIER, "&cНазад", List.of("&7Яйцо останется у вас.")));
        player.sendTitle(color("&dЯйцо раскрыто"), color("&7Выберите одного из двух питомцев"), 0, 40, 10);
        player.openInventory(inventory);
    }

    private ItemStack createPetChoiceItem(String petId) {
        String display = getConfig().getString("pet-display-names." + petId, petId);
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        // Every pet has its own freshly generated GhostCandy icon in the resource pack.
        applyItemModel(meta, "ghostcandy:pet_" + petId);
        meta.setDisplayName(color(display));
        meta.setLore(color(List.of("&7Питомец будет добавлен в EcoPets.", "", "&eНажмите, чтобы выбрать.")));
        item.setItemMeta(meta);
        return item;
    }

    private void completeChoice(Player player, String tier, String petId) {
        UUID uuid = player.getUniqueId();
        List<String> allowed = pendingChoices.get(uuid);
        if (allowed == null || !allowed.contains(petId)) return;
        if (!hasPickaxe(player)) {
            clearOpening(uuid);
            player.closeInventory();
            send(player, "need-pickaxe");
            openMenuLater(player);
            return;
        }
        if (countEggs(player, tier) < 1) {
            clearOpening(uuid);
            player.closeInventory();
            send(player, "no-eggs");
            openMenuLater(player);
            return;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
            clearOpening(uuid);
            player.closeInventory();
            send(player, "ecopets-missing");
            openMenuLater(player);
            return;
        }

        List<String> owned = new ArrayList<>(playerData.getStringList("players." + uuid + ".pets"));
        if (owned.contains(petId)) {
            clearOpening(uuid);
            player.closeInventory();
            send(player, "already-have-pet");
            openMenuLater(player);
            return;
        }

        boolean accepted = Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                "ecopets give " + player.getName() + " " + petId);
        if (!accepted) {
            clearOpening(uuid);
            player.closeInventory();
            send(player, "grant-failed");
            openMenuLater(player);
            return;
        }

        if (!takeOneEgg(player, tier)) {
            clearOpening(uuid);
            player.closeInventory();
            send(player, "no-eggs");
            openMenuLater(player);
            return;
        }

        if (!owned.contains(petId)) owned.add(petId);
        playerData.set("players." + uuid + ".pets", owned);
        savePlayerData();
        clearOpening(uuid);
        player.closeInventory();

        String display = getConfig().getString("pet-display-names." + petId, petId);
        send(player, "reward", "%pet%", color(display));
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.1f);
        player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, player.getLocation().add(0, 1.0, 0), 24, 0.55, 0.7, 0.55, 0.1);
        player.sendTitle(color(display), color("&aПитомец добавлен в &f/pets"), 5, 35, 10);
        openMenuLater(player);
    }

    private void clearOpening(UUID uuid) {
        opening.remove(uuid);
        pendingChoices.remove(uuid);
    }

    private void openMenuLater(Player player) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (player.isOnline() && !opening.contains(player.getUniqueId())) openMenu(player);
            }
        }.runTaskLater(this, 35L);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        // Яйцо списывается только после выбора и успешной выдачи питомца, поэтому возврат не нужен.
        clearOpening(event.getPlayer().getUniqueId());
    }

    private List<String> defaultFrames(String tier) {
        return switch (tier) {
            case "common" -> List.of("\uE102", "\uE103", "\uE104", "\uE10C", "\uE110", "\uE111");
            case "rare" -> List.of("\uE112", "\uE113", "\uE114", "\uE11C", "\uE120", "\uE121");
            case "mythic" -> List.of("\uE132", "\uE133", "\uE134", "\uE13C", "\uE140", "\uE141");
            default -> List.of("\uE142", "\uE143", "\uE144", "\uE14C", "\uE150", "\uE151");
        };
    }

    private void loadPlayerData() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().warning("Не удалось создать папку данных.");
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

    private static final class EggMenuHolder implements InventoryHolder {
        private final UUID owner;
        private final Map<Integer, String> tierSlots = new HashMap<>();
        private Inventory inventory;

        private EggMenuHolder(UUID owner) {
            this.owner = owner;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class ChoiceMenuHolder implements InventoryHolder {
        private final String tier;
        private final Map<Integer, String> petSlots = new HashMap<>();
        private Inventory inventory;

        private ChoiceMenuHolder(String tier) {
            this.tier = tier;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
