package pl.firestar.kalendarz;

import net.md_5.bungee.api.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Kalendarz extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private static final Pattern HEX = Pattern.compile("&#([A-Fa-f0-9]{6})");
    private static final int SLOT_INFO = 49;

    enum Stan { ZABLOKOWANY, DOSTEPNY, ZALEGLY, ODEBRANY, WYGASL }

    static class KalHolder implements InventoryHolder {
        private Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private ZoneId strefa = ZoneId.systemDefault();
    private int miesiac = 12;
    private int dni = 24;
    private int rokStaly = 0;
    private boolean zalegle = true;
    private Set<String> ignorowane = new HashSet<>();

    private File dataFile;
    private YamlConfiguration data;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        wczytaj();
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("kalendarz").setExecutor(this);
        getCommand("kalendarz").setTabCompleter(this);
        getLogger().info("FirestarKalendarz wlaczony.");
    }

    @Override
    public void onDisable() {
        zapisz();
    }

    private void wczytaj() {
        reloadConfig();
        try {
            strefa = ZoneId.of(getConfig().getString("strefa", "Europe/Warsaw"));
        } catch (Exception ex) {
            strefa = ZoneId.systemDefault();
            getLogger().warning("Niepoprawna strefa czasowa w configu, uzywam systemowej.");
        }
        miesiac = Math.min(12, Math.max(1, getConfig().getInt("miesiac", 12)));
        dni = Math.min(24, Math.max(1, getConfig().getInt("dni-w-kalendarzu", 24)));
        rokStaly = getConfig().getInt("rok", 0);
        zalegle = getConfig().getBoolean("odbior-zaleglych", true);
        ignorowane = new HashSet<>(getConfig().getStringList("ignorowane-ip"));
    }

    private void zapisz() {
        try {
            data.save(dataFile);
        } catch (IOException ex) {
            getLogger().severe("Nie udalo sie zapisac data.yml: " + ex.getMessage());
        }
    }

    // ---------- narzedzia ----------

    private static String kolor(String s) {
        if (s == null) return "";
        Matcher m = HEX.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(ChatColor.of("#" + m.group(1)).toString()));
        }
        m.appendTail(sb);
        return ChatColor.translateAlternateColorCodes('&', sb.toString());
    }

    private String msg(String klucz) {
        return kolor(getConfig().getString("wiadomosci." + klucz, ""));
    }

    private String prefix() {
        return msg("prefix");
    }

    private static String ipOf(Player p) {
        if (p.getAddress() == null) return null;
        InetAddress a = p.getAddress().getAddress();
        return a == null ? null : a.getHostAddress();
    }

    private static String sha(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.substring(0, 24);
        } catch (Exception ex) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** Klucz identyfikujacy "odbiorce": hash IP (albo UUID dla ignorowanych IP). */
    private String klucz(Player p) {
        String ip = ipOf(p);
        if (ip == null || ignorowane.contains(ip)) return "uuid-" + p.getUniqueId();
        return "ip-" + sha(ip);
    }

    private int rok() {
        return rokStaly > 0 ? rokStaly : LocalDate.now(strefa).getYear();
    }

    private String sciezka(String klucz, int dzien) {
        return "odebrane." + rok() + "." + klucz + "." + dzien;
    }

    private LocalDate dataDnia(int dzien) {
        return LocalDate.of(rok(), miesiac, dzien);
    }

    private Stan stan(String klucz, int dzien) {
        if (data.contains(sciezka(klucz, dzien))) return Stan.ODEBRANY;
        LocalDate dzis = LocalDate.now(strefa);
        LocalDate d = dataDnia(dzien);
        if (dzis.isBefore(d)) return Stan.ZABLOKOWANY;
        if (dzis.isEqual(d)) return Stan.DOSTEPNY;
        return zalegle ? Stan.ZALEGLY : Stan.WYGASL;
    }

    private static int slotDnia(int dzien) {
        return 10 + ((dzien - 1) / 8) * 9 + (dzien - 1) % 8;
    }

    private int dzienZeSlotu(int slot) {
        int row = slot / 9 - 1;
        int col = slot % 9 - 1;
        if (row < 0 || row > 2 || col < 0 || col > 7) return -1;
        int d = row * 8 + col + 1;
        return d <= dni ? d : -1;
    }

    private Material mat(String nazwa, Material domyslny) {
        Material m = nazwa == null ? null : Material.matchMaterial(nazwa);
        return m == null ? domyslny : m;
    }

    // ---------- GUI ----------

    private void otworz(Player p) {
        KalHolder holder = new KalHolder();
        Inventory inv = Bukkit.createInventory(holder, 54, kolor(getConfig().getString("gui.tytul", "Kalendarz")));
        holder.inv = inv;
        wypelnij(inv, p);
        p.openInventory(inv);
    }

    private void wypelnij(Inventory inv, Player p) {
        inv.clear();
        String klucz = klucz(p);
        int odebrane = 0;
        for (int d = 1; d <= dni; d++) {
            if (data.contains(sciezka(klucz, d))) odebrane++;
            inv.setItem(slotDnia(d), przedmiotDnia(klucz, d));
        }
        inv.setItem(SLOT_INFO, przedmiotInfo(odebrane));
    }

    private String podmien(String t, String klucz, int d) {
        String nick = data.getString(sciezka(klucz, d), "?");
        return t.replace("{dzien}", String.valueOf(d))
                .replace("{data}", dataDnia(d).format(DateTimeFormatter.ofPattern("d.MM")))
                .replace("{nick}", nick)
                .replace("{nazwa}", getConfig().getString("dni." + d + ".nazwa", "Nagroda"));
    }

    private ItemStack przedmiotDnia(String klucz, int d) {
        Stan s = stan(klucz, d);
        String sek = switch (s) {
            case DOSTEPNY -> "dostepny";
            case ZALEGLY -> "zalegly";
            case ODEBRANY -> "odebrany";
            case ZABLOKOWANY -> "zablokowany";
            case WYGASL -> "wygasly";
        };
        ConfigurationSection sec = getConfig().getConfigurationSection("gui.opisy." + sek);
        Material m = mat(getConfig().getString("gui.przedmioty." + sek), Material.CHEST);
        ItemStack it = new ItemStack(m, Math.min(d, 64));
        ItemMeta meta = it.getItemMeta();
        if (meta == null) return it;

        String nazwa = sec == null ? "Dzień " + d : sec.getString("nazwa", "Dzień {dzien}");
        meta.setDisplayName(kolor(podmien(nazwa, klucz, d)));

        List<String> lore = new ArrayList<>();
        List<String> szablon = sec == null ? new ArrayList<>() : sec.getStringList("lore");
        for (String l : szablon) {
            if (l.equals("{nagroda}")) {
                for (String o : getConfig().getStringList("dni." + d + ".opis")) lore.add(kolor(o));
            } else {
                lore.add(kolor(podmien(l, klucz, d)));
            }
        }
        meta.setLore(lore);
        if (s == Stan.DOSTEPNY || s == Stan.ZALEGLY) meta.setEnchantmentGlintOverride(true);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        it.setItemMeta(meta);
        return it;
    }

    private ItemStack przedmiotInfo(int odebrane) {
        ItemStack it = new ItemStack(mat(getConfig().getString("gui.przedmioty.info"), Material.CLOCK));
        ItemMeta meta = it.getItemMeta();
        if (meta == null) return it;
        meta.setDisplayName(kolor(getConfig().getString("gui.info.nazwa", "Kalendarz")));
        List<String> lore = new ArrayList<>();
        for (String l : getConfig().getStringList("gui.info.lore")) {
            lore.add(kolor(l.replace("{odebrane}", String.valueOf(odebrane)).replace("{max}", String.valueOf(dni))));
        }
        meta.setLore(lore);
        it.setItemMeta(meta);
        return it;
    }

    // ---------- odbieranie ----------

    private void odbierz(Player p, int d, Inventory inv) {
        String klucz = klucz(p);
        Stan s = stan(klucz, d);
        switch (s) {
            case ZABLOKOWANY -> {
                p.sendMessage(prefix() + podmien(msg("zablokowany"), klucz, d));
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
                return;
            }
            case ODEBRANY -> {
                p.sendMessage(prefix() + podmien(msg("juz-odebrano"), klucz, d));
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
                return;
            }
            case WYGASL -> {
                p.sendMessage(prefix() + podmien(msg("wygasl"), klucz, d));
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
                return;
            }
            default -> { }
        }

        // najpierw zapis (blokuje kolejne proby z tego IP), potem nagroda
        data.set(sciezka(klucz, d), p.getName());
        zapisz();

        for (String komenda : getConfig().getStringList("dni." + d + ".komendy")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), komenda.replace("%player%", p.getName()));
        }
        p.sendMessage(prefix() + podmien(msg("odebrano"), klucz, d));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.2f);
        wypelnij(inv, p);
    }

    // ---------- eventy ----------

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof KalHolder)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        if (e.getClickedInventory() == null || !e.getClickedInventory().equals(top)) return;
        int d = dzienZeSlotu(e.getSlot());
        if (d < 1) return;
        odbierz(p, d, top);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof KalHolder) e.setCancelled(true);
    }

    // ---------- komendy ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            if (!(s instanceof Player p)) {
                s.sendMessage(prefix() + msg("tylko-gracz"));
                return true;
            }
            otworz(p);
            return true;
        }

        if (!s.hasPermission("firestarkalendarz.admin")) {
            if (s instanceof Player p) otworz(p);
            else s.sendMessage(prefix() + msg("brak-permisji"));
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> {
                wczytaj();
                s.sendMessage(prefix() + msg("przeladowano"));
            }
            case "sprawdz" -> {
                if (args.length < 2) {
                    s.sendMessage(prefix() + msg("uzycie-admin"));
                    return true;
                }
                Player cel = Bukkit.getPlayerExact(args[1]);
                if (cel == null) {
                    s.sendMessage(prefix() + msg("gracz-offline"));
                    return true;
                }
                String klucz = klucz(cel);
                s.sendMessage(prefix() + msg("sprawdz-naglowek").replace("{gracz}", cel.getName()));
                boolean cos = false;
                for (int d = 1; d <= dni; d++) {
                    String nick = data.getString(sciezka(klucz, d));
                    if (nick == null) continue;
                    cos = true;
                    s.sendMessage(msg("sprawdz-wpis").replace("{dzien}", String.valueOf(d)).replace("{nick}", nick));
                }
                if (!cos) s.sendMessage(prefix() + msg("sprawdz-pusto"));
            }
            case "reset" -> {
                if (args.length < 2) {
                    s.sendMessage(prefix() + msg("uzycie-admin"));
                    return true;
                }
                Player cel = Bukkit.getPlayerExact(args[1]);
                if (cel == null) {
                    s.sendMessage(prefix() + msg("gracz-offline"));
                    return true;
                }
                String klucz = klucz(cel);
                if (args.length >= 3) {
                    int d;
                    try {
                        d = Integer.parseInt(args[2]);
                    } catch (NumberFormatException ex) {
                        s.sendMessage(prefix() + msg("uzycie-admin"));
                        return true;
                    }
                    data.set(sciezka(klucz, d), null);
                    s.sendMessage(prefix() + msg("reset-dzien-ok")
                            .replace("{gracz}", cel.getName()).replace("{dzien}", String.valueOf(d)));
                } else {
                    data.set("odebrane." + rok() + "." + klucz, null);
                    s.sendMessage(prefix() + msg("reset-ok").replace("{gracz}", cel.getName()));
                }
                zapisz();
            }
            default -> s.sendMessage(prefix() + msg("uzycie-admin"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (!s.hasPermission("firestarkalendarz.admin")) return out;
        if (args.length == 1) {
            for (String o : List.of("reload", "sprawdz", "reset")) {
                if (o.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(o);
            }
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("sprawdz") || args[0].equalsIgnoreCase("reset"))) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
            }
        }
        return out;
    }
}
