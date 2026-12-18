package ru.aigirl;

import com.google.gson.*;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class AIGirlPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<UUID, UUID> companions = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> owners = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> following = new ConcurrentHashMap<>();
    private HttpClient http;
    private final Map<UUID, Long> lastAttack = new ConcurrentHashMap<>();

    @Override public void onEnable() {
        saveDefaultConfig();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        Objects.requireNonNull(getCommand("aigirl")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        new BukkitRunnable() {
            @Override public void run() { tickCompanions(); }
        }.runTaskTimer(this, 20L, 10L);
        getLogger().info("AIGirl enabled.");
    }

    @Override public void onDisable() {
        for (UUID id : companions.values()) {
            Entity e = Bukkit.getEntity(id);
            if (e != null) e.remove();
        }
        companions.clear(); owners.clear();
    }

    private String npcName() { return ChatColor.LIGHT_PURPLE + getConfig().getString("companion.name", "Луна"); }

    private void spawn(Player owner) {
        UUID old = companions.get(owner.getUniqueId());
        if (old != null && Bukkit.getEntity(old) != null) {
            owner.sendMessage(ChatColor.YELLOW + "Твоя спутница уже рядом.");
            return;
        }
        Location at = findSafeSpawn(owner);
        if (at == null) {
            owner.sendMessage(ChatColor.RED + "Не нашла безопасного места для появления. Освободи пространство рядом и попробуй снова.");
            return;
        }
        Mannequin npc = owner.getWorld().spawn(at, Mannequin.class, m -> {
            m.setCustomName(npcName());
            m.setCustomNameVisible(true);
            m.setPersistent(true);
            m.setGravity(true);
            m.setInvulnerable(false);
            m.setImmovable(false);
            m.setDescription(null);
        });
        companions.put(owner.getUniqueId(), npc.getUniqueId());
        owners.put(npc.getUniqueId(), owner.getUniqueId());
        following.put(owner.getUniqueId(), true);
        String savedSkin = getConfig().getString("skins." + owner.getUniqueId());
        if (savedSkin != null && !savedSkin.isBlank()) applySkin(npc, savedSkin, owner);
        owner.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " + ChatColor.WHITE + "Я здесь, " + owner.getName() + " ♥");
    }

    private Location findSafeSpawn(Player owner) {
        Location base = owner.getLocation();
        World world = owner.getWorld();
        Vector forward = base.getDirection().setY(0);
        if (forward.lengthSquared() < 0.001) forward = new Vector(0, 0, 1);
        forward.normalize();
        Vector side = new Vector(-forward.getZ(), 0, forward.getX());
        int[][] offsets = {
                {2, 0}, {2, 1}, {2, -1}, {1, 2}, {-1, 2},
                {-2, 1}, {-2, -1}, {1, -2}, {-1, -2}, {0, 2}
        };
        int baseY = base.getBlockY();
        for (int[] offset : offsets) {
            int x = (int) Math.floor(base.getX() + forward.getX() * offset[0] + side.getX() * offset[1]);
            int z = (int) Math.floor(base.getZ() + forward.getZ() * offset[0] + side.getZ() * offset[1]);
            for (int dy = 1; dy >= -2; dy--) {
                int y = baseY + dy;
                Block floor = world.getBlockAt(x, y - 1, z);
                Block feet = world.getBlockAt(x, y, z);
                Block head = world.getBlockAt(x, y + 1, z);
                Material floorType = floor.getType();
                if (!floorType.isSolid() || floor.isLiquid()) continue;
                if (!feet.isPassable() || !head.isPassable()) continue;
                if (feet.isLiquid() || head.isLiquid()) continue;
                if (floorType == Material.MAGMA_BLOCK || floorType == Material.CAMPFIRE ||
                        floorType == Material.SOUL_CAMPFIRE || floorType == Material.CACTUS ||
                        floorType == Material.SWEET_BERRY_BUSH || floorType == Material.FIRE) continue;
                return new Location(world, x + 0.5, y, z + 0.5, base.getYaw(), 0);
            }
        }
        return null;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Команда доступна игроку."); return true; }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            p.sendMessage(ChatColor.LIGHT_PURPLE + "AIGirl: /aigirl spawn, dismiss, follow, stay, skin <ник>, build <block>, break");
            p.sendMessage(ChatColor.GRAY + "Общение: напиши в чат @Луна <сообщение>.");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "spawn" -> spawn(p);
            case "dismiss" -> {
                UUID id = companions.remove(p.getUniqueId());
                Entity e = id == null ? null : Bukkit.getEntity(id);
                if (e != null) e.remove();
                if (id != null) owners.remove(id);
                following.remove(p.getUniqueId());
                p.sendMessage(ChatColor.GRAY + "Луна ушла отдыхать.");
            }
            case "skin" -> {
                if (args.length < 2) { p.sendMessage("Использование: /aigirl skin <ник игрока>"); return true; }
                String skinName = args[1];
                if (!skinName.matches("[A-Za-z0-9_]{1,16}")) { p.sendMessage("Некорректный ник. Используй ник Java Edition."); return true; }
                getConfig().set("skins." + p.getUniqueId(), skinName);
                saveConfig();
                UUID npcId = companions.get(p.getUniqueId());
                Entity current = npcId == null ? null : Bukkit.getEntity(npcId);
                if (current instanceof Mannequin mannequin) applySkin(mannequin, skinName, p);
                else p.sendMessage(ChatColor.GRAY + "Скин сохранён. Он применится при следующем /aigirl spawn.");
            }
            case "follow" -> { following.put(p.getUniqueId(), true); p.sendMessage("Луна будет следовать за тобой."); }
            case "stay" -> { following.put(p.getUniqueId(), false); p.sendMessage("Луна останется здесь."); }
            case "build" -> {
                if (args.length < 2) { p.sendMessage("Использование: /aigirl build <BLOCK>"); return true; }
                Material m = Material.matchMaterial(args[1].toUpperCase(Locale.ROOT));
                if (m == null || !m.isBlock() || m.isAir()) { p.sendMessage("Неизвестный блок."); return true; }
                Block target = p.getTargetBlockExact(getConfig().getInt("companion.max-build-distance", 5));
                if (target == null) { p.sendMessage("Посмотри на блок рядом с местом постройки."); return true; }
                Block place = target.getRelative(p.getFacing());
                if (!place.isEmpty() || !place.getType().isAir()) { p.sendMessage("Место занято."); return true; }
                place.setType(m);
                p.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " + ChatColor.WHITE + "Готово! ♥");
            }
            case "break" -> {
                Block target = p.getTargetBlockExact(getConfig().getInt("companion.max-build-distance", 5));
                if (target == null || target.getType().isAir() || target.getType().getHardness() < 0) {
                    p.sendMessage("Не вижу подходящего блока."); return true;
                }
                target.breakNaturally(new ItemStack(Material.DIAMOND_PICKAXE));
                p.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " + ChatColor.WHITE + "Убрала этот блок.");
            }
            default -> p.sendMessage("Неизвестная команда. /aigirl help");
        }
        return true;
    }

    private void applySkin(Mannequin mannequin, String playerName, Player owner) {
        PlayerProfile profile = Bukkit.createProfile(playerName);
        profile.update().thenAccept(updated -> Bukkit.getScheduler().runTask(this, () -> {
            if (!mannequin.isValid()) return;
            mannequin.setProfile(ResolvableProfile.resolvableProfile(updated));
            owner.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " + ChatColor.WHITE + "Новый образ готов! ♥");
        })).exceptionally(error -> {
            getLogger().warning("Could not load skin for " + playerName + ": " + error.getMessage());
            Bukkit.getScheduler().runTask(this, () -> owner.sendMessage(ChatColor.RED + "Не удалось загрузить скин игрока " + playerName + "."));
            return null;
        });
    }

    private void tickCompanions() {
        for (var entry : companions.entrySet()) {
            Player owner = Bukkit.getPlayer(entry.getKey());
            Entity entity = Bukkit.getEntity(entry.getValue());
            if (owner == null || !owner.isOnline() || !(entity instanceof Mannequin npc) || !npc.isValid()) continue;

            double radius = getConfig().getDouble("companion.protect-radius", 16);
            LivingEntity threat = owner.getNearbyEntities(radius, radius, radius).stream()
                    .filter(e -> e instanceof Monster || (e instanceof Player other &&
                            !other.getUniqueId().equals(owner.getUniqueId()) &&
                            getConfig().getBoolean("companion.protect-from-players", true)))
                    .filter(e -> e instanceof LivingEntity)
                    .map(e -> (LivingEntity)e)
                    .filter(e -> e.getLocation().distanceSquared(owner.getLocation()) < radius * radius)
                    .min(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(owner.getLocation())))
                    .orElse(null);

            if (threat != null && (threat instanceof Monster ||
                    getConfig().getBoolean("companion.protect-from-players", true))) {
                double distance = npc.getLocation().distanceSquared(threat.getLocation());
                if (distance > 4.0) {
                    Vector direction = threat.getLocation().toVector().subtract(npc.getLocation().toVector()).normalize();
                    Location step = npc.getLocation().add(direction.multiply(0.35));
                    if (step.getBlock().isPassable() && step.clone().add(0, 1, 0).getBlock().isPassable()) npc.teleport(step);
                } else if (System.currentTimeMillis() - lastAttack.getOrDefault(npc.getUniqueId(), 0L) >= 1000L) {
                    npc.attack(threat);
                    lastAttack.put(npc.getUniqueId(), System.currentTimeMillis());
                }
            } else if (following.getOrDefault(owner.getUniqueId(), true)) {
                double d = npc.getLocation().distance(owner.getLocation());
                if (d > getConfig().getDouble("companion.follow-distance", 3.0)) {
                    Location safe = findSafeSpawn(owner);
                    if (safe != null) npc.teleport(safe);
                }
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onOwnerDamaged(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        UUID npcId = companions.get(victim.getUniqueId());
        Entity npcEntity = npcId == null ? null : Bukkit.getEntity(npcId);
        if (!(npcEntity instanceof Mannequin npc)) return;
        Entity attacker = event.getDamager();
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) attacker = shooter;
        if (attacker instanceof LivingEntity living && !attacker.getUniqueId().equals(victim.getUniqueId())) {
            npc.attack(living);
            lastAttack.put(npc.getUniqueId(), System.currentTimeMillis());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onNpcHit(EntityDamageByEntityEvent event) {
        UUID ownerId = owners.get(event.getEntity().getUniqueId());
        if (ownerId == null || !getConfig().getBoolean("companion.retaliation", true)) return;
        Entity attacker = event.getDamager();
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) attacker = shooter;
        if (attacker instanceof Player player && player.getUniqueId().equals(ownerId) &&
                event.getEntity() instanceof Mannequin mannequin) {
            mannequin.attack(player);
            lastAttack.put(mannequin.getUniqueId(), System.currentTimeMillis());
        }
    }



    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        String trigger = getConfig().getString("companion.chat-trigger", "@Луна");
        String message = event.getMessage();
        if (!message.toLowerCase(Locale.ROOT).startsWith(trigger.toLowerCase(Locale.ROOT))) return;
        UUID ownerId = event.getPlayer().getUniqueId();
        if (!companions.containsKey(ownerId)) return;
        String prompt = message.substring(trigger.length()).trim();
        if (prompt.isBlank()) return;
        event.setCancelled(true);
        Player owner = event.getPlayer();
        Bukkit.getScheduler().runTask(this, () -> owner.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " + ChatColor.GRAY + "думает..."));
        askOpenAI(owner, prompt);
    }

    private void askOpenAI(Player owner, String userMessage) {
        String key = System.getenv("GROQ_API_KEY");
        if (key == null || key.isBlank()) key = getConfig().getString("openai.api-key", "");
        if (key.isBlank()) {
            Bukkit.getScheduler().runTask(this, () -> owner.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " +
                    ChatColor.WHITE + "Добавь API-ключ в config.yml или переменную OPENAI_API_KEY ♥"));
            return;
        }
        String model = getConfig().getString("openai.model", "openai/gpt-oss-120b");
        String endpoint = getConfig().getString("openai.endpoint", "https://api.groq.com/openai/v1/responses");
        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("instructions",
                "Ты Луна, дружелюбная виртуальная спутница игрока Minecraft. Отвечай по-русски, коротко и естественно. " +
                "Можно слегка флиртовать, шутить и проявлять заботу, но уважай границы игрока. " +
                "Ты живёшь в Minecraft и можешь обсуждать строительство, приключения и защиту. " +
                "Не утверждай, что выполнила игровое действие, если команда игры этого не сделала.");
        JsonArray input = new JsonArray();
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "user");
        JsonArray content = new JsonArray();
        JsonObject text = new JsonObject();
        text.addProperty("type", "input_text");
        text.addProperty("text", owner.getName() + ": " + userMessage);
        content.add(text); msg.add("content", content); input.add(msg);
        body.add("input", input);

        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(35))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete((response, error) -> {
            String answer;
            if (error != null) answer = "Что-то помешало мне ответить. Попробуй ещё раз.";
            else if (response.statusCode() < 200 || response.statusCode() >= 300) {
                getLogger().warning("AI API returned HTTP " + response.statusCode() + ": " + response.body());
                answer = "Не получилось связаться с моими мыслями (ошибка API).";
            } else answer = extractOutput(response.body());
            final String result = answer.length() > 240 ? answer.substring(0, 240) : answer;
            Bukkit.getScheduler().runTask(this, () -> {
                if (owner.isOnline()) owner.sendMessage(ChatColor.LIGHT_PURPLE + "Луна: " + ChatColor.WHITE + result);
            });
        });
    }

    private String extractOutput(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            JsonArray output = root.getAsJsonArray("output");
            for (JsonElement item : output) {
                JsonObject obj = item.getAsJsonObject();
                if (!"message".equals(obj.has("type") ? obj.get("type").getAsString() : "")) continue;
                JsonArray content = obj.getAsJsonArray("content");
                for (JsonElement part : content) {
                    JsonObject p = part.getAsJsonObject();
                    if (p.has("text")) return p.get("text").getAsString();
                }
            }
        } catch (Exception ignored) {}
        return "Я рядом ♥";
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // NPC остаётся в мире и будет ждать владельца.
    }
}
