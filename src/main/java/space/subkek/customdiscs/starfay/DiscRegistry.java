package space.subkek.customdiscs.starfay;

import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;
import space.subkek.customdiscs.CustomDiscs;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Every disc recorded from /discs, in memory (a few per player) and in {@code discs.yml}, rewritten off the server threads
 * a moment after each change. Deleted discs stay, so a deleted disc's id stays known and its copies turn blank.
 */
public final class DiscRegistry {
  private final File file;
  private final Map<UUID, Disc> discs = new ConcurrentHashMap<>();
  private final AtomicBoolean saveQueued = new AtomicBoolean();

  public DiscRegistry(final File file) {
    this.file = file;
  }

  public void load() {
    this.discs.clear();
    if (!this.file.isFile()) return;
    final var yaml = YamlConfiguration.loadConfiguration(this.file);
    final var section = yaml.getConfigurationSection("discs");
    if (section == null) return;
    for (final var key : section.getKeys(false)) {
      final var row = section.getConfigurationSection(key);
      if (row == null) continue;
      try {
        final var disc = new Disc(UUID.fromString(key), UUID.fromString(row.getString("creator", "")), row.getString("creator-name", "?"),
          row.getString("name", "?"), row.getString("kind", Disc.REMOTE), row.getString("source", ""), row.getLong("created"),
          row.getLong("deleted"), row.getString("deleted-by"));
        this.discs.put(disc.id(), disc);
      } catch (final IllegalArgumentException e) {
        CustomDiscs.warn("discs.yml: skipped disc {} ({})", key, e.getMessage());
      }
    }
    CustomDiscs.info("Loaded {} recorded discs", this.discs.size());
  }

  /** Writes the file now, on this thread (on disable). */
  public synchronized void saveNow() {
    final var yaml = new YamlConfiguration();
    for (final var disc : this.all()) {
      final var row = yaml.createSection("discs." + disc.id());
      row.set("creator", disc.creator().toString());
      row.set("creator-name", disc.creatorName());
      row.set("name", disc.name());
      row.set("kind", disc.kind());
      row.set("source", disc.source());
      row.set("created", disc.created());
      if (disc.deleted() != 0) {
        row.set("deleted", disc.deleted());
        row.set("deleted-by", disc.deletedBy());
      }
    }
    try {
      final var temp = new File(this.file.getParentFile(), this.file.getName() + ".tmp");
      yaml.save(temp);
      Files.move(temp.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (final IOException e) {
      CustomDiscs.error("Could not save discs.yml: ", e);
    }
  }

  private void save() {
    if (!this.saveQueued.compareAndSet(false, true)) return;
    CustomDiscs.getPlugin().getFoliaLib().getScheduler().runLaterAsync(task -> {
      this.saveQueued.set(false);
      this.saveNow();
    }, 20);
  }

  public @Nullable Disc get(@Nullable final UUID id) {
    return id == null ? null : this.discs.get(id);
  }

  /** The discs a player recorded that were not deleted. */
  public int active(final UUID creator) {
    var count = 0;
    for (final var disc : this.discs.values()) if (disc.active() && disc.creator().equals(creator)) count++;
    return count;
  }

  /** Every disc, newest first. */
  public List<Disc> all() {
    return this.discs.values().stream().sorted(Comparator.comparingLong(Disc::created).reversed().thenComparing(Disc::name)).toList();
  }

  public void add(final Disc disc) {
    this.discs.put(disc.id(), disc);
    this.save();
  }

  /** A disc recorded again with another song or name, by its own creator. */
  public void rerecord(final Disc disc, final String name, final String kind, final String source) {
    this.discs.put(disc.id(), disc.recorded(name, kind, source));
    this.save();
  }

  /** Marks a disc deleted; null when it is unknown or was already deleted (only one of two at once wins). */
  public @Nullable Disc delete(final UUID id, final String by) {
    final var now = System.currentTimeMillis();
    final var done = new AtomicReference<Disc>();
    this.discs.computeIfPresent(id, (key, disc) -> {
      if (!disc.active()) return disc;
      final var deleted = disc.deleted(now, by);
      done.set(deleted);
      return deleted;
    });
    if (done.get() != null) this.save();
    return done.get();
  }
}
