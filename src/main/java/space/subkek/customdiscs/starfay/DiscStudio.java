package space.subkek.customdiscs.starfay;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;
import space.subkek.customdiscs.CustomDiscs;
import space.subkek.customdiscs.Keys;
import space.subkek.customdiscs.util.YoutubeLinks;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * /discs, the disc studio (moved here from StarfayCore on 2026-12-01): a dialog that records a YouTube song, or a song
 * already in musicdata, on the music disc in hand; and for who may, downloading a song to the server and the jukebox's reach.
 *
 * <p>Each disc recorded here gets an id ({@code starfaycore:disc_id}, the key StarfayCore gave it, so older discs keep it) and
 * a row in {@link DiscRegistry}. {@link DiscManager} lists them ("Mis discos" and {@code /discs admin}) and deletes them. A
 * deleted disc turns blank where it is next seen: put in a jukebox (by hand or hopper, before it plays), in an inventory being
 * opened, in a player's inventory or ender chest when they join, and in every online player's when it is deleted.
 *
 * <p>Each player records up to {@code studio.default-limit} discs, or the highest {@value #LIMIT}{@code <n>} of
 * {@code studio.limits}: their active discs in the registry plus the discs they recorded before it existed
 * ({@code starfaycore:discs_created} in their data). A disc whose id the registry does not know (recorded on StarfayCore after
 * its rows were copied here) joins it when its creator carries it.
 *
 * <p>Folia: everything about a player and their inventories runs on the player's thread.
 */
public final class DiscStudio implements Listener {
  public static final String USE = "starfay.discs";
  public static final String BYPASS = "starfay.discs.bypass";
  public static final String ADMIN = "starfay.discs.admin";
  public static final String LIMIT = "starfay.discs.limit.";
  private static final int NAME = 48;
  private static final int URL = 512;
  private static final Pattern CREATE = Pattern.compile("^/(?:customdiscs:)?(?:customdiscs|cd)\\s+create(?:\\s|$)", Pattern.CASE_INSENSITIVE);
  private static final Pattern AUDIO = Pattern.compile("\\.(mp3|wav|flac|ogg|m4a|opus|aac)(?:$|[?#])", Pattern.CASE_INSENSITIVE);
  private static final List<String> SONG_FILES = List.of("wav", "mp3", "flac");

  /** The song on a recorded disc: {@link Disc#REMOTE} and its link, or {@link Disc#LOCAL} and its file. */
  public record Song(String kind, String source) {
  }

  private final CustomDiscs plugin;
  private final DiscRegistry registry;
  private final DiscManager manager;
  private final NamespacedKey creator = new NamespacedKey("starfaycore", "disc_creator");
  private final NamespacedKey created = new NamespacedKey("starfaycore", "discs_created");
  private final NamespacedKey discId = new NamespacedKey("starfaycore", "disc_id");

  public DiscStudio(final CustomDiscs plugin) {
    this.plugin = plugin;
    this.registry = new DiscRegistry(new File(plugin.getDataFolder(), "discs.yml"));
    this.manager = new DiscManager(this);
  }

  public void enable() {
    this.registry.load();
    this.declareLimits();
    this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
  }

  public void disable() {
    this.registry.saveNow();
  }

  /** Registers the configured limit nodes (default op), so LuckPerms completes them. */
  public void declareLimits() {
    final var manager = this.plugin.getServer().getPluginManager();
    for (final var n : this.plugin.getCDConfig().getStudioLimits()) {
      if (manager.getPermission(LIMIT + n) == null) {
        manager.addPermission(new Permission(LIMIT + n, "Up to " + n + " recorded discs.", PermissionDefault.OP));
      }
    }
  }

  DiscRegistry registry() {
    return this.registry;
  }

  DiscManager manager() {
    return this.manager;
  }

  CustomDiscs plugin() {
    return this.plugin;
  }

  // --- Events ---

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onCommand(final PlayerCommandPreprocessEvent event) {
    if (!this.plugin.getCDConfig().isStudioOnlyFromDialog() || !CREATE.matcher(event.getMessage()).find()
      || granted(event.getPlayer(), BYPASS)) return;
    event.setCancelled(true);
    Text.send(event.getPlayer(), "discs.use-dialog");
  }

  @EventHandler
  public void onJoin(final PlayerJoinEvent event) {
    final var player = event.getPlayer();
    player.getScheduler().run(this.plugin, task -> this.sweep(player), null);
  }

  /** Before the jukebox plays it (NORMAL, which plays even a cancelled click): a deleted disc goes in blank. */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onJukebox(final PlayerInteractEvent event) {
    final Block block = event.getClickedBlock();
    final var item = event.getItem();
    final EquipmentSlot hand = event.getHand();
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || block == null || block.getType() != Material.JUKEBOX || item == null
      || hand == null || !this.deleted(item)) return;
    event.setCancelled(true);
    event.getPlayer().getInventory().setItem(hand, blank(item));
    Text.send(event.getPlayer(), "discs.wiped-one");
  }

  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onHopper(final InventoryMoveItemEvent event) {
    if (event.getDestination().getType() == InventoryType.JUKEBOX && this.deleted(event.getItem())) event.setItem(blank(event.getItem()));
  }

  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onOpen(final InventoryOpenEvent event) {
    if (event.getInventory().getType() == InventoryType.CRAFTING) return;
    if (this.wipe(event.getInventory()) > 0 && event.getPlayer() instanceof final Player player) Text.send(player, "discs.wiped-here");
  }

  // --- The count ---

  static boolean granted(final Player player, final String node) {
    return player.isOp() || player.hasPermission(node);
  }

  /** How many discs a player may have recorded; -1 is no limit. */
  private int limit(final Player player) {
    if (granted(player, BYPASS)) return -1;
    var most = this.plugin.getCDConfig().getStudioDefaultLimit();
    for (final int n : this.plugin.getCDConfig().getStudioLimits()) if (player.hasPermission(LIMIT + n)) most = Math.max(most, n);
    return most;
  }

  int used(final Player player) {
    return this.older(player) + this.registry.active(player.getUniqueId());
  }

  /** The discs a player recorded before the registry that it does not hold yet. */
  int older(final Player player) {
    final var count = player.getPersistentDataContainer().get(this.created, PersistentDataType.INTEGER);
    return count == null ? 0 : Math.max(0, count);
  }

  private void older(final Player player, final int count) {
    if (count <= 0) player.getPersistentDataContainer().remove(this.created);
    else player.getPersistentDataContainer().set(this.created, PersistentDataType.INTEGER, count);
  }

  TagResolver count(final Player player) {
    final var used = this.used(player);
    final var limit = this.limit(player);
    return TagResolver.resolver(Text.unparsed("count", Dialogs.count(used, limit)), Text.unparsed("left", Dialogs.left(used, limit)));
  }

  // --- The items ---

  private static boolean disc(final ItemStack item) {
    return !item.isEmpty() && item.hasData(DataComponentTypes.JUKEBOX_PLAYABLE);
  }

  /** Whether a song is recorded on it: CustomDiscs keeps it under its own namespace. */
  static boolean recorded(final ItemStack item) {
    if (item.isEmpty()) return false;
    return item.getPersistentDataContainer().getKeys().stream().anyMatch(key -> key.getNamespace().equals("customdiscs"));
  }

  @Nullable UUID recordedBy(final ItemStack item) {
    return uuid(item, this.creator);
  }

  @Nullable UUID discId(final ItemStack item) {
    return uuid(item, this.discId);
  }

  private static @Nullable UUID uuid(final ItemStack item, final NamespacedKey key) {
    if (item.isEmpty()) return null;
    final var id = item.getPersistentDataContainer().get(key, PersistentDataType.STRING);
    try {
      return id == null ? null : UUID.fromString(id);
    } catch (final IllegalArgumentException e) {
      return null;
    }
  }

  /** The song on a disc, or null when it has none. */
  static @Nullable Song song(final ItemStack item) {
    if (item.isEmpty()) return null;
    final var data = item.getPersistentDataContainer();
    for (final var key : List.of("remote", "remote-customdisc", "customdiscyt", "customdiscsc")) {
      final var value = data.get(new NamespacedKey("customdiscs", key), PersistentDataType.STRING);
      if (value != null) return new Song(Disc.REMOTE, value);
    }
    for (final var key : List.of("local", "customdisc")) {
      final var value = data.get(new NamespacedKey("customdiscs", key), PersistentDataType.STRING);
      if (value != null) return new Song(Disc.LOCAL, value);
    }
    return null;
  }

  static String plainName(final ItemStack item) {
    return PlainTextComponentSerializer.plainText().serialize(item.effectiveName());
  }

  /** Whether it is a disc of the registry that was deleted. A disc the registry never saw stays. */
  boolean deleted(@Nullable final ItemStack item) {
    if (item == null || !disc(item)) return false;
    final var disc = this.registry.get(this.discId(item));
    return disc != null && !disc.active();
  }

  private static ItemStack blank(final ItemStack item) {
    return ItemStack.of(item.getType(), item.getAmount());
  }

  private int wipe(final Inventory inventory) {
    final var contents = inventory.getContents();
    var wiped = 0;
    for (var slot = 0; slot < contents.length; slot++) {
      if (this.deleted(contents[slot])) {
        inventory.setItem(slot, blank(contents[slot]));
        wiped++;
      }
    }
    return wiped;
  }

  /** On the player's thread: blanks their deleted discs and puts their discs the registry lacks into it. */
  void sweep(final Player player) {
    if (!player.isOnline()) return;
    final var wiped = this.wipe(player.getInventory()) + this.wipe(player.getEnderChest());
    if (wiped > 0) Text.send(player, "discs.wiped", Text.unparsed("amount", wiped));
    this.adopt(player, player.getInventory());
    this.adopt(player, player.getEnderChest());
  }

  private void adopt(final Player player, final Inventory inventory) {
    final var contents = inventory.getContents();
    for (var slot = 0; slot < contents.length; slot++) {
      final var item = contents[slot];
      if (item == null || !disc(item) || !player.getUniqueId().equals(this.recordedBy(item))) continue;
      final var song = song(item);
      if (song == null) continue;
      final var known = this.discId(item);
      if (known != null) {
        // Recorded on StarfayCore after its rows were copied here: the id is already on the item.
        if (this.registry.get(known) == null) {
          this.registry.add(new Disc(known, player.getUniqueId(), player.getName(), plainName(item), song.kind(), song.source(),
            System.currentTimeMillis(), 0, null));
        }
        continue;
      }
      if (this.older(player) <= 0) continue;
      final var id = UUID.randomUUID();
      item.editPersistentDataContainer(data -> data.set(this.discId, PersistentDataType.STRING, id.toString()));
      inventory.setItem(slot, item);
      this.registry.add(new Disc(id, player.getUniqueId(), player.getName(), plainName(item), song.kind(), song.source(),
        System.currentTimeMillis(), 0, null));
      this.older(player, this.older(player) - 1);
    }
  }

  /** Deletes a disc: from its creator's count, and blank wherever it is next seen, every online inventory first. */
  void delete(final Player by, final Disc disc) {
    final var deleted = this.registry.delete(disc.id(), by.getName());
    if (deleted == null) {
      Text.send(by, "discs.already-deleted");
      return;
    }
    Text.send(by, "discs.deleted", Text.unparsed("name", deleted.name()), Text.unparsed("player", deleted.creatorName()));
    final var owner = this.plugin.getServer().getPlayer(deleted.creator());
    if (owner != null && !owner.equals(by)) {
      owner.getScheduler().run(this.plugin, task -> Text.send(owner, "discs.deleted-yours", Text.unparsed("name", deleted.name())), null);
    }
    for (final var online : this.plugin.getServer().getOnlinePlayers()) online.getScheduler().run(this.plugin, task -> this.sweep(online), null);
  }

  // --- The dialogs ---

  /** /discs: on the player's thread. */
  public void open(final Player player) {
    this.sweep(player);
    this.open(player, "", "");
  }

  void open(final Player player, final String name, final String url) {
    final var hand = player.getInventory().getItemInMainHand();
    final List<DialogBody> body = new ArrayList<>();
    body.add(Dialogs.text(Text.render("discs.body")));
    body.add(Dialogs.text(Text.render("discs.slots", this.count(player))));
    body.add(Dialogs.text(disc(hand)
      ? Text.render("discs.hand", net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component("item", hand.effectiveName()))
      : Text.render("discs.no-hand")));
    final List<DialogInput> inputs = List.of(
      DialogInput.text("name", Text.render("discs.name-label")).width(300).initial(name).maxLength(NAME).build(),
      DialogInput.text("url", Text.render("discs.url-label")).width(300).initial(url).maxLength(URL).build());
    final List<ActionButton> buttons = new ArrayList<>();
    buttons.add(Dialogs.button("discs.create", (p, r) -> this.recordLink(p, Dialogs.typed(r, "name", NAME), Dialogs.typed(r, "url", URL))));
    buttons.add(Dialogs.button("discs.files", (p, r) -> this.files(p, Dialogs.typed(r, "name", NAME), Dialogs.typed(r, "url", URL))));
    buttons.add(Dialogs.button("discs.recycle", (p, r) -> this.recycle(p)));
    buttons.add(Dialogs.button("discs.mine", (p, r) -> this.manager.mine(p)));
    if (player.hasPermission("customdiscs.download")) {
      buttons.add(Dialogs.button("discs.download", (p, r) -> this.download(p, Dialogs.typed(r, "name", NAME), Dialogs.typed(r, "url", URL))));
    }
    if (player.hasPermission("customdiscs.distance")) buttons.add(Dialogs.button("discs.distance", (p, r) -> this.distance(p)));
    if (granted(player, ADMIN)) buttons.add(Dialogs.button("discs.admin", (p, r) -> this.manager.admin(p, DiscManager.View.FIRST)));
    Dialogs.show(player, Text.render("discs.title"), body, inputs, buttons, 2, this.close());
  }

  ActionButton close() {
    return Dialogs.button(Text.render("discs.close"), null, 150, (p, r) -> {
    });
  }

  private ActionButton back(final String name, final String url) {
    return Dialogs.button(Text.render("discs.back"), null, 150, (p, r) -> this.open(p, name, url));
  }

  /** A YouTube song on the disc in hand. */
  private void recordLink(final Player player, final String name, final String url) {
    if (url.isEmpty()) {
      Text.send(player, "discs.need-url");
      this.open(player, name, url);
      return;
    }
    final var link = YoutubeLinks.normalize(url);
    if (link == null) {
      Text.send(player, "discs.bad-url");
      this.open(player, name, url);
      return;
    }
    this.record(player, name, Disc.REMOTE, link);
  }

  /**
   * Records a song on the disc in hand and gives it an id in the registry as the player's. Recording over one of their own
   * again keeps its id (and place); one of theirs from before the registry joins it in place of its older count. A disc of
   * someone else's (with the bypass) is deleted from them and becomes a new one.
   */
  private void record(final Player player, final String name, final String kind, final String source) {
    if (name.isEmpty()) {
      Text.send(player, "discs.need-name");
      this.open(player, name, kind.equals(Disc.REMOTE) ? source : "");
      return;
    }
    if (!player.hasPermission("customdiscs.create." + kind)) {
      Text.send(player, "discs.no-permission");
      return;
    }
    final var hand = player.getInventory().getItemInMainHand();
    if (!disc(hand)) {
      Text.send(player, "discs.no-disc");
      return;
    }
    if (kind.equals(Disc.LOCAL) && !this.songFile(source)) {
      Text.send(player, "discs.no-file");
      return;
    }
    final var theirs = player.getUniqueId().equals(this.recordedBy(hand));
    final var known = this.registry.get(this.discId(hand));
    final var again = theirs && known != null && known.active() && known.creator().equals(player.getUniqueId());
    final var older = theirs && known == null && this.discId(hand) == null && this.older(player) > 0;
    final var limit = this.limit(player);
    if (!again && !older && limit >= 0 && this.used(player) >= limit) {
      Text.send(player, "discs.full", this.count(player));
      return;
    }
    final var disc = hand.clone();
    write(this.plugin, disc, kind, source, name);
    if (again) {
      this.registry.rerecord(known, name, kind, source);
    } else {
      if (known != null && known.active()) this.registry.delete(known.id(), player.getName());
      final var id = UUID.randomUUID();
      disc.editPersistentDataContainer(data -> {
        data.set(this.creator, PersistentDataType.STRING, player.getUniqueId().toString());
        data.set(this.discId, PersistentDataType.STRING, id.toString());
      });
      this.registry.add(new Disc(id, player.getUniqueId(), player.getName(), name, kind, source, System.currentTimeMillis(), 0, null));
      if (older) this.older(player, this.older(player) - 1);
    }
    player.getInventory().setItemInMainHand(disc);
    Text.send(player, "discs.created", Text.unparsed("name", name), this.count(player));
  }

  private boolean songFile(final String file) {
    if (file.contains("..") || file.contains("/") || file.contains("\\")) return false;
    final var dot = file.lastIndexOf('.');
    return dot > 0 && SONG_FILES.contains(file.substring(dot + 1).toLowerCase(Locale.ROOT))
      && new File(this.plugin.getMusicData(), file).isFile();
  }

  /** Puts a song on a disc item, the way /cd create does, keeping keys of other plugins. */
  @SuppressWarnings("UnstableApiUsage")
  public static void write(final CustomDiscs plugin, final ItemStack disc, final String kind, final String source, final String name) {
    final var remote = kind.equals(Disc.REMOTE);
    final var meta = disc.getItemMeta();
    meta.displayName(plugin.getLanguage().component(remote ? "disc-name.youtube" : "disc-name.simple").decoration(TextDecoration.ITALIC, false));
    meta.lore(List.of(Component.text(name).decoration(TextDecoration.ITALIC, false).color(NamedTextColor.GRAY)));
    meta.addItemFlags(ItemFlag.values());
    final PersistentDataContainer data = meta.getPersistentDataContainer();
    for (final var key : List.copyOf(data.getKeys())) if (key.getNamespace().equals("customdiscs")) data.remove(key);
    final var key = remote ? Keys.REMOTE_DISC : Keys.LOCAL_DISC;
    data.set(key.key(), key.dataType(), source);
    disc.setItemMeta(meta);
    final var model = remote ? plugin.getCDConfig().getRemoteCustomModelDataYoutube() : plugin.getCDConfig().getLocalCustomModelData();
    if (model != 0) disc.setData(DataComponentTypes.CUSTOM_MODEL_DATA, CustomModelData.customModelData().addFloat(model).build());
  }

  /** The songs in musicdata, as buttons that record one. */
  private void files(final Player player, final String name, final String url) {
    this.plugin.getFoliaLib().getScheduler().runAsync(task -> {
      final var found = this.plugin.getMusicData().listFiles(File::isFile);
      final var songs = found == null ? List.<String>of() : Arrays.stream(found).map(File::getName)
        .sorted(String.CASE_INSENSITIVE_ORDER).limit(60).toList();
      player.getScheduler().run(this.plugin, t -> this.showFiles(player, name, url, songs), null);
    });
  }

  private void showFiles(final Player player, final String name, final String url, final List<String> songs) {
    final List<DialogBody> body = List.of(Dialogs.text(Text.render(songs.isEmpty() ? "discs.files-none" : "discs.files-body")),
      Dialogs.text(Text.render("discs.slots", this.count(player))));
    final List<DialogInput> inputs = List.of(DialogInput.text("name", Text.render("discs.name-label")).width(300).initial(name).maxLength(NAME).build());
    final List<ActionButton> buttons = new ArrayList<>();
    for (final var song : songs) {
      final var plain = song.contains(".") ? song.substring(0, song.lastIndexOf('.')) : song;
      buttons.add(Dialogs.button(Component.text(song), null, 150, (p, r) -> {
        final var typed = Dialogs.typed(r, "name", NAME);
        this.record(p, typed.isEmpty() ? plain : typed, Disc.LOCAL, song);
      }));
    }
    Dialogs.show(player, Text.render("discs.files-title"), body, inputs, buttons, 2, this.back(name, url));
  }

  /** The disc in hand, recorded by this player (or anyone's, with the bypass or admin), back to a blank disc. */
  void recycle(final Player player) {
    final var hand = player.getInventory().getItemInMainHand();
    if (!recorded(hand)) {
      Text.send(player, "discs.not-recorded");
      return;
    }
    final var theirs = player.getUniqueId().equals(this.recordedBy(hand));
    if (!theirs && !granted(player, BYPASS) && !granted(player, ADMIN)) {
      Text.send(player, "discs.not-yours");
      return;
    }
    final var known = this.registry.get(this.discId(hand));
    player.getInventory().setItemInMainHand(blank(hand));
    if (known != null) this.registry.delete(known.id(), player.getName());
    else if (theirs) this.older(player, this.older(player) - 1);
    Text.send(player, "discs.recycled", this.count(player));
  }

  /** A direct audio link saved to the server as a song, named after the disc name. */
  private void download(final Player player, final String name, final String url) {
    if (url.isEmpty() || !url.startsWith("https://") && !url.startsWith("http://") || url.contains(" ")) {
      Text.send(player, url.isEmpty() ? "discs.need-url" : "discs.bad-download-url");
      this.open(player, name, url);
      return;
    }
    final Matcher extension = AUDIO.matcher(url);
    final var file = slug(name.isEmpty() ? "cancion" : name) + (extension.find() ? "." + extension.group(1).toLowerCase(Locale.ROOT) : ".mp3");
    Text.send(player, "discs.downloading", Text.unparsed("file", file));
    player.performCommand("customdiscs download " + quoted(url) + " " + quoted(file));
  }

  private static String quoted(final String text) {
    return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  private static String slug(final String name) {
    var slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
    if (slug.isEmpty()) slug = "cancion";
    return slug.length() > 40 ? slug.substring(0, 40) : slug;
  }

  /** The reach of a jukebox: a number, then a click on the jukebox. */
  private void distance(final Player player) {
    final var most = Math.max(1, this.plugin.getCDConfig().getDistanceCommandMaxDistance());
    final List<DialogInput> inputs = List.of(DialogInput.numberRange("radius", Text.render("discs.distance-label"), 1, most)
      .step(1f).initial((float) Math.min(16, most)).width(300).build());
    final List<ActionButton> buttons = List.of(Dialogs.button(Text.render("discs.distance-confirm"), null, 150,
      (p, r) -> p.performCommand("customdiscs distance " + Math.clamp(Dialogs.number(r, "radius", 16), 1, most))));
    Dialogs.show(player, Text.render("discs.distance-title"), List.of(Dialogs.text(Text.render("discs.distance-body"))), inputs,
      buttons, 1, this.back("", ""));
  }
}
