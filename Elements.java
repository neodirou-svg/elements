import java.io.File;
import java.io.IOException;
import java.util.*;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

public class Elements extends JavaPlugin implements Listener {
    private static final String[] NATIONS = {"red", "blue", "green", "yellow"};
    private static final List<String> TYPES = Arrays.asList("fire", "water", "earth", "wind");
    // Home corners, in the same order as NATIONS
    private static final int[][] CORNERS = {{-1, -1}, {1, -1}, {-1, 1}, {1, 1}};

    private YamlConfiguration data;
    private File dataFile;
    private NamespacedKey staffKey;
    private final Map<String, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Location> safe = new HashMap<>();

    @Override
    public void onEnable() {
        getConfig().addDefault("wall-hours", 24);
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

    private void save() {
        try { data.save(dataFile); }
        catch (IOException e) { getLogger().severe("Could not save data: " + e.getMessage()); }
    }

    // ---------- game state ----------

    private boolean running() { return data.getLong("start") > 0; }
    private double hours() { return (System.currentTimeMillis() - data.getLong("start")) / 3600000.0; }
    private boolean wallsUp() { return running() && !data.getBoolean("wallsDown"); }
    private String nation(Player p) { return data.getString("players." + p.getUniqueId() + ".nation"); }
    private String element(Player p) { return data.getString("players." + p.getUniqueId() + ".element"); }
    private boolean isAvatar(Player p) {
        String n = nation(p);
        return n != null && p.getUniqueId().toString().equals(data.getString("avatar." + n));
    }
    private boolean allies(Player a, Player b) { return nation(a) != null && nation(a).equals(nation(b)); }

    private World world() { return getServer().getWorlds().get(0); }

    private Location home(String nation) {
        int i = Arrays.asList(NATIONS).indexOf(nation);
        int x = CORNERS[i][0] * 750, z = CORNERS[i][1] * 750;
        return new Location(world(), x + 0.5, world().getHighestBlockYAt(x, z) + 1, z + 0.5);
    }

    private boolean inHome(Location l, String nation) {
        int i = Arrays.asList(NATIONS).indexOf(nation);
        double x = l.getX() * CORNERS[i][0], z = l.getZ() * CORNERS[i][1];
        return x >= 500 && x <= 1000 && z >= 500 && z <= 1000;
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
        p.sendMessage(ChatColor.GOLD + "You are in the " + nation(p) + " nation.");
        if (element(p) == null) p.sendMessage("Pick your power: /en element <fire|water|earth|wind>");
    }

    private void tick() {
        if (!running()) return;
        if (wallsUp() && hours() >= getConfig().getDouble("wall-hours")) {
            data.set("wallsDown", true);
            save();
            Bukkit.broadcastMessage(ChatColor.RED + "THE WALLS HAVE FALLEN!");
        }
        double electionStart = getConfig().getDouble("election-starts-after-hours");
        if (hours() >= electionStart && !data.getBoolean("electionOpen") && !data.getBoolean("electionDone")) {
            data.set("electionOpen", true);
            save();
            Bukkit.broadcastMessage(ChatColor.AQUA + "Avatar elections are open! Use /en vote <player>");
        }
        if (data.getBoolean("electionOpen")
                && hours() >= electionStart + getConfig().getDouble("election-length-hours")) {
            endElection();
        }
        if (!wallsUp()) return;
        for (Player p : getServer().getOnlinePlayers()) {
            String n = nation(p);
            if (n == null || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
            Location l = p.getLocation();
            if (l.getWorld() != world()) continue;
            if (inHome(l, n)) {
                safe.put(p.getUniqueId(), l);
                showWall(p, n);
            } else {
                p.leaveVehicle();
                p.teleport(safe.getOrDefault(p.getUniqueId(), home(n)));
                p.sendMessage(ChatColor.RED + "The wall is still up!");
            }
        }
    }

    // Particles along the two inner sides of a home, only near the player
    private void showWall(Player p, String n) {
        int i = Arrays.asList(NATIONS).indexOf(n);
        Location l = p.getLocation();
        double wx = CORNERS[i][0] * 500, wz = CORNERS[i][1] * 500;
        for (int a = -6; a <= 6; a += 2) {
            for (int y = 0; y <= 4; y += 2) {
                if (Math.abs(l.getX() - wx) < 12)
                    p.spawnParticle(Particle.FLAME, wx, l.getY() + y, l.getZ() + a, 1, 0, 0, 0, 0);
                if (Math.abs(l.getZ() - wz) < 12)
                    p.spawnParticle(Particle.FLAME, l.getX() + a, l.getY() + y, wz, 1, 0, 0, 0, 0);
            }
        }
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
        }
        data.set("electionOpen", false);
        data.set("electionDone", true);
        save();
    }

    // ---------- commands ----------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "";
        String arg = args.length > 1 ? args[1].toLowerCase() : "";
        boolean admin = sender.hasPermission("elements.admin");

        if (sub.equals("start") && admin) {
            if (running()) { sender.sendMessage("Already running. Use /en stop first."); return true; }
            data.set("start", System.currentTimeMillis());
            data.set("wallsDown", false);
            data.set("electionOpen", false);
            data.set("electionDone", false);
            data.set("votes", null);
            data.set("avatar", null);
            world().getWorldBorder().setCenter(0, 0);
            world().getWorldBorder().setSize(2000);
            List<Player> players = new ArrayList<>(getServer().getOnlinePlayers());
            save();
            Collections.shuffle(players);
            players.forEach(this::enter);
            Bukkit.broadcastMessage(ChatColor.GOLD + "The season has begun!");
        } else if (sub.equals("stop") && admin) {
            data.set("start", 0);
            save();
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
        } else if (sub.equals("element") && TYPES.contains(arg)) {
            Player p = (Player) sender;
            if (element(p) != null && !admin) { p.sendMessage("You already chose " + element(p) + "."); return true; }
            data.set("players." + p.getUniqueId() + ".element", arg);
            save();
            giveStaff(p);
            p.sendMessage(ChatColor.GREEN + "You are now a " + arg + " bender!");
        } else if (sub.equals("vote") && args.length > 1) {
            Player p = (Player) sender;
            Player target = Bukkit.getPlayerExact(args[1]);
            if (!data.getBoolean("electionOpen")) p.sendMessage("The election is not open.");
            else if (target == null || !allies(p, target)) p.sendMessage("Vote for an online player in your nation.");
            else {
                data.set("votes." + nation(p) + "." + p.getUniqueId(), target.getUniqueId().toString());
                save();
                p.sendMessage("Vote saved for " + target.getName() + ".");
            }
        } else if (sub.equals("staff")) {
            giveStaff((Player) sender);
        } else {
            sender.sendMessage("/en element <fire|water|earth|wind>, /en vote <player>, /en staff");
        }
        return true;
    }

    // ---------- staff and powers ----------

    private boolean isStaff(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(staffKey);
    }

    private void giveStaff(Player p) {
        for (ItemStack item : p.getInventory().getContents()) if (isStaff(item)) return;
        ItemStack staff = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = staff.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + "Bending Staff");
        meta.getPersistentDataContainer().set(staffKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        staff.setItemMeta(meta);
        p.getInventory().addItem(staff);
    }

    // The Avatar presses the swap-hands key to change element
    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!isStaff(p.getInventory().getItemInMainHand())) return;
        e.setCancelled(true);
        if (!isAvatar(p)) return;
        String next = TYPES.get((TYPES.indexOf(element(p)) + 1) % TYPES.size());
        data.set("players." + p.getUniqueId() + ".element", next);
        save();
        p.sendMessage(ChatColor.LIGHT_PURPLE + "Element: " + next);
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !isStaff(e.getItem())) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        String type = element(p);
        if (!running() || type == null) return;
        boolean special = p.isSneaking();
        String key = p.getUniqueId() + type + special;
        long now = System.currentTimeMillis();
        long left = cooldowns.getOrDefault(key, 0L) - now;
        if (left > 0) { p.sendMessage("Wait " + (left / 1000 + 1) + "s"); return; }
        cooldowns.put(key, now + (special ? 15000 : 5000));
        if (special) special(p, type);
        else attack(p, type);
    }

    private void attack(Player p, String type) {
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection();
        Particle particle = type.equals("fire") ? Particle.FLAME : type.equals("water") ? Particle.SPLASH
                : type.equals("earth") ? Particle.CRIT : Particle.CLOUD;
        RayTraceResult hit = p.getWorld().rayTrace(eye, dir, 20, FluidCollisionMode.NEVER, true, 0.5,
                en -> en instanceof LivingEntity && en != p);
        double range = hit == null ? 20 : hit.getHitPosition().distance(eye.toVector());
        for (double d = 1; d < range; d += 0.5) {
            p.getWorld().spawnParticle(particle, eye.clone().add(dir.clone().multiply(d)), 3, 0.1, 0.1, 0.1, 0);
        }
        if (hit == null || !(hit.getHitEntity() instanceof LivingEntity)) return;
        LivingEntity t = (LivingEntity) hit.getHitEntity();
        if (t instanceof Player && (allies(p, (Player) t) || wallsUp())) return;
        t.damage(type.equals("fire") ? 5 : 4, p);
        if (type.equals("fire")) t.setFireTicks(60);
        if (type.equals("water")) t.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 1));
        if (type.equals("earth")) t.setVelocity(new Vector(0, 0.9, 0));
        if (type.equals("wind")) t.setVelocity(dir.clone().multiply(1.8).setY(0.5));
    }

    private void special(Player p, String type) {
        if (type.equals("fire")) {
            p.setVelocity(p.getLocation().getDirection().multiply(1.6));
            p.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 200, 0));
        } else if (type.equals("water")) {
            heal(p);
            for (Entity en : p.getNearbyEntities(8, 8, 8)) {
                if (en instanceof Player && allies(p, (Player) en)) heal((Player) en);
            }
        } else if (type.equals("earth")) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 140, 1));
        } else {
            p.setVelocity(p.getLocation().getDirection().multiply(0.8).setY(1.3));
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 160, 0));
        }
    }

    private void heal(Player p) {
        p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 100, 1));
    }

    // ---------- protections ----------

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!running() || !(e.getEntity() instanceof Player)) return;
        Entity source = e.getDamager();
        if (source instanceof Projectile && ((Projectile) source).getShooter() instanceof Player)
            source = (Player) ((Projectile) source).getShooter();
        if (source instanceof Player && source != e.getEntity()
                && (wallsUp() || allies((Player) source, (Player) e.getEntity()))) e.setCancelled(true);
    }

    @EventHandler
    public void onPortal(PlayerPortalEvent e) {
        if (wallsUp()) e.setCancelled(true);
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
        if (wallsUp() || (!e.isBedSpawn() && !e.isAnchorSpawn())) e.setRespawnLocation(home(nation(p)));
        getServer().getScheduler().runTask(this, () -> giveStaff(p));
    }
}
