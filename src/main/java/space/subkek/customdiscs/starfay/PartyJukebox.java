package space.subkek.customdiscs.starfay;

import com.sedmelluq.discord.lavaplayer.tools.Units;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.jetbrains.annotations.Nullable;
import space.subkek.customdiscs.CustomDiscs;
import space.subkek.customdiscs.LavaPlayerManagerImpl;
import space.subkek.customdiscs.LavaPlayerManagerImpl.EndReason;
import space.subkek.customdiscs.util.YoutubeLinks;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The public jukebox of the party world, like a Roblox party room: players ask for YouTube songs from /discs, which wait
 * in one queue and play in turn on one jukebox, heard {@code party.distance} blocks around it. While the queue is empty the
 * idle song plays on loop, and only while someone is in the world. Everyone in the world sees a boss bar with the song,
 * who asked for it and its time; a song is skipped by its requester, by staff ({@value DiscStudio#ADMIN}), or by votes of
 * {@code party.vote-skip-percent} of the players in the world.
 *
 * <p>Folia: the queue is guarded by this object's lock; playback starts on the jukebox's region, dialogs on each player's
 * thread, and the boss bar is updated from an async timer that never touches the world.
 */
public final class PartyJukebox implements Listener {
  private static final int URL = 512;
  private static final int SHOWN = 10;
  private static final long IDLE_RETRY_MS = 30_000;

  /** A song in the queue, or playing; {@code requester} null for the idle song. */
  private record Entry(String url, String title, long length, @Nullable UUID requester, String requesterName) {
  }

  private final CustomDiscs plugin;
  private final Deque<Entry> queue = new ArrayDeque<>();
  private final Set<UUID> votes = new HashSet<>();
  private final Set<UUID> viewers = new HashSet<>();
  private final Set<UUID> pending = new HashSet<>();
  private final BossBar bar = BossBar.bossBar(Component.empty(), 0f, BossBar.Color.PINK, BossBar.Overlay.PROGRESS);
  private @Nullable Entry current;
  private long startedAt;
  private long idleFailedAt;
  private boolean starting;

  public PartyJukebox(final CustomDiscs plugin) {
    this.plugin = plugin;
  }

  public void enable() {
    this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
    this.plugin.getFoliaLib().getScheduler().runTimerAsync(this::tick, 20, 20);
  }

  public void disable() {
    final var block = this.jukebox();
    synchronized (this) {
      this.queue.clear();
      this.current = null;
    }
    if (block != null) LavaPlayerManagerImpl.getInstance().stopPlaying(block);
    for (final var id : Set.copyOf(this.viewers)) {
      final var player = this.plugin.getServer().getPlayer(id);
      if (player != null) player.hideBossBar(this.bar);
    }
  }

  private boolean enabled() {
    return this.plugin.getCDConfig().isPartyEnabled();
  }

  /** Whether a player is in the party world, where /discs opens this jukebox. */
  public boolean inParty(final Player player) {
    return this.enabled() && this.isPartyWorld(player.getWorld());
  }

  /** The party world, by its name or its key (Worlds' "worlds:party" is the world worlds_party). */
  private boolean isPartyWorld(final org.bukkit.World world) {
    final var wanted = this.plugin.getCDConfig().getPartyWorld();
    return world.getName().equalsIgnoreCase(wanted) || world.getKey().asString().equalsIgnoreCase(wanted);
  }

  /** The jukebox block, or null when none is set or its world is not loaded. */
  public @Nullable Block jukebox() {
    final var raw = this.plugin.getCDConfig().getPartyJukebox();
    if (raw == null || raw.isBlank()) return null;
    final var parts = raw.split(",");
    if (parts.length != 4) return null;
    final var world = this.plugin.getServer().getWorld(parts[0].strip());
    if (world == null) return null;
    try {
      return world.getBlockAt(Integer.parseInt(parts[1].strip()), Integer.parseInt(parts[2].strip()), Integer.parseInt(parts[3].strip()));
    } catch (final NumberFormatException e) {
      return null;
    }
  }

  public boolean isJukebox(final Block block) {
    final var jukebox = this.jukebox();
    return jukebox != null && jukebox.equals(block);
  }

  // --- Events ---

  /** A click on the jukebox opens its queue; nothing else happens to it (no discs go in). */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onClick(final PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null || !this.isJukebox(event.getClickedBlock())) return;
    event.setCancelled(true);
    if (event.getHand() == org.bukkit.inventory.EquipmentSlot.HAND) this.open(event.getPlayer(), "");
  }

  /** No hopper feeds a disc into it. */
  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onHopper(final org.bukkit.event.inventory.InventoryMoveItemEvent event) {
    if (event.getDestination().getHolder() instanceof final org.bukkit.block.Jukebox jukebox && this.isJukebox(jukebox.getBlock())) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onBreak(final BlockBreakEvent event) {
    if (!this.isJukebox(event.getBlock())) return;
    if (!DiscStudio.granted(event.getPlayer(), DiscStudio.ADMIN)) {
      event.setCancelled(true);
      return;
    }
    this.stopCurrent();
    this.plugin.getCDConfig().setPartyJukebox("");
    Text.send(event.getPlayer(), "party.jukebox-removed");
  }

  // --- The queue ---

  /** Every second: who sees the boss bar, its text and time, and whether the jukebox should start or stop. */
  private void tick() {
    if (!this.enabled()) return;
    final Set<UUID> now = new HashSet<>();
    for (final var player : this.plugin.getServer().getOnlinePlayers()) {
      if (this.isPartyWorld(player.getWorld())) now.add(player.getUniqueId());
    }
    for (final var id : now) {
      if (this.viewers.add(id)) this.withPlayer(id, player -> player.showBossBar(this.bar));
    }
    for (final var id : Set.copyOf(this.viewers)) {
      if (!now.contains(id)) {
        this.viewers.remove(id);
        this.withPlayer(id, player -> player.hideBossBar(this.bar));
      }
    }

    final boolean idle;
    final boolean nothing;
    Entry passed = null;
    synchronized (this) {
      this.votes.retainAll(now);
      // People leaving lowers the votes needed: the ones already cast may be enough now.
      if (this.current != null && !this.votes.isEmpty() && this.votes.size() >= this.needed()) {
        passed = this.current;
        this.votes.clear();
      }
      idle = this.current != null && this.current.requester() == null;
      nothing = this.current == null && !this.starting;
    }
    if (passed != null) {
      this.announce("party.skipped", passed);
      this.skip();
    } else if (now.isEmpty() && idle) {
      this.stopCurrent();
    } else if (!now.isEmpty() && nothing) {
      this.advance();
    }
    this.drawBar();
  }

  private void withPlayer(final UUID id, final java.util.function.Consumer<Player> action) {
    final var player = this.plugin.getServer().getPlayer(id);
    if (player != null) player.getScheduler().run(this.plugin, task -> action.accept(player), null);
  }

  private synchronized void drawBar() {
    final var playing = this.current;
    if (playing == null) {
      this.bar.name(Text.render("party.bar-silent"));
      this.bar.progress(0f);
      return;
    }
    final var elapsed = System.currentTimeMillis() - this.startedAt;
    final var known = playing.length() > 0 && playing.length() != Units.DURATION_MS_UNKNOWN;
    final var time = TagResolver.resolver(Text.unparsed("time", Text.time(elapsed)), Text.unparsed("length", known ? Text.time(playing.length()) : "--:--"),
      Text.unparsed("title", Text.shorten(playing.title(), 40)), Text.unparsed("player", playing.requesterName()),
      Text.unparsed("queue", this.queue.size()));
    this.bar.name(Text.render(playing.requester() == null ? "party.bar-idle" : "party.bar", time));
    this.bar.progress(known ? (float) Math.clamp(elapsed / (double) playing.length(), 0d, 1d) : 0f);
  }

  /** Plays the next song: the first of the queue, else the idle song (not again right after it failed). */
  private void advance() {
    final var block = this.jukebox();
    if (block == null) return;
    final Entry next;
    synchronized (this) {
      if (this.current != null || this.starting) return;
      if (!this.queue.isEmpty()) {
        next = this.queue.poll();
      } else {
        final var idle = YoutubeLinks.normalize(this.plugin.getCDConfig().getPartyIdleSong());
        if (idle == null || this.viewers.isEmpty() || System.currentTimeMillis() - this.idleFailedAt < IDLE_RETRY_MS) return;
        next = new Entry(idle, "…", 0, null, "");
      }
      this.starting = true;
      this.current = next;
      this.startedAt = System.currentTimeMillis();
      this.votes.clear();
    }
    this.plugin.getCDData().setJukeboxDistance(block, this.plugin.getCDConfig().getPartyDistance());
    this.plugin.getFoliaLib().getScheduler().runAtLocation(block.getLocation(), task -> {
      final var started = LavaPlayerManagerImpl.getInstance().playDisc(block, next.url(), null,
        Component.text(next.title()), BlockFace.SOUTH, new Listener(next));
      synchronized (this) {
        this.starting = false;
        if (!started && this.current == next) {
          // The block still played something: the song waits at the front for the next try.
          this.current = null;
          if (next.requester() != null) this.queue.addFirst(next);
        }
      }
    });
    if (next.requester() != null) this.announce("party.now-playing", next);
  }

  private final class Listener implements LavaPlayerManagerImpl.PlaybackListener {
    private final Entry entry;

    private Listener(final Entry entry) {
      this.entry = entry;
    }

    @Override
    public void started(final AudioTrack track) {
      synchronized (PartyJukebox.this) {
        if (PartyJukebox.this.current != this.entry) return;
        PartyJukebox.this.current = new Entry(this.entry.url(), track.getInfo().title, track.getDuration(), this.entry.requester(),
          this.entry.requesterName());
        PartyJukebox.this.startedAt = System.currentTimeMillis();
      }
    }

    @Override
    public void ended(final EndReason reason) {
      synchronized (PartyJukebox.this) {
        final var playing = PartyJukebox.this.current;
        // A stop asked for here (skip, nobody left) already moved on.
        if (playing == null || !playing.url().equals(this.entry.url()) || reason == EndReason.STOPPED) return;
        // An idle song that broke, or died at once, waits before it is tried again.
        if (playing.requester() == null && (reason == EndReason.FAILED || System.currentTimeMillis() - PartyJukebox.this.startedAt < 10_000)) {
          PartyJukebox.this.idleFailedAt = System.currentTimeMillis();
        }
        PartyJukebox.this.current = null;
      }
      if (reason == EndReason.FAILED && this.entry.requester() != null) PartyJukebox.this.announce("party.failed", this.entry);
      PartyJukebox.this.advance();
    }
  }

  /** Stops what plays without starting anything. */
  private void stopCurrent() {
    this.stop(false);
  }

  /** Stops what plays and starts the next song. */
  private void skip() {
    this.stop(true);
  }

  /**
   * Off the server threads (stopping waits for the player thread); nothing else starts meanwhile, so the next song is
   * not taken from the queue while the block still plays.
   */
  private void stop(final boolean next) {
    final var block = this.jukebox();
    synchronized (this) {
      this.current = null;
      this.starting = true;
    }
    this.plugin.getFoliaLib().getScheduler().runAsync(task -> {
      try {
        if (block != null) LavaPlayerManagerImpl.getInstance().stopPlaying(block);
      } finally {
        synchronized (this) {
          this.starting = false;
        }
      }
      if (next) this.advance();
    });
  }

  private void announce(final String key, final Entry entry) {
    final var resolvers = TagResolver.resolver(Text.unparsed("title", Text.shorten(entry.title(), 60)), Text.unparsed("player", entry.requesterName()));
    for (final var id : Set.copyOf(this.viewers)) this.withPlayer(id, player -> Text.send(player, key, resolvers));
  }

  private synchronized int waiting(final UUID player) {
    var count = 0;
    for (final var entry : this.queue) if (player.equals(entry.requester())) count++;
    return count;
  }

  /** A song asked for from the dialog: checked (YouTube, length, the player's share), then queued. */
  private void request(final Player player, final String typed) {
    if (typed.isEmpty()) {
      Text.send(player, "party.need-url");
      this.open(player, typed);
      return;
    }
    final var url = YoutubeLinks.normalize(typed);
    if (url == null) {
      Text.send(player, "party.bad-url");
      this.open(player, typed);
      return;
    }
    if (this.jukebox() == null) {
      Text.send(player, "party.no-jukebox");
      return;
    }
    final var config = this.plugin.getCDConfig();
    synchronized (this) {
      if (this.pending.contains(player.getUniqueId())) {
        Text.send(player, "party.wait");
        return;
      }
      if (!DiscStudio.granted(player, DiscStudio.ADMIN) && this.waiting(player.getUniqueId()) >= config.getPartyMaxPerPlayer()) {
        Text.send(player, "party.your-limit", Text.unparsed("amount", config.getPartyMaxPerPlayer()));
        return;
      }
      if (this.queue.size() >= config.getPartyMaxQueue()) {
        Text.send(player, "party.queue-full");
        return;
      }
      this.pending.add(player.getUniqueId());
    }
    Text.send(player, "party.checking");
    final var id = player.getUniqueId();
    final var name = player.getName();
    LavaPlayerManagerImpl.getInstance().resolve(url).whenComplete((track, error) -> {
      synchronized (this) {
        this.pending.remove(id);
      }
      final String problem;
      if (error != null || track == null) {
        problem = "party.not-found";
      } else if (track.getInfo().isStream || track.getDuration() <= 0 || track.getDuration() == Units.DURATION_MS_UNKNOWN) {
        problem = "party.live";
      } else if (track.getDuration() > config.getPartyMaxLengthSeconds() * 1000L) {
        problem = "party.too-long";
      } else {
        problem = null;
      }
      if (problem != null) {
        this.withPlayer(id, p -> Text.send(p, problem, Text.unparsed("length", Text.time(config.getPartyMaxLengthSeconds() * 1000L))));
        return;
      }
      final var entry = new Entry(url, track.getInfo().title, track.getDuration(), id, name);
      final int position;
      final boolean idle;
      synchronized (this) {
        this.queue.add(entry);
        position = this.queue.size();
        idle = this.current != null && this.current.requester() == null;
      }
      this.withPlayer(id, p -> Text.send(p, "party.queued", Text.unparsed("title", Text.shorten(entry.title(), 60)), Text.unparsed("position", position)));
      if (idle) this.skip();
      else this.advance();
    });
  }

  /** The player's songs out of the queue. */
  private void withdraw(final Player player) {
    final boolean removed;
    synchronized (this) {
      removed = this.queue.removeIf(entry -> player.getUniqueId().equals(entry.requester()));
    }
    Text.send(player, removed ? "party.withdrawn" : "party.none-waiting");
  }

  /** A vote to skip the song; the requester and staff skip it at once. */
  private void vote(final Player player) {
    final Entry playing;
    final int votes;
    final int needed;
    synchronized (this) {
      playing = this.current;
      if (playing == null) {
        Text.send(player, "party.nothing");
        return;
      }
      if (player.getUniqueId().equals(playing.requester()) || DiscStudio.granted(player, DiscStudio.ADMIN)) {
        votes = needed = 0;
      } else {
        if (!this.votes.add(player.getUniqueId())) {
          Text.send(player, "party.voted-already");
          return;
        }
        votes = this.votes.size();
        needed = this.needed();
      }
    }
    if (votes >= needed) {
      this.announce("party.skipped", playing);
      this.skip();
    } else {
      final var resolvers = TagResolver.resolver(Text.unparsed("player", player.getName()), Text.unparsed("votes", votes), Text.unparsed("needed", needed));
      for (final var id : Set.copyOf(this.viewers)) this.withPlayer(id, p -> Text.send(p, "party.vote", resolvers));
    }
  }

  private int needed() {
    return Math.max(1, (int) Math.ceil(this.viewers.size() * this.plugin.getCDConfig().getPartyVoteSkipPercent() / 100d));
  }

  // --- The dialog ---

  /** /discs in the party world: on the player's thread. */
  public void open(final Player player, final String url) {
    final List<DialogBody> body = new ArrayList<>();
    final List<Entry> waiting;
    final Entry playing;
    final long elapsed;
    final int votes;
    synchronized (this) {
      waiting = List.copyOf(this.queue);
      playing = this.current;
      elapsed = System.currentTimeMillis() - this.startedAt;
      votes = this.votes.size();
    }
    if (this.jukebox() == null) body.add(Dialogs.text(Text.render("party.no-jukebox-body")));
    if (playing == null) {
      body.add(Dialogs.text(Text.render("party.body-silent")));
    } else {
      final var resolvers = TagResolver.resolver(Text.unparsed("title", Text.shorten(playing.title(), 60)), Text.unparsed("player", playing.requesterName()),
        Text.unparsed("time", Text.time(elapsed)), Text.unparsed("length", playing.length() > 0 ? Text.time(playing.length()) : "--:--"));
      body.add(Dialogs.text(Text.render(playing.requester() == null ? "party.body-idle" : "party.body-playing", resolvers)));
    }
    if (waiting.isEmpty()) {
      body.add(Dialogs.text(Text.render("party.queue-empty")));
    } else {
      body.add(Dialogs.text(Text.render("party.queue-title", Text.unparsed("amount", waiting.size()))));
      for (var i = 0; i < Math.min(SHOWN, waiting.size()); i++) {
        final var entry = waiting.get(i);
        body.add(Dialogs.text(Text.render(player.getUniqueId().equals(entry.requester()) ? "party.queue-line-own" : "party.queue-line",
          Text.unparsed("position", i + 1), Text.unparsed("title", Text.shorten(entry.title(), 40)), Text.unparsed("player", entry.requesterName()),
          Text.unparsed("length", Text.time(entry.length())))));
      }
      if (waiting.size() > SHOWN) body.add(Dialogs.text(Text.render("party.queue-more", Text.unparsed("amount", waiting.size() - SHOWN))));
    }
    body.add(Dialogs.text(Text.render("party.rules", Text.unparsed("length", Text.time(this.plugin.getCDConfig().getPartyMaxLengthSeconds() * 1000L)),
      Text.unparsed("amount", this.plugin.getCDConfig().getPartyMaxPerPlayer()))));

    final List<DialogInput> inputs = List.of(DialogInput.text("url", Text.render("party.url-label")).width(300).initial(url).maxLength(URL).build());
    final List<ActionButton> buttons = new ArrayList<>();
    buttons.add(Dialogs.button("party.request", (p, r) -> this.request(p, Dialogs.typed(r, "url", URL))));
    if (playing != null) {
      final var own = player.getUniqueId().equals(playing.requester());
      buttons.add(Dialogs.button(Text.render(own ? "party.skip-own" : "party.vote-skip", Text.unparsed("votes", votes), Text.unparsed("needed", this.needed())),
        Text.render("party.vote-skip-tip"), 150, (p, r) -> this.vote(p)));
    }
    if (waiting.stream().anyMatch(entry -> player.getUniqueId().equals(entry.requester()))) {
      buttons.add(Dialogs.button("party.withdraw", (p, r) -> this.withdraw(p)));
    }
    buttons.add(Dialogs.button("party.refresh", (p, r) -> this.open(p, Dialogs.typed(r, "url", URL))));
    if (DiscStudio.granted(player, DiscStudio.ADMIN)) {
      if (playing != null) buttons.add(Dialogs.button("party.skip", (p, r) -> {
        this.skip();
        Text.send(p, "party.skipped-staff");
      }));
      if (!waiting.isEmpty()) buttons.add(Dialogs.button("party.clear", (p, r) -> {
        synchronized (this) {
          this.queue.clear();
        }
        Text.send(p, "party.cleared");
      }));
    }
    Dialogs.show(player, Text.render("party.title"), body, inputs, buttons, 2,
      Dialogs.button(Text.render("discs.close"), null, 150, (p, r) -> {
      }));
  }

  // --- Staff commands ---

  /** /discs party setjukebox: the jukebox the player looks at, or the given block from the console. */
  public void setJukebox(final CommandSender sender, @Nullable final Location at) {
    final Block block;
    if (at != null) {
      block = at.getBlock();
    } else if (sender instanceof final Player player) {
      block = player.getTargetBlockExact(6);
    } else {
      Text.send(sender, "party.console-needs-position");
      return;
    }
    if (block == null || block.getType() != Material.JUKEBOX) {
      Text.send(sender, "party.not-jukebox");
      return;
    }
    this.stopCurrent();
    this.plugin.getCDConfig().setPartyJukebox("%s,%d,%d,%d".formatted(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
    this.plugin.getCDData().setJukeboxDistance(block, this.plugin.getCDConfig().getPartyDistance());
    Text.send(sender, "party.jukebox-set", Text.unparsed("world", block.getWorld().getName()),
      Text.unparsed("position", block.getX() + " " + block.getY() + " " + block.getZ()));
  }

  /** /discs party add: a song queued by staff or the console, with no checks but YouTube. */
  public void add(final CommandSender sender, final String typed) {
    final var url = YoutubeLinks.normalize(typed);
    if (url == null) {
      Text.send(sender, "party.bad-url");
      return;
    }
    LavaPlayerManagerImpl.getInstance().resolve(url).whenComplete((track, error) -> {
      if (error != null || track == null) {
        Text.send(sender, "party.not-found");
        return;
      }
      final var by = sender instanceof final Player player ? player : null;
      final boolean idle;
      synchronized (this) {
        this.queue.add(new Entry(url, track.getInfo().title, track.getDuration(), by == null ? new UUID(0, 0) : by.getUniqueId(), sender.getName()));
        idle = this.current != null && this.current.requester() == null;
      }
      Text.send(sender, "party.queued", Text.unparsed("title", track.getInfo().title), Text.unparsed("position", this.queue.size()));
      if (idle) this.skip();
      else this.advance();
    });
  }

  public void skipCommand(final CommandSender sender) {
    this.skip();
    Text.send(sender, "party.skipped-staff");
  }

  public void clearCommand(final CommandSender sender) {
    synchronized (this) {
      this.queue.clear();
    }
    Text.send(sender, "party.cleared");
  }

  /** For the console: what plays and what waits. */
  public synchronized void status(final CommandSender sender) {
    final var playing = this.current;
    Text.send(sender, "party.status", Text.unparsed("title", playing == null ? "-" : playing.title()),
      Text.unparsed("player", playing == null ? "-" : playing.requester() == null ? "idle" : playing.requesterName()),
      Text.unparsed("time", Text.time(System.currentTimeMillis() - this.startedAt)), Text.unparsed("queue", this.queue.size()),
      Text.unparsed("listeners", this.viewers.size()));
  }
}
