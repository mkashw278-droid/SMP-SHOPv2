package com.smpshop;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;

public final class SmpShop extends JavaPlugin {
    private Economy economy;
    private Catalog catalog;
    private Menus menus;

    @Override
    public void onEnable() {
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            getLogger().severe("No Vault economy found! Install Vault + an economy plugin (e.g. EssentialsX).");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        economy = rsp.getProvider();

        catalog = new Catalog(this);
        catalog.load();
        menus = new Menus(this);

        ShopCommand cmd = new ShopCommand(this);
        getCommand("shop").setExecutor(cmd);
        getCommand("shop").setTabCompleter(cmd);
        getServer().getPluginManager().registerEvents(new ShopListener(this), this);
        getLogger().info("SMP-SHOP enabled.");
    }

    public void reloadShop() {
        reloadConfig();
        catalog.load();
    }

    public Economy economy() { return economy; }
    public Catalog catalog() { return catalog; }
    public Menus menus() { return menus; }

    public double sellPercent() {
        return getConfig().getDouble("sell-percent", 50.0) / 100.0;
    }

    public void msg(Player p, String key, String... kv) {
        String s = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < kv.length; i += 2) s = s.replace(kv[i], kv[i + 1]);
        p.sendMessage(Menus.c(s));
        switch (key) {
            case "bought":
            case "sold":
                p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.2f);
                break;
            case "no-money":
            case "no-space":
            case "nothing-to-sell":
            case "not-sellable":
            case "no-permission":
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1f);
                break;
            default:
                break;
        }
    }
}

record ShopItem(String key, ItemStack stack, double price, boolean sellable, int slot) {
}

record Category(String id, String title, Material icon, boolean custom,
                       List<ShopItem> items, List<Category> children) {
}

final class ShopHolder implements InventoryHolder {
    public Inventory inventory;
    public final Map<Integer, ShopItem> items = new HashMap<>();
    public final Map<Integer, Category> links = new HashMap<>();
    public int backSlot = -1;
    public int prevSlot = -1;
    public int nextSlot = -1;
    public int closeSlot = -1;
    public int page = 0;
    public Category owner;   // category shown in this menu (null = main menu)
    public Category parent;  // where "Back" goes (null = main menu)

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}

final class Menus {
    private static final int SIZE = 54;
    private static final int PER_PAGE = 45;
    private final SmpShop plugin;

    public Menus(SmpShop plugin) {
        this.plugin = plugin;
    }

    public static Component c(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s)
                .decoration(TextDecoration.ITALIC, false);
    }

    // ---------- small helpers ----------

    private ItemStack named(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(c(name));
        if (lore.length > 0) {
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(c(s));
            meta.lore(l);
        }
        it.setItemMeta(meta);
        return it;
    }

    private ItemStack pane(Material m) {
        return named(m, " ");
    }

    private void fill(Inventory inv, boolean bottomBar, boolean ring) {
        ItemStack gray = pane(Material.GRAY_STAINED_GLASS_PANE);
        ItemStack black = pane(Material.BLACK_STAINED_GLASS_PANE);
        for (int i = 0; i < SIZE; i++) {
            boolean edge = i < 9 || i >= 45 || i % 9 == 0 || i % 9 == 8;
            boolean bar = bottomBar && i >= 45;
            inv.setItem(i, (bar || (ring && edge)) ? black : gray);
        }
    }

    private static String color(String id) {
        switch (id) {
            case "farm": return "&a";
            case "redstone": return "&c";
            case "food": return "&6";
            case "gear": return "&b";
            case "nether": return "&4";
            case "end": return "&5";
            case "blocks": return "&e";
            case "op": return "&d";
            default: return "&e";
        }
    }

    private static int countOf(Category cat) {
        if (cat.children().isEmpty()) return cat.items().size();
        int n = 0;
        for (Category k : cat.children()) n += k.items().size();
        return n;
    }

    private void show(Player p, ShopHolder h) {
        p.openInventory(h.inventory);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1f);
    }

    // ---------- main menu ----------

    public void openMain(Player p) {
        ShopHolder h = new ShopHolder();
        h.inventory = Bukkit.createInventory(h, SIZE, c("&8SMP Shop"));
        fill(h.inventory, false, true);

        h.inventory.setItem(4, named(Material.NETHER_STAR, "&6&lSMP SHOP", "&7Choose a category"));

        int[] slots = {19, 21, 23, 25, 37, 39, 41, 43};
        int n = 0;
        for (Category cat : plugin.catalog().all()) {
            if (n >= slots.length) break;
            int slot = slots[n++];
            h.inventory.setItem(slot, named(cat.icon(), color(cat.id()) + "&l" + cat.title(),
                    "&7Items: &f" + countOf(cat), "", "&e» Click to open"));
            h.links.put(slot, cat);
        }
        h.closeSlot = 49;
        h.inventory.setItem(49, named(Material.BARRIER, "&cClose"));
        show(p, h);
    }

    // ---------- category menus ----------

    public void openCategory(Player p, Category cat) {
        openCategory(p, cat, 0, null);
    }

    public void openCategory(Player p, Category cat, int page, Category parent) {
        if (!cat.children().isEmpty()) {
            openPicker(p, cat, parent);
            return;
        }
        ShopHolder h = new ShopHolder();
        h.owner = cat;
        h.parent = parent;

        List<ShopItem> all = cat.items();
        boolean paged = !cat.custom() && all.size() > PER_PAGE;
        int pages = paged ? (all.size() + PER_PAGE - 1) / PER_PAGE : 1;
        page = Math.max(0, Math.min(page, pages - 1));
        h.page = page;

        String title = cat.title() + (paged ? " (" + (page + 1) + "/" + pages + ")" : "");
        h.inventory = Bukkit.createInventory(h, SIZE, c("&8" + title));
        fill(h.inventory, !cat.custom(), false);

        if (cat.custom()) {
            h.backSlot = 53;
            h.inventory.setItem(53, named(Material.ARROW, "&cBack"));
            for (ShopItem it : all) {
                int slot = it.slot();
                if (slot < 0 || slot >= SIZE || slot == 53) continue;
                h.inventory.setItem(slot, display(it));
                h.items.put(slot, it);
            }
            show(p, h);
            return;
        }

        // bottom bar
        h.backSlot = 49;
        h.closeSlot = 50;
        h.inventory.setItem(49, named(Material.ARROW, "&cBack"));
        h.inventory.setItem(50, named(Material.BARRIER, "&cClose"));
        h.inventory.setItem(48, named(Material.PAPER, "&e" + cat.title(),
                "&7Items: &f" + all.size(), paged ? "&7Page: &f" + (page + 1) + "/" + pages : "&7Single page"));
        if (paged) {
            if (page > 0) {
                h.prevSlot = 45;
                h.inventory.setItem(45, named(Material.SPECTRAL_ARROW, "&e« Previous page"));
            }
            if (page < pages - 1) {
                h.nextSlot = 53;
                h.inventory.setItem(53, named(Material.SPECTRAL_ARROW, "&eNext page »"));
            }
        }

        if (paged) {
            int from = page * PER_PAGE;
            int to = Math.min(all.size(), from + PER_PAGE);
            for (int i = from; i < to; i++) {
                int slot = i - from;
                ShopItem it = all.get(i);
                h.inventory.setItem(slot, display(it));
                h.items.put(slot, it);
            }
        } else {
            placeCentered(h, all);
        }
        show(p, h);
    }

    /** puts the items in tidy centered rows (vertically and horizontally) */
    private void placeCentered(ShopHolder h, List<ShopItem> all) {
        int n = Math.min(all.size(), PER_PAGE);
        int rows = (n + 8) / 9;
        int startRow = Math.max(0, (5 - rows) / 2);
        for (int r = 0; r < rows; r++) {
            int from = r * 9;
            int len = Math.min(9, n - from);
            int startCol = (9 - len) / 2;
            for (int i = 0; i < len; i++) {
                int slot = (startRow + r) * 9 + startCol + i;
                ShopItem it = all.get(from + i);
                h.inventory.setItem(slot, display(it));
                h.items.put(slot, it);
            }
        }
    }

    // ---------- tab picker (Blocks) ----------

    private void openPicker(Player p, Category cat, Category parent) {
        ShopHolder h = new ShopHolder();
        h.owner = cat;
        h.parent = parent;
        h.inventory = Bukkit.createInventory(h, SIZE, c("&8" + cat.title()));
        fill(h.inventory, false, true);
        h.inventory.setItem(4, named(cat.icon(), color(cat.id()) + "&l" + cat.title(), "&7Choose a tab"));

        int[] slots = {19, 21, 23, 25, 37, 39, 41, 43};
        int n = 0;
        for (Category child : cat.children()) {
            if (n >= slots.length) break;
            int slot = slots[n++];
            h.inventory.setItem(slot, named(child.icon(), "&e&l" + child.title(),
                    "&7Items: &f" + child.items().size(), "", "&e» Click to open"));
            h.links.put(slot, child);
        }
        h.backSlot = 49;
        h.closeSlot = 50;
        h.inventory.setItem(49, named(Material.ARROW, "&cBack"));
        h.inventory.setItem(50, named(Material.BARRIER, "&cClose"));
        show(p, h);
    }

    // ---------- item display ----------

    private ItemStack display(ShopItem it) {
        ItemStack d = it.stack().clone();
        d.setAmount(1);
        ItemMeta m = d.getItemMeta();
        List<Component> lore = new ArrayList<>();
        List<Component> old = m.lore();
        if (old != null) lore.addAll(old);
        lore.add(Component.empty());
        lore.add(c("&7Buy price: &a" + plugin.economy().format(it.price())));
        if (it.sellable()) {
            lore.add(c("&7Sell price: &6" + plugin.economy().format(it.price() * plugin.sellPercent())));
        } else {
            lore.add(c("&8Not sellable"));
        }
        lore.add(Component.empty());
        lore.add(c("&e» Left-click &7to buy 1"));
        if (it.stack().getMaxStackSize() > 1) lore.add(c("&e» Shift + Left-click &7to buy a stack"));
        if (it.sellable()) {
            lore.add(c("&6» Right-click &7to sell 1"));
            lore.add(c("&6» Shift + Right-click &7to sell all"));
        }
        m.lore(lore);
        d.setItemMeta(m);
        return d;
    }
}

final class Catalog {
    private record Spec(String key, ItemStack stack, double defPrice, boolean sellable, int slot) {}

    private record Def(String id, String title, Material icon, boolean custom, List<Spec> specs,
                       boolean hidden, List<String> childIds) {
        Def(String id, String title, Material icon, boolean custom, List<Spec> specs) {
            this(id, title, icon, custom, specs, false, List.of());
        }
    }

    private final SmpShop plugin;
    private final Map<String, Category> categories = new LinkedHashMap<>();
    private final Map<String, Category> lookup = new LinkedHashMap<>();

    public Catalog(SmpShop plugin) {
        this.plugin = plugin;
    }

    public Collection<Category> all() {
        return categories.values();
    }

    public Category get(String id) {
        return lookup.get(id.toLowerCase(Locale.ROOT));
    }

    public Collection<String> ids() {
        return lookup.keySet();
    }

    public void load() {
        categories.clear();
        lookup.clear();
        FileConfiguration cfg = plugin.getConfig();

        cfg.addDefault("sell-percent", 50.0);
        cfg.addDefault("messages.no-money", "&cYou don't have enough money. You need &f%price%&c.");
        cfg.addDefault("messages.no-space", "&cYour inventory is full.");
        cfg.addDefault("messages.bought", "&aBought &f%amount%x %item% &afor &f%price%&a.");
        cfg.addDefault("messages.sold", "&aSold &f%amount%x %item% &afor &f%price%&a.");
        cfg.addDefault("messages.nothing-to-sell", "&cYou don't have that item.");
        cfg.addDefault("messages.not-sellable", "&cThis item can't be sold.");
        cfg.addDefault("messages.no-permission", "&cYou don't have permission.");
        cfg.addDefault("messages.reloaded", "&aShop reloaded.");

        List<Def> defs = new ArrayList<>();

        // creative-style block tabs (hidden from the main menu, opened through "Blocks")
        Map<String, List<Spec>> tabs = blockTabs();
        defs.add(new Def("blocks_building", "Building Blocks", Material.BRICKS, false,
                tabs.get("building"), true, List.of()));
        defs.add(new Def("blocks_colored", "Colored Blocks", Material.CYAN_WOOL, false,
                tabs.get("colored"), true, List.of()));
        defs.add(new Def("blocks_natural", "Natural Blocks", Material.GRASS_BLOCK, false,
                tabs.get("natural"), true, List.of()));
        defs.add(new Def("blocks_functional", "Functional Blocks", Material.CRAFTING_TABLE, false,
                tabs.get("functional"), true, List.of()));

        defs.add(new Def("farm", "Farm", Material.FISHING_ROD, false, simple(
                "FISHING_ROD", 150, "KELP", 5, "DRIED_KELP_BLOCK", 40, "SEA_PICKLE", 20,
                "NAUTILUS_SHELL", 500, "PRISMARINE_SHARD", 15, "PRISMARINE_CRYSTALS", 20,
                "SEA_LANTERN", 80, "SPONGE", 100, "TURTLE_EGG", 300, "LILY_PAD", 10,
                "WATER_BUCKET", 50, "LAVA_BUCKET", 100, "BONE_MEAL", 5, "SUGAR_CANE", 5,
                "CACTUS", 5, "BAMBOO", 3, "WHEAT_SEEDS", 2)));

        defs.add(new Def("redstone", "Redstone", Material.REDSTONE, false, simple(
                "REDSTONE", 10, "REDSTONE_BLOCK", 90, "REDSTONE_TORCH", 15, "REPEATER", 40,
                "COMPARATOR", 60, "OBSERVER", 70, "PISTON", 60, "STICKY_PISTON", 90,
                "HOPPER", 120, "DROPPER", 50, "DISPENSER", 60, "LEVER", 10,
                "STONE_BUTTON", 5, "OAK_BUTTON", 5, "STONE_PRESSURE_PLATE", 10,
                "TRIPWIRE_HOOK", 20, "DAYLIGHT_DETECTOR", 100, "TARGET", 40,
                "SLIME_BLOCK", 120, "HONEY_BLOCK", 120, "NOTE_BLOCK", 30, "REDSTONE_LAMP", 40)));

        defs.add(new Def("food", "Food", Material.COOKED_BEEF, false, simple(
                "BREAD", 10, "COOKED_PORKCHOP", 15, "COOKED_MUTTON", 15, "SWEET_BERRIES", 5,
                "APPLE", 8, "COOKED_BEEF", 15, "COOKED_CHICKEN", 12, "BAKED_POTATO", 8,
                "GOLDEN_CARROT", 25)));

        defs.add(new Def("gear", "Gear", Material.OBSIDIAN, false, simple(
                "OBSIDIAN", 50, "RESPAWN_ANCHOR", 400, "GLOWSTONE", 30, "CHEST", 20,
                "ENDER_PEARL", 150, "EXPERIENCE_BOTTLE", 100, "GOLDEN_APPLE", 300,
                "TOTEM_OF_UNDYING", 2500, "ARROW", 5)));

        defs.add(new Def("nether", "Nether", Material.NETHERRACK, false, simple(
                "BLAZE_ROD", 80, "NETHER_WART", 20, "MAGMA_CREAM", 40, "GLOWSTONE_DUST", 15,
                "GHAST_TEAR", 400, "QUARTZ", 15, "SOUL_SAND", 10, "MAGMA_BLOCK", 20,
                "NETHERRACK", 2)));

        defs.add(new Def("end", "End", Material.END_STONE, false, simple(
                "ENDER_CHEST", 1000, "END_STONE", 10, "ENDER_PEARL", 150, "END_CRYSTAL", 600,
                "CHORUS_FRUIT", 20, "POPPED_CHORUS_FRUIT", 25, "PURPUR_BLOCK", 15,
                "PURPUR_PILLAR", 15, "SHULKER_BOX", 3000)));

        defs.add(new Def("blocks", "Blocks", Material.BRICKS, false, List.of(), false,
                List.of("blocks_building", "blocks_colored", "blocks_natural", "blocks_functional")));

        defs.add(new Def("op", "OP", Material.NETHERITE_CHESTPLATE, true, op()));

        // register default prices, then save so the owner can edit them
        for (Def d : defs) {
            for (Spec s : d.specs()) {
                cfg.addDefault("prices." + d.id() + "." + s.key(), s.defPrice());
            }
        }
        cfg.options().copyDefaults(true);
        plugin.saveConfig();

        for (Def d : defs) {
            List<ShopItem> items = new ArrayList<>();
            for (Spec s : d.specs()) {
                double price = cfg.getDouble("prices." + d.id() + "." + s.key(), s.defPrice());
                if (price < 0) continue; // negative price = hidden
                items.add(new ShopItem(s.key(), s.stack(), price, s.sellable(), s.slot()));
            }
            List<Category> kids = new ArrayList<>();
            for (String cid : d.childIds()) {
                Category k = lookup.get(cid);
                if (k != null) kids.add(k);
            }
            Category cat = new Category(d.id(), d.title(), d.icon(), d.custom(), items, kids);
            lookup.put(d.id(), cat);
            if (!d.hidden()) categories.put(d.id(), cat);
        }
    }


    // ---------- creative-style block tabs (approximation by name) ----------

    private static final String[] COLORS = {"WHITE", "ORANGE", "MAGENTA", "LIGHT_BLUE", "YELLOW", "LIME",
            "PINK", "GRAY", "LIGHT_GRAY", "CYAN", "PURPLE", "BLUE", "BROWN", "GREEN", "RED", "BLACK"};

    private static boolean has(String n, String... tokens) {
        for (String t : tokens) if (n.contains(t)) return true;
        return false;
    }

    private static boolean is(String n, String... names) {
        for (String t : names) if (n.equals(t)) return true;
        return false;
    }

    private static boolean colorPrefix(String n) {
        for (String c : COLORS) if (n.startsWith(c + "_")) return true;
        return false;
    }

    private static boolean skip(String n) {
        if (is(n, "BEDROCK", "BARRIER", "LIGHT", "STRUCTURE_VOID", "STRUCTURE_BLOCK", "JIGSAW",
                "COMMAND_BLOCK", "CHAIN_COMMAND_BLOCK", "REPEATING_COMMAND_BLOCK", "SPAWNER",
                "TRIAL_SPAWNER", "VAULT", "REINFORCED_DEEPSLATE", "END_PORTAL_FRAME", "FARMLAND",
                "BUDDING_AMETHYST", "PLAYER_HEAD", "FROGSPAWN", "END_PORTAL", "NETHER_PORTAL",
                "END_GATEWAY", "DRAGON_EGG", "TARGET", "SLIME_BLOCK", "HONEY_BLOCK", "RAIL")) return true;
        if (n.endsWith("_RAIL")) return true;
        return has(n, "INFESTED", "PETRIFIED", "TEST_", "_TEST", "COMMAND", "REDSTONE", "PISTON",
                "REPEATER", "COMPARATOR", "OBSERVER", "HOPPER", "DROPPER", "DISPENSER", "LEVER",
                "BUTTON", "PRESSURE_PLATE", "TRIPWIRE", "DAYLIGHT_DETECTOR", "TNT", "SCULK_SENSOR");
    }

    private static String tabOf(String n) {
        // colored
        if (colorPrefix(n) && has(n, "WOOL", "CARPET", "TERRACOTTA", "CONCRETE", "STAINED_GLASS")) return "colored";
        if (is(n, "TERRACOTTA", "GLASS", "GLASS_PANE", "TINTED_GLASS")) return "colored";

        // functional
        if (colorPrefix(n) && has(n, "BED", "BANNER", "SHULKER_BOX", "CANDLE")) return "functional";
        if (n.endsWith("TORCH") && !n.equals("TORCHFLOWER")) return "functional";
        if (n.endsWith("_BED")) return "functional";
        if (has(n, "LANTERN", "CHAIN", "SIGN", "BANNER", "CANDLE", "SHULKER_BOX", "CRAFTING_TABLE",
                "FURNACE", "SMOKER", "CHEST", "BARREL", "BOOKSHELF", "LECTERN", "JUKEBOX", "NOTE_BLOCK",
                "BEACON", "LADDER", "SCAFFOLDING", "ANVIL", "ENCHANTING_TABLE", "CAULDRON", "FLOWER_POT",
                "SKULL", "_HEAD", "CAMPFIRE", "CONDUIT", "RESPAWN_ANCHOR", "LODESTONE", "DECORATED_POT",
                "BREWING_STAND", "GRINDSTONE", "CARTOGRAPHY_TABLE", "FLETCHING_TABLE", "SMITHING_TABLE",
                "STONECUTTER", "COMPOSTER", "END_ROD", "COBWEB", "BEEHIVE", "BEE_NEST", "CRAFTER",
                "BULB", "LIGHTNING_ROD")) return "functional";
        if (is(n, "BELL", "LOOM", "TORCH")) return "functional";

        // natural
        if (is(n, "STONE", "GRANITE", "DIORITE", "ANDESITE", "DEEPSLATE", "TUFF", "BASALT", "BLACKSTONE",
                "SAND", "RED_SAND", "SOUL_SAND", "SOUL_SOIL", "GRAVEL", "CLAY", "SNOW", "SNOW_BLOCK",
                "ICE", "NETHERRACK", "OBSIDIAN", "CRYING_OBSIDIAN", "END_STONE", "MAGMA_BLOCK", "SPONGE",
                "WET_SPONGE", "CALCITE", "MUD", "PUMPKIN", "MELON", "HAY_BLOCK", "BAMBOO", "CACTUS",
                "SUGAR_CANE", "KELP", "LILY_PAD", "SEAGRASS", "SEA_PICKLE", "TURTLE_EGG", "SNIFFER_EGG",
                "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN", "DEAD_BUSH", "BUSH", "FIREFLY_BUSH",
                "ANCIENT_DEBRIS", "GLOW_LICHEN", "VINE", "WEEPING_VINES", "TWISTING_VINES", "DIRT_PATH")) return "natural";
        if (n.endsWith("_ORE") || n.endsWith("_ICE") || n.startsWith("MOSS_") || n.startsWith("PALE_MOSS")) return "natural";
        if (has(n, "GRASS_BLOCK", "DIRT", "PODZOL", "MYCELIUM", "LEAVES", "SAPLING", "PROPAGULE", "CORAL",
                "MUSHROOM", "FUNGUS", "ROOTS", "NYLIUM", "WART_BLOCK", "SHROOMLIGHT", "SPORE_BLOSSOM",
                "AZALEA", "DRIPLEAF", "HANGING_ROOTS", "SCULK", "DRIPSTONE", "AMETHYST", "RAW_",
                "DANDELION", "POPPY", "ORCHID", "ALLIUM", "AZURE_BLUET", "TULIP", "OXEYE", "CORNFLOWER",
                "LILY_OF_THE_VALLEY", "WITHER_ROSE", "SUNFLOWER", "LILAC", "ROSE_BUSH", "PEONY",
                "TORCHFLOWER", "PINK_PETALS", "WILDFLOWERS", "EYEBLOSSOM", "PITCHER_PLANT", "LEAF_LITTER",
                "CACTUS_FLOWER", "MOSS_")) return "natural";

        return "building";
    }

    private static double defaultPrice(String n, String tab) {
        switch (n) {
            case "NETHERITE_BLOCK": return 25000;
            case "DIAMOND_BLOCK": return 4000;
            case "EMERALD_BLOCK": return 3000;
            case "GOLD_BLOCK": return 1500;
            case "IRON_BLOCK": return 900;
            case "LAPIS_BLOCK": return 400;
            case "COAL_BLOCK": return 150;
            case "COPPER_BLOCK": return 100;
            case "BEACON": return 8000;
            case "ENCHANTING_TABLE": return 800;
            case "ANVIL": return 400;
            case "CONDUIT": return 2000;
            case "RESPAWN_ANCHOR": return 400;
            case "LODESTONE": return 1500;
            case "ENDER_CHEST": return 1000;
            case "SHULKER_BOX": return 3000;
            case "CRYING_OBSIDIAN": return 150;
            case "OBSIDIAN": return 50;
            case "ANCIENT_DEBRIS": return 800;
            case "SKELETON_SKULL": return 500;
            case "WITHER_SKELETON_SKULL": return 5000;
            default: break;
        }
        if (n.endsWith("_ORE")) return 80;
        if (n.contains("BOOKSHELF")) return 100;
        return tab.equals("functional") ? 30 : 5;
    }


    // ---------- grouping: keeps each material family together (planks, stairs, slab, fence...) ----------

    private static final String[] SHAPE_ORDER = {"_LOG", "_STEM", "_WOOD", "_HYPHAE", "_PLANKS", "_BLOCK",
            "_STAIRS", "_SLAB", "_WALL", "_FENCE", "_FENCE_GATE", "_DOOR", "_TRAPDOOR"};

    private static String family(String n) {
        String f = n.startsWith("STRIPPED_") ? n.substring(9) : n;
        for (String s : SHAPE_ORDER) {
            if (f.endsWith(s) && f.length() > s.length()) {
                f = f.substring(0, f.length() - s.length());
                break;
            }
        }
        if (f.equals("BRICKS")) f = "BRICK";
        if (f.endsWith("_BRICKS") || f.endsWith("_TILES")) f = f.substring(0, f.length() - 1);
        return f;
    }

    private static int rank(String n) {
        boolean stripped = n.startsWith("STRIPPED_");
        String f = stripped ? n.substring(9) : n;
        for (int i = 0; i < SHAPE_ORDER.length; i++) {
            String s = SHAPE_ORDER[i];
            if (f.endsWith(s) && f.length() > s.length()) return (i + 1) * 2 + (stripped ? 1 : 0);
        }
        return stripped ? 1 : 0;
    }

    private static void organize(List<Spec> list) {
        Map<String, Integer> first = new HashMap<>();
        for (int i = 0; i < list.size(); i++) first.putIfAbsent(family(list.get(i).key()), i);
        list.sort(Comparator.<Spec>comparingInt(s -> first.get(family(s.key())))
                .thenComparingInt(s -> rank(s.key())));
    }

    private Map<String, List<Spec>> blockTabs() {
        Map<String, List<Spec>> m = new LinkedHashMap<>();
        for (String t : new String[]{"building", "colored", "natural", "functional"}) m.put(t, new ArrayList<>());
        for (Material mat : Material.values()) {
            if (mat.isLegacy() || mat.isAir() || !mat.isBlock() || !mat.isItem()) continue;
            String n = mat.name();
            if (skip(n)) continue;
            String tab = tabOf(n);
            m.get(tab).add(new Spec(n, new ItemStack(mat), defaultPrice(n, tab), true, -1));
        }
        for (List<Spec> l : m.values()) organize(l);
        return m;
    }

    // ---------- helpers ----------

    private List<Spec> simple(Object... p) {
        List<Spec> l = new ArrayList<>();
        for (int i = 0; i < p.length; i += 2) {
            String name = (String) p[i];
            double price = ((Number) p[i + 1]).doubleValue();
            Material m = Material.matchMaterial(name);
            if (m == null) {
                plugin.getLogger().warning("Unknown material: " + name);
                continue;
            }
            l.add(new Spec(name, new ItemStack(m), price, true, -1));
        }
        return l;
    }

    /** enchants like "protection" (max level) or "thorns:2" */
    private ItemStack gear(Material m, String... enchants) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        for (String e : enchants) {
            String[] p = e.split(":");
            Enchantment en = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(p[0]));
            if (en == null) {
                plugin.getLogger().warning("Unknown enchantment: " + p[0]);
                continue;
            }
            int lvl = p.length > 1 ? Integer.parseInt(p[1]) : en.getMaxLevel();
            meta.addEnchant(en, lvl, true);
        }
        it.setItemMeta(meta);
        return it;
    }

    private void addGear(List<Spec> l, String key, String matName, int slot, double price, String... enchants) {
        Material m = Material.matchMaterial(matName);
        if (m == null) {
            plugin.getLogger().warning("Unknown material: " + matName);
            return;
        }
        l.add(new Spec(key, gear(m, enchants), price, false, slot));
    }

    private List<Spec> op() {
        List<Spec> l = new ArrayList<>();

        // rows 1-4: netherite set A, netherite set B, diamond set A, diamond set B
        String[][] rows = {{"NETHERITE", "A"}, {"NETHERITE", "B"}, {"DIAMOND", "A"}, {"DIAMOND", "B"}};
        for (int r = 0; r < rows.length; r++) {
            String mat = rows[r][0];
            String v = rows[r][1];
            boolean b = v.equals("B");
            String prot = b ? "blast_protection" : "protection";
            int base = r * 9;
            double price = mat.equals("NETHERITE") ? 25000 : 8000;
            String sfx = "_" + v;

            addGear(l, mat + "_HELMET" + sfx, mat + "_HELMET", base, price,
                    prot, "unbreaking", "mending", "thorns", "respiration", "aqua_affinity");
            addGear(l, mat + "_CHESTPLATE" + sfx, mat + "_CHESTPLATE", base + 1, price,
                    prot, "unbreaking", "mending", "thorns");
            addGear(l, mat + "_LEGGINGS" + sfx, mat + "_LEGGINGS", base + 2, price,
                    prot, "unbreaking", "mending", "thorns", "swift_sneak");
            addGear(l, mat + "_BOOTS" + sfx, mat + "_BOOTS", base + 3, price,
                    prot, "unbreaking", "mending", "thorns", "feather_falling", "depth_strider", "soul_speed");
            addGear(l, mat + "_SWORD" + sfx, mat + "_SWORD", base + 4, price,
                    "sharpness", "unbreaking", "mending", "looting", "fire_aspect", "sweeping_edge", "knockback");
            if (b) {
                addGear(l, mat + "_AXE" + sfx, mat + "_AXE", base + 5, price,
                        "sharpness", "efficiency", "unbreaking", "mending");
                addGear(l, mat + "_PICKAXE" + sfx, mat + "_PICKAXE", base + 6, price,
                        "efficiency", "unbreaking", "mending", "fortune");
                addGear(l, mat + "_SHOVEL" + sfx, mat + "_SHOVEL", base + 7, price,
                        "efficiency", "unbreaking", "mending", "fortune");
            } else {
                addGear(l, mat + "_AXE" + sfx, mat + "_AXE", base + 5, price,
                        "sharpness", "efficiency", "unbreaking", "mending", "silk_touch");
                addGear(l, mat + "_PICKAXE" + sfx, mat + "_PICKAXE", base + 6, price,
                        "efficiency", "unbreaking", "mending", "silk_touch");
                addGear(l, mat + "_SHOVEL" + sfx, mat + "_SHOVEL", base + 7, price,
                        "efficiency", "unbreaking", "mending", "silk_touch");
            }
        }

        // row 5: enchanted books
        String[] books = {"mending", "unbreaking", "protection", "sharpness", "efficiency",
                "fortune", "looting", "silk_touch", "feather_falling"};
        for (int i = 0; i < books.length; i++) {
            Enchantment en = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(books[i]));
            if (en == null) continue;
            ItemStack book = new ItemStack(Material.ENCHANTED_BOOK);
            EnchantmentStorageMeta m = (EnchantmentStorageMeta) book.getItemMeta();
            m.addStoredEnchant(en, en.getMaxLevel(), true);
            book.setItemMeta(m);
            l.add(new Spec("BOOK_" + books[i].toUpperCase(Locale.ROOT), book, 3000, false, 36 + i));
        }

        // row 6: splash potions (8 slots, last slot is the back button)
        Object[][] potions = {
                {"STRENGTH", PotionType.STRONG_STRENGTH},
                {"SPEED", PotionType.STRONG_SWIFTNESS},
                {"FIRE_RESISTANCE", PotionType.LONG_FIRE_RESISTANCE},
                {"HEALING", PotionType.STRONG_HEALING},
                {"REGENERATION", PotionType.STRONG_REGENERATION},
                {"NIGHT_VISION", PotionType.LONG_NIGHT_VISION},
                {"WATER_BREATHING", PotionType.LONG_WATER_BREATHING},
                {"SLOW_FALLING", PotionType.LONG_SLOW_FALLING}
        };
        for (int i = 0; i < potions.length; i++) {
            ItemStack pot = new ItemStack(Material.SPLASH_POTION);
            PotionMeta pm = (PotionMeta) pot.getItemMeta();
            pm.setBasePotionType((PotionType) potions[i][1]);
            pot.setItemMeta(pm);
            l.add(new Spec("POTION_" + potions[i][0], pot, 1500, false, 45 + i));
        }
        return l;
    }
}

final class ShopCommand implements CommandExecutor, TabCompleter {
    private final SmpShop plugin;

    public ShopCommand(SmpShop plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("smpshop.admin")) {
                if (sender instanceof Player p) plugin.msg(p, "no-permission");
                else sender.sendMessage("No permission.");
                return true;
            }
            plugin.reloadShop();
            if (sender instanceof Player p) plugin.msg(p, "reloaded");
            else sender.sendMessage("Shop reloaded.");
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (!player.hasPermission("smpshop.use")) {
            plugin.msg(player, "no-permission");
            return true;
        }
        if (args.length > 0) {
            Category cat = plugin.catalog().get(args[0]);
            if (cat != null) {
                plugin.menus().openCategory(player, cat);
                return true;
            }
        }
        plugin.menus().openMain(player);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String start = args[0].toLowerCase(Locale.ROOT);
            for (String id : plugin.catalog().ids()) {
                if (id.startsWith(start)) out.add(id);
            }
            if (sender.hasPermission("smpshop.admin") && "reload".startsWith(start)) out.add("reload");
        }
        return out;
    }
}

final class ShopListener implements Listener {
    private final SmpShop plugin;

    public ShopListener(SmpShop plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof ShopHolder) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof ShopHolder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;

        int slot = e.getSlot();

        Category link = h.links.get(slot);
        if (link != null) {
            Category par = (h.owner != null && !h.owner.children().isEmpty()) ? h.owner : null;
            plugin.menus().openCategory(p, link, 0, par);
            return;
        }
        if (slot == h.backSlot) {
            if (h.parent != null) plugin.menus().openCategory(p, h.parent);
            else plugin.menus().openMain(p);
            return;
        }
        if (slot == h.closeSlot) {
            p.closeInventory();
            return;
        }
        if (slot == h.prevSlot && h.owner != null) {
            plugin.menus().openCategory(p, h.owner, h.page - 1, h.parent);
            return;
        }
        if (slot == h.nextSlot && h.owner != null) {
            plugin.menus().openCategory(p, h.owner, h.page + 1, h.parent);
            return;
        }
        ShopItem it = h.items.get(slot);
        if (it == null) return;

        ClickType click = e.getClick();
        boolean shift = click.isShiftClick();
        if (click.isLeftClick()) {
            buy(p, it, shift);
        } else if (click.isRightClick()) {
            sell(p, it, shift);
        }
    }

    private void buy(Player p, ShopItem it, boolean stack) {
        int amount = stack ? Math.max(1, it.stack().getMaxStackSize()) : 1;
        double total = it.price() * amount;

        if (!plugin.economy().has(p, total)) {
            plugin.msg(p, "no-money", "%price%", plugin.economy().format(total));
            return;
        }
        ItemStack give = it.stack().clone();
        give.setAmount(amount);
        if (!canFit(p, give)) {
            plugin.msg(p, "no-space");
            return;
        }
        EconomyResponse r = plugin.economy().withdrawPlayer(p, total);
        if (!r.transactionSuccess()) {
            plugin.msg(p, "no-money", "%price%", plugin.economy().format(total));
            return;
        }
        p.getInventory().addItem(give);
        plugin.msg(p, "bought", "%amount%", String.valueOf(amount),
                "%item%", name(it), "%price%", plugin.economy().format(total));
    }

    private void sell(Player p, ShopItem it, boolean all) {
        if (!it.sellable()) {
            plugin.msg(p, "not-sellable");
            return;
        }
        int have = count(p, it.stack());
        if (have <= 0) {
            plugin.msg(p, "nothing-to-sell");
            return;
        }
        int amount = all ? have : 1;
        remove(p, it.stack(), amount);
        double total = it.price() * plugin.sellPercent() * amount;
        plugin.economy().depositPlayer(p, total);
        plugin.msg(p, "sold", "%amount%", String.valueOf(amount),
                "%item%", name(it), "%price%", plugin.economy().format(total));
    }

    private String name(ShopItem it) {
        return it.stack().getType().name().toLowerCase().replace('_', ' ');
    }

    private boolean canFit(Player p, ItemStack give) {
        Inventory tmp = Bukkit.createInventory(null, 36);
        ItemStack[] src = p.getInventory().getStorageContents();
        for (int i = 0; i < src.length && i < 36; i++) {
            if (src[i] != null) tmp.setItem(i, src[i].clone());
        }
        return tmp.addItem(give.clone()).isEmpty();
    }

    private int count(Player p, ItemStack template) {
        int n = 0;
        for (ItemStack s : p.getInventory().getStorageContents()) {
            if (s != null && s.isSimilar(template)) n += s.getAmount();
        }
        return n;
    }

    private void remove(Player p, ItemStack template, int amount) {
        ItemStack[] c = p.getInventory().getStorageContents();
        for (int i = 0; i < c.length && amount > 0; i++) {
            ItemStack s = c[i];
            if (s == null || !s.isSimilar(template)) continue;
            int take = Math.min(amount, s.getAmount());
            amount -= take;
            if (take >= s.getAmount()) c[i] = null;
            else s.setAmount(s.getAmount() - take);
        }
        p.getInventory().setStorageContents(c);
    }
}
