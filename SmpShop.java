package com.smpshop;

import java.util.ArrayList;
import java.util.Collection;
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
    }
}

record ShopItem(String key, ItemStack stack, double price, boolean sellable, int slot) {
}

record Category(String id, String title, Material icon, boolean custom, List<ShopItem> items) {
}

final class ShopHolder implements InventoryHolder {
    public Inventory inventory;
    public final Map<Integer, ShopItem> items = new HashMap<>();
    public final Map<Integer, Category> links = new HashMap<>();
    public int backSlot = -1;

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}

final class Menus {
    private final SmpShop plugin;

    public Menus(SmpShop plugin) {
        this.plugin = plugin;
    }

    public static Component c(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s)
                .decoration(TextDecoration.ITALIC, false);
    }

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

    public void openMain(Player p) {
        ShopHolder h = new ShopHolder();
        h.inventory = Bukkit.createInventory(h, 27, c("&8Shop"));
        ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 27; i++) h.inventory.setItem(i, filler);
        int slot = 10;
        for (Category cat : plugin.catalog().all()) {
            if (slot > 16) break;
            h.inventory.setItem(slot, named(cat.icon(), "&e" + cat.title(), "&7Click to open"));
            h.links.put(slot, cat);
            slot++;
        }
        p.openInventory(h.inventory);
    }

    public void openCategory(Player p, Category cat) {
        ShopHolder h = new ShopHolder();
        int size;
        if (cat.custom()) {
            size = 54;
            h.backSlot = 53;
        } else {
            int n = Math.min(cat.items().size(), 45);
            int rows = Math.max(1, (n + 8) / 9);
            size = (rows + 1) * 9;
            h.backSlot = size - 5;
        }
        h.inventory = Bukkit.createInventory(h, size, c("&8" + cat.title()));
        if (!cat.custom()) {
            ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, " ");
            for (int i = size - 9; i < size; i++) h.inventory.setItem(i, filler);
        }
        h.inventory.setItem(h.backSlot, named(Material.ARROW, "&cBack"));

        int auto = 0;
        for (ShopItem it : cat.items()) {
            int slot = it.slot();
            if (slot < 0) {
                if (auto >= 45) continue;
                slot = auto++;
            }
            if (slot >= size || slot == h.backSlot) continue;
            h.inventory.setItem(slot, display(it));
            h.items.put(slot, it);
        }
        p.openInventory(h.inventory);
    }

    private ItemStack display(ShopItem it) {
        ItemStack d = it.stack().clone();
        d.setAmount(1);
        ItemMeta m = d.getItemMeta();
        List<Component> lore = new ArrayList<>();
        List<Component> old = m.lore();
        if (old != null) lore.addAll(old);
        lore.add(Component.empty());
        lore.add(c("&aPrice: &f" + plugin.economy().format(it.price())));
        lore.add(c("&eLeft-click: &7buy 1"));
        if (it.stack().getMaxStackSize() > 1) lore.add(c("&eShift + Left-click: &7buy a stack"));
        if (it.sellable()) {
            lore.add(c("&6Right-click: &7sell 1 (" + plugin.economy().format(it.price() * plugin.sellPercent()) + ")"));
            lore.add(c("&6Shift + Right-click: &7sell all"));
        }
        m.lore(lore);
        d.setItemMeta(m);
        return d;
    }
}

final class Catalog {
    private record Spec(String key, ItemStack stack, double defPrice, boolean sellable, int slot) {}

    private record Def(String id, String title, Material icon, boolean custom, List<Spec> specs) {}

    private final SmpShop plugin;
    private final Map<String, Category> categories = new LinkedHashMap<>();

    public Catalog(SmpShop plugin) {
        this.plugin = plugin;
    }

    public Collection<Category> all() {
        return categories.values();
    }

    public Category get(String id) {
        return categories.get(id.toLowerCase(Locale.ROOT));
    }

    public void load() {
        categories.clear();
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
                "OBSIDIAN", 50, "END_STONE", 10, "ENDER_PEARL", 150, "END_CRYSTAL", 600,
                "CHORUS_FRUIT", 20, "POPPED_CHORUS_FRUIT", 25, "PURPUR_BLOCK", 15,
                "PURPUR_PILLAR", 15, "SHULKER_BOX", 3000)));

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
            categories.put(d.id(), new Category(d.id(), d.title(), d.icon(), d.custom(), items));
        }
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
            for (Category c : plugin.catalog().all()) {
                if (c.id().startsWith(start)) out.add(c.id());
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
            plugin.menus().openCategory(p, link);
            return;
        }
        if (slot == h.backSlot) {
            plugin.menus().openMain(p);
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
