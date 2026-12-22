import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.bukkit.*;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

public class Elements extends JavaPlugin implements Listener {
    private static final String[] NATIONS = {"red", "blue", "green", "yellow"};
    private static final List<String> TYPES = Arrays.asList("fire", "water", "earth", "wind");
    private static final int[][] CORNERS = {{-1, -1}, {1, -1}, {-1, 1}, {1, 1}};
    private static final Map<String, String[]> MOVES = new HashMap<>();
    private static final int[] COOLDOWN = {4, 12, 45};
    private static final String[] GLYPH = {"\uE010", "\uE011", "\uE012", "\uE013", "\uE014"};

    static {
        MOVES.put("fire", new String[]{"Flame Lance", "Inferno Dash", "Dragon's Wrath"});
        MOVES.put("water", new String[]{"Tidal Whip", "Healing Tide", "Tsunami"});
        MOVES.put("earth", new String[]{"Boulder", "Stone Armor", "Earthquake"});
        MOVES.put("wind", new String[]{"Gale Strike", "Soar", "Cyclone"});
    }

    private YamlConfiguration data;
    private File dataFile;
    private NamespacedKey staffKey;
    private final Map<String, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Long> avatarState = new HashMap<>();
    private final BossBar bar = Bukkit.createBossBar("", BarColor.PURPLE, BarStyle.SEGMENTED_10);

    @Override
    public void onEnable() {
        getConfig().addDefault("pvp-hours", 24);
        getConfig().addDefault("election-starts-after-hours", 24);
        getConfig().addDefault("election-length-hours", 3);
        getConfig().options().copyDefaults(true);
        saveConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        staffKey = new NamespacedKey(this, "staff");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 5L);
    }

    @Override
    public void onDisable() { bar.removeAll(); }

    private void save() {
        try { data.save(dataFile); }
        catch (IOException e) { getLogger().severe("Could not save data: " + e.getMessage()); }
    }

    // ================= game state =================

    private boolean running() { return data.getLong("start") > 0; }
    private double hours() { return (System.currentTimeMillis() - data.getLong("start")) / 3600000.0; }
    private boolean pvpOn() { return running() && hours() >= getConfig().getDouble("pvp-hours"); }
    private String nation(Player p) { return data.getString("players." + p.getUniqueId() + ".nation"); }
    private String element(Player p) { return data.getString("players." + p.getUniqueId() + ".element"); }
    private boolean allies(Player a, Player b) { return nation(a) != null && nation(a).equals(nation(b)); }
    private boolean isAvatar(Player p) {
        String n = nation(p);
        return n != null && p.getUniqueId().toString().equals(data.getString("avatar." + n));
    }
    private boolean inState(Player p) { return avatarState.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis(); }
    private World world() { return getServer().getWorlds().get(0); }

    private Location home(String nation) {
        int i = Arrays.asList(NATIONS).indexOf(nation);
        int x = CORNERS[i][0] * 750, z = CORNERS[i][1] * 750;
        return new Location(world(), x + 0.5, world().getHighestBlockYAt(x, z) + 1, z + 0.5);
    }

    private String smallestNation() {
        String best = NATIONS[0];
        int bestCount = Integer.MAX_VALUE;
        for (String n : NATIONS) {
            int count = 0;
            if (data.isConfigurationSection("players")) {
                for (String id : data.getConfigurationSection("players").getKeys(false)) {
                    if (n.equals(data.getString("players." + id + ".nation"))) count++;
                }
            }
            if (count < bestCount) { best = n; bestCount = count; }
        }
        return best;
    }

    private void enter(Player p) {
        if (nation(p) == null) data.set("players." + p.getUniqueId() + ".nation", smallestNation());
        data.set("players." + p.getUniqueId() + ".entered", data.getLong("start"));
        save();
        p.teleport(home(nation(p)));
        giveStaff(p);
        p.sendTitle(ChatColor.GOLD + nation(p).toUpperCase() + " NATION", "Your journey begins", 10, 60, 20);
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1f, 1f);
        if (element(p) == null) getServer().getScheduler().runTaskLater(this, () -> openMenu(p), 80L);
    }

    private void tick() {
        if (!running()) { bar.removeAll(); return; }
        double h = hours();
        double electionStart = getConfig().getDouble("election-starts-after-hours");
        if (h >= electionStart && !data.getBoolean("electionOpen") && !data.getBoolean("electionDone")) {
            data.set("electionOpen", true);
            save();
            Bukkit.broadcastMessage(ChatColor.AQUA + "Avatar elections are open! Use /en vote");
            for (Player p : getServer().getOnlinePlayers()) p.playSound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1f, 1f);
        }
        if (data.getBoolean("electionOpen") && h >= electionStart + getConfig().getDouble("election-length-hours")) {
            endElection();
        }
        // boss bar
        double pvp = getConfig().getDouble("pvp-hours");
        String title;
        if (h < pvp) {
            long mins = (long) ((pvp - h) * 60);
            title = ChatColor.GREEN + "PEACE " + ChatColor.GRAY + "- PvP begins in " + (mins / 60) + "h " + (mins % 60) + "m";
        } else {
            title = ChatColor.RED + "WAR " + ChatColor.GRAY + "- Day " + (int) (h / 24 + 1);
        }
        bar.setTitle(title);
        bar.setProgress(Math.max(0, Math.min(1, h / 120.0)));
        for (Player p : getServer().getOnlinePlayers()) {
            bar.addPlayer(p);
            hud(p);
        }
    }

    private void hud(Player p) {
        if (!isStaff(p.getInventory().getItemInMainHand())) return;
        String type = element(p);
        if (type == null) return;
        int g = inState(p) || isAvatar(p) ? 4 : TYPES.indexOf(type);
        StringBuilder sb = new StringBuilder();
        sb.append(ChatColor.WHITE).append(GLYPH[g]).append(" ");
        if (isAvatar(p)) sb.append(ChatColor.LIGHT_PURPLE).append(type.toUpperCase()).append(" ");
        String[] names = MOVES.get(type);
        String[] keys = {"Right", "Sneak+Right", "Left"};
        for (int i = 0; i < 3; i++) {
            long left = cdLeft(p, i);
            sb.append(ChatColor.DARK_GRAY).append("[").append(ChatColor.GRAY).append(keys[i]).append(" ")
              .append(ChatColor.WHITE).append(names[i]).append(" ")
              .append(left > 0 ? ChatColor.RED + "" + (left / 1000 + 1) + "s" : ChatColor.GREEN + "READY")
              .append(ChatColor.DARK_GRAY).append("] ");
        }
        if (isAvatar(p)) {
            long left = cdLeft(p, 9);
            sb.append(ChatColor.DARK_PURPLE).append("[Q Avatar State ")
              .append(inState(p) ? ChatColor.LIGHT_PURPLE + "ACTIVE" : left > 0 ? ChatColor.RED + "" + (left / 1000 + 1) + "s" : ChatColor.GREEN + "READY")
              .append(ChatColor.DARK_PURPLE).append("]");
        }
        p.sendActionBar(sb.toString());
    }

    private void endElection() {
        for (String n : NATIONS) {
            Map<String, Integer> tally = new HashMap<>();
            if (data.isConfigurationSection("votes." + n)) {
                for (String voter : data.getConfigurationSection("votes." + n).getKeys(false)) {
                    tally.merge(data.getString("votes." + n + "." + voter), 1, Integer::sum);
                }
            }
            if (tally.isEmpty()) continue;
            int top = Collections.max(tally.values());
            List<String> winners = new ArrayList<>();
            tally.forEach((id, votes) -> { if (votes == top) winners.add(id); });
            String winner = winners.get(new Random().nextInt(winners.size()));
            data.set("avatar." + n, winner);
            String name = Bukkit.getOfflinePlayer(UUID.fromString(winner)).getName();
            Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + name + " is the Avatar of the " + n + " nation!");
            Player avatar = Bukkit.getPlayer(UUID.fromString(winner));
            if (avatar != null) crown(avatar);
        }
        data.set("electionOpen", false);
        data.set("electionDone", true);
        save();
    }

    private void crown(Player avatar) {
        styleStaff(avatar);
        Location l = avatar.getLocation();
        l.getWorld().strikeLightningEffect(l);
        l.getWorld().playSound(l, Sound.ENTITY_ENDER_DRAGON_GROWL, 2f, 1f);
        l.getWorld().playSound(l, Sound.UI_TOAST_CHALLENGE_COMPLETE, 2f, 1f);
        avatar.sendTitle(ChatColor.LIGHT_PURPLE + "THE AVATAR", "Q: Avatar State  |  F: switch element", 10, 80, 20);
        repeat(40, 1, t -> {
            double a = t * 0.5;
            for (int i = 0; i < 4; i++) {
                double ang = a + i * Math.PI / 2;
                Location p = l.clone().add(Math.cos(ang) * 1.6, t * 0.12, Math.sin(ang) * 1.6);
                dust(p, "avatar", 3, 0.05, 2f);
                l.getWorld().spawnParticle(Particle.END_ROD, p, 1, 0, 0, 0, 0.01);
            }
        });
    }

    // ================= commands =================

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "";
        String arg = args.length > 1 ? args[1].toLowerCase() : "";
        boolean admin = sender.hasPermission("elements.admin");

        if (sub.equals("start") && admin) {
            if (running()) { sender.sendMessage("Already running. Use /en stop first."); return true; }
            data.set("start", System.currentTimeMillis());
            data.set("electionOpen", false);
            data.set("electionDone", false);
            data.set("votes", null);
            data.set("avatar", null);
            world().getWorldBorder().setCenter(0, 0);
            world().getWorldBorder().setSize(2000);
            save();
            List<Player> players = new ArrayList<>(getServer().getOnlinePlayers());
            Collections.shuffle(players);
            players.forEach(this::enter);
            Bukkit.broadcastMessage(ChatColor.GOLD + "The season has begun!");
        } else if (sub.equals("stop") && admin) {
            data.set("start", 0);
            save();
            bar.removeAll();
            sender.sendMessage("Season stopped.");
        } else if (sub.equals("endelection") && admin) {
            endElection();
        } else if (sub.equals("assign") && admin && args.length > 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            String n = args[2].toLowerCase();
            if (target == null || !Arrays.asList(NATIONS).contains(n)) {
                sender.sendMessage("Use /en assign <player> <red|blue|green|yellow>");
                return true;
            }
            data.set("players." + target.getUniqueId() + ".nation", n);
            save();
            if (running()) enter(target);
        } else if (!(sender instanceof Player)) {
            sender.sendMessage("Commands: start, stop, endelection, assign");
        } else if (sub.equals("element") && admin && TYPES.contains(arg)) {
            Player p = (Player) sender;
            data.set("players." + p.getUniqueId() + ".element", arg);
            save();
            announce(p, arg);
        } else if (sub.equals("menu")) {
            openMenu((Player) sender);
        } else if (sub.equals("vote")) {
            Player p = (Player) sender;
            if (args.length > 1) {
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target != null) castVote(p, target);
                else p.sendMessage("Player not found.");
            } else {
                openVote(p);
            }
        } else if (sub.equals("staff")) {
            giveStaff((Player) sender);
        } else {
            sender.sendMessage("/en menu, /en vote, /en staff");
        }
        return true;
    }

    private void castVote(Player p, Player target) {
        if (!data.getBoolean("electionOpen")) { p.sendMessage("The election is not open."); return; }
        if (!allies(p, target)) { p.sendMessage("Vote for someone in your nation."); return; }
        data.set("votes." + nation(p) + "." + p.getUniqueId(), target.getUniqueId().toString());
        save();
        p.sendMessage(ChatColor.LIGHT_PURPLE + "Vote saved for " + target.getName() + ".");
        p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.2f);
    }

    // ================= staff =================

    private boolean isStaff(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(staffKey);
    }

    private void giveStaff(Player p) {
        for (ItemStack item : p.getInventory().getContents()) if (isStaff(item)) { styleStaff(p); return; }
        ItemStack staff = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = staff.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + "Bending Staff");
        meta.getPersistentDataContainer().set(staffKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        staff.setItemMeta(meta);
        p.getInventory().addItem(staff);
        styleStaff(p);
    }

    private void styleStaff(Player p) {
        if (element(p) == null) return;
        String look = isAvatar(p) ? "avatar" : element(p);
        for (ItemStack item : p.getInventory().getContents()) {
            if (!isStaff(item)) continue;
            ItemMeta meta = item.getItemMeta();
            meta.setItemModel(new NamespacedKey("elements", "staff_" + look));
            String[] names = MOVES.get(element(p));
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Right-click: " + ChatColor.WHITE + names[0]);
            lore.add(ChatColor.GRAY + "Sneak + right-click: " + ChatColor.WHITE + names[1]);
            lore.add(ChatColor.GRAY + "Left-click: " + ChatColor.GOLD + names[2]);
            if (isAvatar(p)) {
                lore.add(ChatColor.LIGHT_PURPLE + "F: switch element");
                lore.add(ChatColor.LIGHT_PURPLE + "Q: Avatar State");
            }
            meta.setLore(lore);
            item.setItemMeta(meta);
        }
    }

    private void announce(Player p, String type) {
        styleStaff(p);
        p.sendTitle(color(type) + type.toUpperCase(), "You are now a bender", 10, 50, 15);
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        ring(p.getLocation(), 3, type, 40);
        p.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, p.getLocation().add(0, 1, 0), 60, 0.5, 1, 0.5, 0.3);
    }

    private ChatColor color(String type) {
        return type.equals("fire") ? ChatColor.GOLD : type.equals("water") ? ChatColor.AQUA
                : type.equals("earth") ? ChatColor.GREEN : ChatColor.WHITE;
    }

    // F cycles element (Avatar only)
    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!isStaff(p.getInventory().getItemInMainHand())) return;
        e.setCancelled(true);
        if (!isAvatar(p)) return;
        String next = TYPES.get((TYPES.indexOf(element(p)) + 1) % TYPES.size());
        data.set("players." + p.getUniqueId() + ".element", next);
        save();
        styleStaff(p);
        p.sendTitle("", color(next) + "" + ChatColor.BOLD + next.toUpperCase(), 0, 20, 5);
        p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1f);
        ring(p.getLocation(), 2, next, 30);
    }

    // Q starts Avatar State
    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (!isStaff(e.getItemDrop().getItemStack())) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (!running() || !isAvatar(p)) return;
        long left = cdLeft(p, 9);
        if (left > 0) { p.sendActionBar(ChatColor.RED + "Avatar State ready in " + (left / 1000 + 1) + "s"); return; }
        cooldowns.put(p.getUniqueId() + ":9", System.currentTimeMillis() + 150000);
        avatarState.put(p.getUniqueId(), System.currentTimeMillis() + 20000);
        for (PotionEffectType t : new PotionEffectType[]{PotionEffectType.STRENGTH, PotionEffectType.RESISTANCE,
                PotionEffectType.SPEED, PotionEffectType.REGENERATION}) {
            p.addPotionEffect(new PotionEffect(t, 400, 1));
        }
        p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 400, 0));
        Location l = p.getLocation();
        l.getWorld().strikeLightningEffect(l);
        l.getWorld().playSound(l, Sound.ENTITY_WITHER_SPAWN, 1.5f, 1.4f);
        l.getWorld().playSound(l, Sound.ENTITY_ENDER_DRAGON_GROWL, 2f, 0.8f);
        p.sendTitle(ChatColor.LIGHT_PURPLE + "AVATAR STATE", "", 5, 40, 10);
        repeat(400, 2, t -> {
            if (!p.isOnline()) return;
            Location c = p.getLocation();
            for (int i = 0; i < 3; i++) {
                double ang = t * 0.35 + i * 2.1;
                Location s = c.clone().add(Math.cos(ang) * 1.3, (t % 40) * 0.06, Math.sin(ang) * 1.3);
                dust(s, "avatar", 2, 0.05, 1.8f);
                trail(s, TYPES.get(i % 4 == 3 ? 0 : (t / 40 + i) % 4));
            }
            if (t % 20 == 0) c.getWorld().spawnParticle(Particle.END_ROD, c.clone().add(0, 1, 0), 25, 0.6, 1, 0.6, 0.08);
        });
    }

    // ================= using powers =================

    private long cdLeft(Player p, int move) {
        return cooldowns.getOrDefault(p.getUniqueId() + ":" + move, 0L) - System.currentTimeMillis();
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !isStaff(e.getItem())) return;
        Action a = e.getAction();
        if (a == Action.PHYSICAL) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        String type = element(p);
        if (!running() || type == null) return;
        boolean left = a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK;
        int move = left ? 2 : p.isSneaking() ? 1 : 0;
        long wait = cdLeft(p, move);
        if (wait > 0) return;
        cooldowns.put(p.getUniqueId() + ":" + move, System.currentTimeMillis() + (inState(p) ? 1000L : COOLDOWN[move] * 1000L));
        cast(p, type, move);
    }

    private void cast(Player p, String type, int move) {
        World w = p.getWorld();
        Location base = p.getLocation();
        switch (type + move) {
            case "fire0": {
                w.playSound(base, Sound.ENTITY_BLAZE_SHOOT, 1.5f, 0.6f);
                w.playSound(base, Sound.ITEM_FIRECHARGE_USE, 1.5f, 0.8f);
                travel(p, "fire", 36, 1.5, true,
                    t -> { hurt(p, t, 9); t.setFireTicks(140); },
                    end -> {
                        w.spawnParticle(Particle.EXPLOSION, end, 2, 0.5, 0.5, 0.5, 0);
                        w.spawnParticle(Particle.FLAME, end, 60, 1, 1, 1, 0.15);
                        w.playSound(end, Sound.ENTITY_GENERIC_EXPLODE, 1.2f, 1.2f);
                    });
                break;
            }
            case "fire1": {
                w.playSound(base, Sound.ENTITY_BLAZE_SHOOT, 2f, 0.5f);
                Vector dir = base.getDirection().setY(0.12).normalize();
                p.setVelocity(dir.multiply(2.8));
                p.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 200, 0));
                Set<UUID> hit = new HashSet<>();
                repeat(14, 1, t -> {
                    Location l = p.getLocation();
                    w.spawnParticle(Particle.FLAME, l, 25, 0.5, 0.4, 0.5, 0.08);
                    w.spawnParticle(Particle.LAVA, l, 4, 0.5, 0.3, 0.5, 0);
                    dust(l.clone().add(0, 1, 0), "fire", 6, 0.5, 2.4f);
                    for (LivingEntity t2 : l.getNearbyLivingEntities(2.8)) {
                        if (canHit(p, t2) && hit.add(t2.getUniqueId())) {
                            hurt(p, t2, 7);
                            t2.setFireTicks(120);
                            t2.setVelocity(dir.clone().multiply(0.8).setY(0.5));
                        }
                    }
                });
                break;
            }
            case "fire2": {
                w.playSound(base, Sound.ENTITY_ENDER_DRAGON_GROWL, 2f, 1.2f);
                w.playSound(base, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.7f);
                w.spawnParticle(Particle.EXPLOSION_EMITTER, base, 3, 1, 0.5, 1, 0);
                Set<UUID> hit = new HashSet<>();
                repeat(100, 1, t -> {
                    Location c = p.getLocation();
                    if (t < 14) {
                        double r = 1 + t * 1.1;
                        ring(c, r, "fire", (int) (r * 8));
                        for (LivingEntity t2 : c.getNearbyLivingEntities(r + 1)) {
                            if (canHit(p, t2) && hit.add(t2.getUniqueId())) {
                                hurt(p, t2, 14);
                                t2.setFireTicks(200);
                                t2.setVelocity(new Vector(0, 1.1, 0));
                            }
                        }
                    } else {
                        // fire tornado around the caster
                        for (int h = 0; h < 10; h++) {
                            double r = 1 + h * 0.45, ang = t * 0.5 + h * 0.8;
                            Location s = c.clone().add(Math.cos(ang) * r, h * 0.8, Math.sin(ang) * r);
                            trail(s, "fire");
                            w.spawnParticle(Particle.LAVA, s, 1, 0.1, 0.1, 0.1, 0);
                        }
                        if (t % 8 == 0) {
                            for (LivingEntity t2 : c.getNearbyLivingEntities(6)) {
                                if (canHit(p, t2)) { hurt(p, t2, 3.5); t2.setFireTicks(80); }
                            }
                            w.playSound(c, Sound.ENTITY_BLAZE_SHOOT, 0.8f, 0.5f);
                        }
                    }
                });
                break;
            }
            case "water0": {
                w.playSound(base, Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED, 2f, 1f);
                travel(p, "water", 30, 1.6, false, t -> {
                    hurt(p, t, 8);
                    t.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 2));
                    Vector pull = p.getLocation().toVector().subtract(t.getLocation().toVector()).normalize().multiply(1.4).setY(0.35);
                    t.setVelocity(pull);
                }, end -> {
                    w.spawnParticle(Particle.SPLASH, end, 80, 1, 1, 1, 0.3);
                    w.playSound(end, Sound.ENTITY_GENERIC_SPLASH, 1.5f, 0.8f);
                });
                break;
            }
            case "water1": {
                w.playSound(base, Sound.BLOCK_BEACON_ACTIVATE, 1.5f, 1.6f);
                w.playSound(base, Sound.ENTITY_PLAYER_SPLASH, 2f, 0.7f);
                Set<UUID> done = new HashSet<>();
                repeat(14, 1, t -> {
                    Location c = p.getLocation();
                    double r = 1 + t * 0.7;
                    ring(c, r, "water", (int) (r * 7));
                    w.spawnParticle(Particle.FALLING_WATER, c.clone().add(0, 2.5, 0), 20, r * 0.5, 0.2, r * 0.5, 0);
                    for (LivingEntity t2 : c.getNearbyLivingEntities(r + 1)) {
                        if (!done.add(t2.getUniqueId())) continue;
                        boolean friend = t2 == p || (t2 instanceof Player && allies(p, (Player) t2));
                        if (friend) {
                            t2.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 160, 3));
                            t2.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 300, 2));
                            t2.addPotionEffect(new PotionEffect(PotionEffectType.INSTANT_HEALTH, 1, 1));
                            t2.setFireTicks(0);
                            w.spawnParticle(Particle.TOTEM_OF_UNDYING, t2.getLocation().add(0, 1, 0), 15, 0.3, 0.6, 0.3, 0.1);
                        } else if (canHit(p, t2)) {
                            Vector away = t2.getLocation().toVector().subtract(c.toVector()).normalize().multiply(1.8).setY(0.6);
                            t2.setVelocity(away);
                            hurt(p, t2, 3);
                        }
                    }
                });
                break;
            }
            case "water2": {
                w.playSound(base, Sound.ITEM_TRIDENT_THUNDER, 2f, 0.6f);
                w.playSound(base, Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED, 2f, 0.5f);
                Vector dir = base.getDirection().setY(0).normalize();
                Vector side = new Vector(-dir.getZ(), 0, dir.getX());
                Location start = base.clone();
                Set<UUID> hit = new HashSet<>();
                repeat(32, 1, t -> {
                    Location center = start.clone().add(dir.clone().multiply(2 + t * 1.0));
                    for (int s = -5; s <= 5; s++) {
                        for (int h = 0; h < 5; h += 1) {
                            Location l = center.clone().add(side.clone().multiply(s)).add(0, h * 0.9, 0);
                            w.spawnParticle(Particle.SPLASH, l, 6, 0.3, 0.2, 0.3, 0.2);
                            dust(l, "water", 2, 0.3, 2.4f);
                            if (h == 4) w.spawnParticle(Particle.BUBBLE_POP, l, 2, 0.3, 0.1, 0.3, 0.02);
                        }
                    }
                    if (t % 4 == 0) w.playSound(center, Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED, 1.5f, 0.6f);
                    for (LivingEntity t2 : center.getNearbyLivingEntities(5.5)) {
                        if (canHit(p, t2) && hit.add(t2.getUniqueId())) {
                            hurt(p, t2, 12);
                            t2.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 1));
                        }
                        if (canHit(p, t2) || t2 == p) { /* ride the wave */ }
                        if (canHit(p, t2)) t2.setVelocity(dir.clone().multiply(1.6).setY(0.45));
                    }
                });
                break;
            }
            case "earth0": {
                w.playSound(base, Sound.BLOCK_ANVIL_LAND, 1.5f, 0.6f);
                w.playSound(base, Sound.BLOCK_STONE_BREAK, 2f, 0.5f);
                travel(p, "earth", 32, 1.5, false, t -> {
                    hurt(p, t, 10);
                    t.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 1));
                    t.setVelocity(new Vector(0, 1.2, 0));
                }, end -> {
                    w.spawnParticle(Particle.BLOCK, end, 120, 1.2, 1, 1.2, 0.2, Material.STONE.createBlockData());
                    w.spawnParticle(Particle.EXPLOSION, end, 2, 0.5, 0.5, 0.5, 0);
                    w.playSound(end, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.8f);
                    for (LivingEntity t2 : end.getNearbyLivingEntities(3.5)) {
                        if (canHit(p, t2)) { hurt(p, t2, 4); t2.setVelocity(new Vector(0, 0.6, 0)); }
                    }
                });
                break;
            }
            case "earth1": {
                w.playSound(base, Sound.BLOCK_ANVIL_LAND, 2f, 0.5f);
                w.playSound(base, Sound.ENTITY_IRON_GOLEM_DAMAGE, 2f, 0.6f);
                p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 220, 2));
                p.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 220, 4));
                for (LivingEntity t2 : base.getNearbyLivingEntities(5)) {
                    if (canHit(p, t2)) {
                        hurt(p, t2, 4);
                        t2.setVelocity(t2.getLocation().toVector().subtract(base.toVector()).normalize().multiply(1.6).setY(0.5));
                    }
                }
                ring(base, 4, "earth", 50);
                repeat(220, 2, t -> {
                    if (!p.isOnline()) return;
                    Location c = p.getLocation().add(0, 1, 0);
                    for (int i = 0; i < 6; i++) {
                        double ang = t * 0.25 + i * Math.PI / 3;
                        Location s = c.clone().add(Math.cos(ang) * 1.5, Math.sin(t * 0.1 + i) * 0.7, Math.sin(ang) * 1.5);
                        w.spawnParticle(Particle.BLOCK, s, 4, 0.1, 0.1, 0.1, 0, Material.STONE.createBlockData());
                    }
                });
                break;
            }
            case "earth2": {
                w.playSound(base, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.5f);
                w.playSound(base, Sound.ENTITY_WARDEN_SONIC_BOOM, 2f, 0.6f);
                Set<UUID> hit = new HashSet<>();
                repeat(32, 1, t -> {
                    Location c = base;
                    for (int wave = 0; wave < 2; wave++) {
                        int tt = wave == 0 ? t : t - 12;
                        if (tt < 0 || tt > 16) continue;
                        double r = 1 + tt * 0.95;
                        ring(c, r, "earth", (int) (r * 9));
                        w.spawnParticle(Particle.BLOCK, c, 20, r * 0.6, 0.2, r * 0.6, 0.1, Material.DIRT.createBlockData());
                        for (LivingEntity t2 : c.getNearbyLivingEntities(r + 1)) {
                            if (canHit(p, t2) && (wave == 1 || hit.add(t2.getUniqueId()))) {
                                hurt(p, t2, wave == 0 ? 11 : 5);
                                t2.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 2));
                                t2.setVelocity(new Vector(0, wave == 0 ? 1.0 : 0.6, 0));
                            }
                        }
                    }
                    if (t % 5 == 0) w.playSound(c, Sound.BLOCK_STONE_BREAK, 2f, 0.5f);
                });
                break;
            }
            case "wind0": {
                w.playSound(base, Sound.ENTITY_BREEZE_WIND_BURST, 2f, 0.8f);
                w.playSound(base, Sound.ENTITY_WIND_CHARGE_THROW, 2f, 0.6f);
                Vector dir = p.getEyeLocation().getDirection().normalize();
                Location eye = p.getEyeLocation();
                w.spawnParticle(Particle.GUST_EMITTER_LARGE, eye.clone().add(dir.clone().multiply(4)), 1, 0, 0, 0, 0);
                repeat(8, 1, t -> {
                    for (int a = 0; a < 20; a++) {
                        double ang = a * Math.PI / 10;
                        Vector off = new Vector(Math.cos(ang), Math.sin(ang), 0);
                        double d = 1 + t * 2.0;
                        Vector right = new Vector(-dir.getZ(), 0, dir.getX()).normalize();
                        Vector up = right.clone().crossProduct(dir).normalize();
                        Location l = eye.clone().add(dir.clone().multiply(d)).add(right.clone().multiply(off.getX() * d * 0.4)).add(up.clone().multiply(off.getY() * d * 0.4));
                        trail(l, "wind");
                    }
                });
                for (LivingEntity t2 : p.getWorld().getNearbyLivingEntities(eye, 15)) {
                    if (!canHit(p, t2)) continue;
                    Vector to = t2.getEyeLocation().toVector().subtract(eye.toVector());
                    if (to.length() < 0.1 || dir.angle(to) > Math.toRadians(40)) continue;
                    hurt(p, t2, 7);
                    t2.setVelocity(dir.clone().multiply(2.6).setY(0.7));
                }
                break;
            }
            case "wind1": {
                w.playSound(base, Sound.ENTITY_BREEZE_WIND_BURST, 2f, 1.2f);
                p.setVelocity(base.getDirection().multiply(0.9).setY(1.7));
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 280, 0));
                p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 240, 2));
                p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, 240, 2));
                w.spawnParticle(Particle.GUST_EMITTER_LARGE, base, 1, 0, 0, 0, 0);
                repeat(50, 1, t -> {
                    Location c = p.getLocation();
                    for (int i = 0; i < 2; i++) {
                        double ang = t * 0.6 + i * Math.PI;
                        trail(c.clone().add(Math.cos(ang) * 1.1, 0.3, Math.sin(ang) * 1.1), "wind");
                    }
                });
                break;
            }
            case "wind2": {
                w.playSound(base, Sound.ENTITY_WIND_CHARGE_THROW, 2f, 0.5f);
                Location eye = p.getEyeLocation();
                org.bukkit.util.RayTraceResult r = w.rayTraceBlocks(eye, eye.getDirection(), 14);
                Location center = r != null ? r.getHitPosition().toLocation(w) : eye.clone().add(eye.getDirection().multiply(14));
                repeat(90, 1, t -> {
                    for (int h = 0; h < 12; h++) {
                        double rad = 0.8 + h * 0.5, ang = t * 0.55 + h * 0.7;
                        for (int k = 0; k < 2; k++) {
                            double a2 = ang + k * Math.PI;
                            trail(center.clone().add(Math.cos(a2) * rad, h * 0.8, Math.sin(a2) * rad), "wind");
                        }
                    }
                    if (t % 10 == 0) w.playSound(center, Sound.ENTITY_BREEZE_WIND_BURST, 1.2f, 0.5f);
                    for (LivingEntity t2 : center.getNearbyLivingEntities(8)) {
                        if (!canHit(p, t2)) continue;
                        Vector in = center.toVector().subtract(t2.getLocation().toVector());
                        double len = Math.max(0.5, in.length());
                        t2.setVelocity(in.normalize().multiply(Math.min(1.0, len * 0.18)).setY(0.4).add(new Vector(-in.getZ() * 0.1, 0, in.getX() * 0.1)));
                        if (t % 10 == 0) hurt(p, t2, 3);
                    }
                    if (t == 89) {
                        w.spawnParticle(Particle.EXPLOSION_EMITTER, center.clone().add(0, 2, 0), 2, 1, 1, 1, 0);
                        w.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 2f, 1.4f);
                        for (LivingEntity t2 : center.getNearbyLivingEntities(8)) {
                            if (canHit(p, t2)) { hurt(p, t2, 8); t2.setVelocity(new Vector(0, 1.6, 0)); }
                        }
                    }
                });
                break;
            }
            default:
                break;
        }
    }

    // ================= helpers =================

    private void repeat(int ticks, int period, IntConsumer step) {
        new BukkitRunnable() {
            int t = 0;
            public void run() {
                if (t >= ticks) { cancel(); return; }
                step.accept(t);
                t += period;
            }
        }.runTaskTimer(this, 0L, period);
    }

    private boolean canHit(Player p, Entity t) {
        if (!(t instanceof LivingEntity) || t == p || t instanceof ArmorStand) return false;
        if (t instanceof Player) {
            Player o = (Player) t;
            if (allies(p, o) || !pvpOn()) return false;
            if (o.getGameMode() == GameMode.CREATIVE || o.getGameMode() == GameMode.SPECTATOR) return false;
        }
        return true;
    }

    private void hurt(Player p, LivingEntity t, double dmg) {
        t.setNoDamageTicks(0);
        t.damage(dmg, p);
    }

    // Flies forward in 4-block steps per tick, stopping at walls or targets
    private void travel(Player p, String type, double range, double radius, boolean pierce,
                        Consumer<LivingEntity> onHit, Consumer<Location> onEnd) {
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Set<UUID> hit = new HashSet<>();
        new BukkitRunnable() {
            double d = 1;
            public void run() {
                for (int i = 0; i < 8; i++, d += 0.5) {
                    Location l = eye.clone().add(dir.clone().multiply(d));
                    boolean stop = d > range || l.getBlock().getType().isSolid();
                    if (!stop) {
                        trail(l, type);
                        for (LivingEntity t : l.getNearbyLivingEntities(radius)) {
                            if (canHit(p, t) && hit.add(t.getUniqueId())) {
                                onHit.accept(t);
                                if (!pierce) stop = true;
                            }
                        }
                    }
                    if (stop) {
                        if (onEnd != null) onEnd.accept(l);
                        cancel();
                        return;
                    }
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private Color rgb(String t) {
        switch (t) {
            case "fire": return Color.fromRGB(255, 110, 0);
            case "water": return Color.fromRGB(45, 155, 255);
            case "earth": return Color.fromRGB(110, 190, 60);
            case "avatar": return Color.fromRGB(205, 95, 255);
            default: return Color.fromRGB(215, 245, 245);
        }
    }

    private void dust(Location l, String t, int count, double spread, float size) {
        l.getWorld().spawnParticle(Particle.DUST, l, count, spread, spread, spread, 0, new Particle.DustOptions(rgb(t), size));
    }

    private void trail(Location l, String t) {
        World w = l.getWorld();
        switch (t) {
            case "fire":
                dust(l, "fire", 3, 0.2, 2f);
                w.spawnParticle(Particle.FLAME, l, 3, 0.15, 0.15, 0.15, 0.02);
                w.spawnParticle(Particle.SOUL_FIRE_FLAME, l, 1, 0.1, 0.1, 0.1, 0.01);
                break;
            case "water":
                dust(l, "water", 3, 0.2, 2f);
                w.spawnParticle(Particle.SPLASH, l, 6, 0.2, 0.2, 0.2, 0.1);
                w.spawnParticle(Particle.BUBBLE_POP, l, 2, 0.2, 0.2, 0.2, 0.01);
                break;
            case "earth":
                w.spawnParticle(Particle.BLOCK, l, 6, 0.2, 0.2, 0.2, 0, Material.STONE.createBlockData());
                dust(l, "earth", 2, 0.2, 1.8f);
                w.spawnParticle(Particle.CRIT, l, 2, 0.2, 0.2, 0.2, 0.05);
                break;
            default:
                dust(l, "wind", 3, 0.2, 1.6f);
                w.spawnParticle(Particle.CLOUD, l, 3, 0.15, 0.15, 0.15, 0.02);
                w.spawnParticle(Particle.END_ROD, l, 1, 0.1, 0.1, 0.1, 0.02);
                break;
        }
    }

    private void ring(Location c, double r, String type, int points) {
        for (int i = 0; i < points; i++) {
            double a = 2 * Math.PI * i / points;
            trail(c.clone().add(Math.cos(a) * r, 0.2, Math.sin(a) * r), type);
        }
    }

    // ================= menus =================

    private static class Menu implements InventoryHolder {
        Inventory inventory;
        boolean vote;
        Map<Integer, UUID> targets = new HashMap<>();
        public Inventory getInventory() { return inventory; }
    }

    private void openMenu(Player p) {
        Menu menu = new Menu();
        // The control characters draw the custom background from the resource pack
        menu.inventory = Bukkit.createInventory(menu, 54, ChatColor.WHITE + "\uE000\uE001");
        String[] blurb = {"Burn everything in your path", "Control the flow of the tide",
                "Crush your enemies with stone", "Ride the storm and the sky"};
        for (int i = 0; i < 4; i++) {
            String type = TYPES.get(i);
            ItemStack icon = new ItemStack(Material.PAPER);
            ItemMeta meta = icon.getItemMeta();
            meta.setDisplayName(color(type) + "" + ChatColor.BOLD + type.toUpperCase());
            meta.setItemModel(new NamespacedKey("elements", "icon_" + type));
            String[] names = MOVES.get(type);
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + blurb[i]);
            lore.add("");
            lore.add(ChatColor.WHITE + "Right-click: " + ChatColor.YELLOW + names[0]);
            lore.add(ChatColor.WHITE + "Sneak + right-click: " + ChatColor.YELLOW + names[1]);
            lore.add(ChatColor.WHITE + "Left-click: " + ChatColor.GOLD + names[2]);
            lore.add("");
            lore.add(ChatColor.GREEN + "Click to choose (permanent)");
            meta.setLore(lore);
            icon.setItemMeta(meta);
            menu.inventory.setItem(19 + i * 2, icon);
            menu.inventory.setItem(28 + i * 2, icon);
        }
        p.openInventory(menu.inventory);
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 0.6f, 1.8f);
    }

    private void openVote(Player p) {
        if (nation(p) == null) { p.sendMessage("You are not in a nation yet."); return; }
        if (!data.getBoolean("electionOpen")) { p.sendMessage("The election is not open."); return; }
        Menu menu = new Menu();
        menu.vote = true;
        menu.inventory = Bukkit.createInventory(menu, 54, ChatColor.WHITE + "\uE000\uE002");
        int slot = 0;
        for (Player o : getServer().getOnlinePlayers()) {
            if (!allies(p, o) || slot >= 36) continue;
            int votes = 0;
            if (data.isConfigurationSection("votes." + nation(p))) {
                for (String voter : data.getConfigurationSection("votes." + nation(p)).getKeys(false)) {
                    if (o.getUniqueId().toString().equals(data.getString("votes." + nation(p) + "." + voter))) votes++;
                }
            }
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(o);
            meta.setDisplayName(ChatColor.LIGHT_PURPLE + o.getName());
            meta.setLore(Arrays.asList(ChatColor.GRAY + "Votes: " + ChatColor.WHITE + votes, ChatColor.GREEN + "Click to vote"));
            head.setItemMeta(meta);
            menu.targets.put(slot, o.getUniqueId());
            menu.inventory.setItem(slot++, head);
        }
        p.openInventory(menu.inventory);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu)) return;
        e.setCancelled(true);
        Menu menu = (Menu) e.getInventory().getHolder();
        Player p = (Player) e.getWhoClicked();
        int slot = e.getRawSlot();
        if (menu.vote) {
            UUID id = menu.targets.get(slot);
            Player target = id == null ? null : Bukkit.getPlayer(id);
            if (target != null) { p.closeInventory(); castVote(p, target); }
            return;
        }
        if (slot < 19 || slot > 35) return;
        int col = (slot % 9);
        if (col < 1 || col > 7 || col % 2 == 0) return;
        if (element(p) != null) { p.sendMessage("You already chose " + element(p) + "."); return; }
        String type = TYPES.get((col - 1) / 2);
        data.set("players." + p.getUniqueId() + ".element", type);
        save();
        p.closeInventory();
        giveStaff(p);
        announce(p, type);
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    // ================= protections and events =================

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!running() || !(e.getEntity() instanceof Player)) return;
        Entity source = e.getDamager();
        if (source instanceof Projectile && ((Projectile) source).getShooter() instanceof Player)
            source = (Player) ((Projectile) source).getShooter();
        if (source instanceof Player && source != e.getEntity()
                && (!pvpOn() || allies((Player) source, (Player) e.getEntity()))) e.setCancelled(true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (running() && data.getLong("players." + p.getUniqueId() + ".entered") != data.getLong("start")) enter(p);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        if (!running() || nation(p) == null) return;
        if (!e.isBedSpawn() && !e.isAnchorSpawn()) e.setRespawnLocation(home(nation(p)));
        getServer().getScheduler().runTask(this, () -> giveStaff(p));
    }
}
