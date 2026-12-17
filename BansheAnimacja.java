package pl.banshels.animacja;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

public final class BansheAnimacja extends JavaPlugin {

    private AnimationStore store;
    private AnimationManager manager;

    @Override
    public void onEnable() {
        store = new AnimationStore(this);
        if (!store.load()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        manager = new AnimationManager(this, store);
        manager.start();

        PluginCommand command = getCommand("banimacja");
        if (command != null) {
            AnimationCommand executor = new AnimationCommand(store, manager);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
        getLogger().info("BansheAnimacja wlaczony.");
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            manager.shutdown();
        }
    }
}

final class Text {

    private static final LegacyComponentSerializer AMPERSAND = LegacyComponentSerializer.legacyAmpersand();

    private Text() {
    }

    static Component color(String text) {
        return AMPERSAND.deserialize(text);
    }
}

/** Jedna postawiona postac z animacja. */
final class Npc {

    final UUID id;
    final int type;
    final String worldName;
    final double x;
    final double y;
    final double z;
    float facing; // radiany: 0 = patrzy na poludnie (+Z)
    ItemDisplay[] parts;
    int age;

    Npc(UUID id, int type, String worldName, double x, double y, double z, float facing) {
        this.id = id;
        this.type = type;
        this.worldName = worldName;
        this.x = x;
        this.y = y;
        this.z = z;
        this.facing = facing;
    }
}

/** Zapis postaci w animations.yml. */
final class AnimationStore {

    private final BansheAnimacja plugin;
    private final File file;
    private final List<Npc> npcs = new ArrayList<>();
    private boolean flip = false;
    private boolean loaded = false;

    AnimationStore(BansheAnimacja plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "animations.yml");
    }

    boolean load() {
        plugin.getDataFolder().mkdirs();
        if (file.exists()) {
            YamlConfiguration yml = new YamlConfiguration();
            try {
                yml.load(file);
            } catch (IOException | InvalidConfigurationException e) {
                plugin.getLogger().log(Level.SEVERE,
                        "Nie mozna wczytac animations.yml - plugin zostaje wylaczony, aby nie utracic danych.", e);
                return false;
            }
            flip = yml.getBoolean("flip", false);
            for (Map<?, ?> map : yml.getMapList("npcs")) {
                try {
                    UUID id = UUID.fromString(String.valueOf(map.get("id")));
                    int type = ((Number) map.get("type")).intValue();
                    String world = String.valueOf(map.get("world"));
                    double x = ((Number) map.get("x")).doubleValue();
                    double y = ((Number) map.get("y")).doubleValue();
                    double z = ((Number) map.get("z")).doubleValue();
                    float facing = ((Number) map.get("facing")).floatValue();
                    npcs.add(new Npc(id, type, world, x, y, z, facing));
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "Pominieto uszkodzony wpis w animations.yml", e);
                }
            }
        }
        loaded = true;
        return true;
    }

    boolean isFlip() {
        return flip;
    }

    void setFlip(boolean flip) {
        this.flip = flip;
        save();
    }

    List<Npc> all() {
        return new ArrayList<>(npcs);
    }

    void add(Npc npc) {
        npcs.add(npc);
        save();
    }

    void remove(Npc npc) {
        npcs.remove(npc);
        save();
    }

    void save() {
        if (!loaded) {
            return;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Npc npc : npcs) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", npc.id.toString());
            map.put("type", npc.type);
            map.put("world", npc.worldName);
            map.put("x", npc.x);
            map.put("y", npc.y);
            map.put("z", npc.z);
            map.put("facing", (double) npc.facing);
            list.add(map);
        }
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("flip", flip);
        yml.set("npcs", list);
        try {
            plugin.getDataFolder().mkdirs();
            Path target = file.toPath();
            Path tmp = new File(plugin.getDataFolder(), "animations.yml.tmp").toPath();
            Files.writeString(tmp, yml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Nie udalo sie zapisac animations.yml!", e);
        }
    }
}

/** Buduje postac z 8 ItemDisplay (modele z resource packa), animuje ja i obraca do gracza. */
final class AnimationManager {

    private static final String[] PART_NAMES = {
            "body", "head", "arm_r_up", "arm_r_lo", "arm_l_up", "arm_l_lo", "leg_r", "leg_l"};
    private static final int ARM_R_UP = 2;
    private static final int ARM_R_LO = 3;
    private static final int ARM_L_UP = 4;
    private static final int ARM_L_LO = 5;
    private static final int PARTS = 8;

    /** Punkty obrotu czesci ciala (w pikselach skorki, stopy w y = 0). */
    private static final float[][] PIVOT = {
            {0f, 18f, 0f},      // body
            {0f, 24f, 0f},      // head (szyja)
            {-5.5f, 21.5f, 0f}, // prawe ramie
            {-5.5f, 17.5f, 0f}, // prawy lokiec
            {5.5f, 21.5f, 0f},  // lewe ramie
            {5.5f, 17.5f, 0f},  // lewy lokiec
            {-2f, 12f, 0f},     // prawa noga
            {2f, 12f, 0f}       // lewa noga
    };
    private static final int[] PARENT = {-1, -1, -1, ARM_R_UP, -1, ARM_L_UP, -1, -1};

    private static final float SCALE = 0.9375f;
    private static final float UNIT = SCALE / 16f;
    private static final int PERIOD = 80;         // dlugosc petli animacji w tickach (4 s)
    private static final double RANGE = 32.0;     // dalej od gracza postac stoi
    private static final float TURN_STEP = 0.26f; // ok. 15 stopni na krok

    private final BansheAnimacja plugin;
    private final AnimationStore store;
    private BukkitTask task;

    AnimationManager(BansheAnimacja plugin, AnimationStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
        }
        for (Npc npc : store.all()) {
            removeParts(npc);
        }
    }

    void removeParts(Npc npc) {
        if (npc.parts != null) {
            for (ItemDisplay display : npc.parts) {
                if (display != null) {
                    display.remove();
                }
            }
            npc.parts = null;
        }
    }

    private boolean partsValid(Npc npc) {
        if (npc.parts == null) {
            return false;
        }
        for (ItemDisplay display : npc.parts) {
            if (display == null || !display.isValid()) {
                return false;
            }
        }
        return true;
    }

    private ItemStack partItem(String name) {
        ItemStack item = new ItemStack(Material.STICK);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("banshe", "npc_" + name));
        item.setItemMeta(meta);
        return item;
    }

    private void spawnParts(World world, Npc npc) {
        Location location = new Location(world, npc.x, npc.y, npc.z);
        ItemDisplay[] parts = new ItemDisplay[PARTS];
        for (int i = 0; i < PARTS; i++) {
            ItemStack item = partItem(PART_NAMES[i]);
            parts[i] = world.spawn(location, ItemDisplay.class, display -> {
                display.setPersistent(false);
                display.setItemStack(item);
                display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                display.setBillboard(Display.Billboard.FIXED);
            });
        }
        npc.parts = parts;
    }

    private void tick() {
        for (Npc npc : store.all()) {
            World world = Bukkit.getWorld(npc.worldName);
            if (world == null) {
                continue;
            }
            int chunkX = ((int) Math.floor(npc.x)) >> 4;
            int chunkZ = ((int) Math.floor(npc.z)) >> 4;
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                npc.parts = null;
                continue;
            }

            boolean fresh = false;
            if (!partsValid(npc)) {
                removeParts(npc);
                spawnParts(world, npc);
                fresh = true;
            }

            Player nearest = null;
            double best = RANGE * RANGE;
            for (Player player : world.getPlayers()) {
                Location l = player.getLocation();
                double dx = l.getX() - npc.x;
                double dy = l.getY() - npc.y;
                double dz = l.getZ() - npc.z;
                double distanceSquared = dx * dx + dy * dy + dz * dz;
                if (distanceSquared < best) {
                    best = distanceSquared;
                    nearest = player;
                }
            }
            if (nearest == null && !fresh) {
                continue; // nikogo w poblizu - postac stoi
            }

            if (nearest != null) {
                double dx = nearest.getLocation().getX() - npc.x;
                double dz = nearest.getLocation().getZ() - npc.z;
                if (dx * dx + dz * dz > 0.01) {
                    float target = (float) Math.atan2(dx, dz);
                    float diff = target - npc.facing;
                    while (diff > Math.PI) {
                        diff -= (float) (2 * Math.PI);
                    }
                    while (diff < -Math.PI) {
                        diff += (float) (2 * Math.PI);
                    }
                    npc.facing += Math.max(-TURN_STEP, Math.min(TURN_STEP, diff));
                }
            }

            npc.age += 2;
            applyTransforms(npc, !fresh);
        }
    }

    private static double ease(double x) {
        double c = Math.max(0, Math.min(1, x));
        return c * c * (3 - 2 * c);
    }

    private static Quaternionf rotZ(double degrees) {
        return new Quaternionf().rotationZ((float) Math.toRadians(degrees));
    }

    /** Animacja machania: reka unosi sie, przedramie macha, reka opada, krotka przerwa. */
    private void pose(Quaternionf[] local, int age) {
        double s = (age % PERIOD) / 20.0;
        double shoulder;
        if (s < 0.6) {
            shoulder = -150 * ease(s / 0.6);
        } else if (s < 2.6) {
            shoulder = -150;
        } else if (s < 3.2) {
            shoulder = -150 * (1 - ease((s - 2.6) / 0.6));
        } else {
            shoulder = 0;
        }
        double window = 0;
        if (s >= 0.4 && s < 2.8) {
            window = Math.min(1.0, Math.min((s - 0.4) / 0.3, (2.8 - s) / 0.3));
        }
        double elbow = window * 25.0 * Math.sin(2 * Math.PI * 2.3 * (s - 0.4));

        local[ARM_R_UP] = rotZ(shoulder);
        local[ARM_R_LO] = rotZ(elbow);
        local[ARM_L_UP] = rotZ(2.0 + 1.5 * Math.sin(2 * Math.PI * 0.4 * s));
    }

    private void applyTransforms(Npc npc, boolean animate) {
        Quaternionf[] local = new Quaternionf[PARTS];
        for (int i = 0; i < PARTS; i++) {
            local[i] = new Quaternionf();
        }
        pose(local, npc.age);

        Quaternionf[] worldRot = new Quaternionf[PARTS];
        Vector3f[] worldPos = new Vector3f[PARTS];
        for (int i = 0; i < PARTS; i++) {
            int parent = PARENT[i];
            if (parent < 0) {
                worldRot[i] = new Quaternionf(local[i]);
                worldPos[i] = new Vector3f(PIVOT[i][0], PIVOT[i][1], PIVOT[i][2]);
            } else {
                worldRot[i] = new Quaternionf(worldRot[parent]).mul(local[i]);
                Vector3f offset = new Vector3f(PIVOT[i][0] - PIVOT[parent][0],
                        PIVOT[i][1] - PIVOT[parent][1],
                        PIVOT[i][2] - PIVOT[parent][2]);
                worldRot[parent].transform(offset);
                worldPos[i] = new Vector3f(worldPos[parent]).add(offset);
            }
        }

        Quaternionf yaw = new Quaternionf().rotationY(npc.facing);
        // ItemDisplay obraca model o 180 stopni wokol Y - kompensujemy to (komenda /banimacja flip to przelacza).
        Quaternionf compensation = store.isFlip() ? new Quaternionf() : new Quaternionf().rotationY((float) Math.PI);

        for (int i = 0; i < PARTS; i++) {
            ItemDisplay display = npc.parts[i];
            Vector3f translation = new Vector3f(worldPos[i]).mul(UNIT);
            yaw.transform(translation);
            Quaternionf rotation = new Quaternionf(yaw).mul(worldRot[i]).mul(compensation);
            display.setInterpolationDuration(animate ? 2 : 0);
            display.setInterpolationDelay(0);
            display.setTransformation(new Transformation(
                    translation, rotation, new Vector3f(SCALE, SCALE, SCALE), new Quaternionf()));
        }
    }
}

/** /banimacja 1, /banimacja delete 1, /banimacja flip */
final class AnimationCommand implements CommandExecutor, TabCompleter {

    private static final String PERMISSION = "banshels.animacja";

    private final AnimationStore store;
    private final AnimationManager manager;

    AnimationCommand(AnimationStore store, AnimationManager manager) {
        this.store = store;
        this.manager = manager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(Text.color("&cNie masz uprawnien do tej komendy."));
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Text.color("&cTa komenda jest dostepna tylko dla graczy."));
            return true;
        }
        if (args.length == 0) {
            player.sendMessage(Text.color("&cUzycie: /banimacja 1 | /banimacja delete 1"));
            return true;
        }

        if (args[0].equalsIgnoreCase("flip")) {
            store.setFlip(!store.isFlip());
            player.sendMessage(Text.color("&aPrzelaczono orientacje modelu. Jesli nadal wyglada zle, wpisz /banimacja flip jeszcze raz."));
            return true;
        }

        if (args[0].equalsIgnoreCase("delete")) {
            if (args.length < 2 || !args[1].equals("1")) {
                player.sendMessage(Text.color("&cUzycie: /banimacja delete 1"));
                return true;
            }
            Npc nearest = null;
            double best = 6.0 * 6.0;
            Location from = player.getLocation();
            for (Npc npc : store.all()) {
                if (npc.type != 1 || !npc.worldName.equals(from.getWorld().getName())) {
                    continue;
                }
                double dx = npc.x - from.getX();
                double dy = npc.y - from.getY();
                double dz = npc.z - from.getZ();
                double distanceSquared = dx * dx + dy * dy + dz * dz;
                if (distanceSquared <= best) {
                    best = distanceSquared;
                    nearest = npc;
                }
            }
            if (nearest == null) {
                player.sendMessage(Text.color("&cNie ma animacji 1 w promieniu 6 blokow."));
                return true;
            }
            manager.removeParts(nearest);
            store.remove(nearest);
            player.sendMessage(Text.color("&aUsunieto animacje 1."));
            return true;
        }

        if (args[0].equals("1")) {
            Location location = player.getLocation();
            float facing = (float) -Math.toRadians(location.getYaw());
            Npc npc = new Npc(UUID.randomUUID(), 1, location.getWorld().getName(),
                    location.getX(), location.getY(), location.getZ(), facing);
            store.add(npc);
            player.sendMessage(Text.color("&aPostawiono animacje 1."));
            return true;
        }

        player.sendMessage(Text.color("&cNa razie dostepna jest tylko animacja 1."));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> result = new ArrayList<>();
        if (!sender.hasPermission(PERMISSION)) {
            return result;
        }
        if (args.length == 1) {
            for (String s : List.of("1", "delete", "flip")) {
                if (s.startsWith(args[0].toLowerCase())) {
                    result.add(s);
                }
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
            result.add("1");
        }
        return result;
    }
}
