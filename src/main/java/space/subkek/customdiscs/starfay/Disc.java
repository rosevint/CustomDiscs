package space.subkek.customdiscs.starfay;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * A disc recorded from /discs: who recorded it, its name and its song ({@code kind} {@value #REMOTE} with a YouTube link,
 * or {@value #LOCAL} with a file of musicdata). {@code deleted} is when it was deleted, 0 while it plays.
 */
public record Disc(UUID id, UUID creator, String creatorName, String name, String kind, String source, long created, long deleted,
                   @Nullable String deletedBy) {
  public static final String REMOTE = "remote";
  public static final String LOCAL = "local";

  public Disc {
    creatorName = cut(creatorName, 16);
    name = cut(name, 64);
    source = cut(source, 512);
    deletedBy = deletedBy == null ? null : cut(deletedBy, 16);
  }

  public boolean active() {
    return this.deleted == 0;
  }

  Disc recorded(final String name, final String kind, final String source) {
    return new Disc(this.id, this.creator, this.creatorName, name, kind, source, this.created, this.deleted, this.deletedBy);
  }

  Disc deleted(final long when, final String by) {
    return new Disc(this.id, this.creator, this.creatorName, this.name, this.kind, this.source, this.created, when, by);
  }

  private static String cut(final String text, final int most) {
    return text.length() > most ? text.substring(0, most) : text;
  }
}
