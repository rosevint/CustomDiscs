package space.subkek.customdiscs.starfay;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import space.subkek.customdiscs.CustomDiscs;

import java.util.concurrent.ThreadLocalRandom;

/**
 * The Starfay-format messages of the disc studio and the party jukebox, from the language file: MiniMessage with
 * {@code <prefix>}, {@code <error-prefix>} and {@code <emoticon>} (one of {@code starfay.emoticons} at random). Values
 * players typed only go in through {@link Placeholder#unparsed}.
 */
public final class Text {
  private static final MiniMessage MINI = MiniMessage.miniMessage();

  private Text() {
  }

  public static Component render(final String key, final TagResolver... resolvers) {
    final var language = CustomDiscs.getPlugin().getLanguage();
    final var emoticons = language.strings("starfay.emoticons");
    final var emoticon = emoticons.get(ThreadLocalRandom.current().nextInt(emoticons.size()));
    final var base = TagResolver.resolver(
      Placeholder.parsed("prefix", language.string("starfay.prefix")),
      Placeholder.parsed("error-prefix", language.string("starfay.error-prefix")),
      Placeholder.parsed("emoticon", emoticon));
    return MINI.deserialize(language.string(key), TagResolver.resolver(base, TagResolver.resolver(resolvers)));
  }

  public static void send(final CommandSender sender, final String key, final TagResolver... resolvers) {
    sender.sendMessage(render(key, resolvers));
  }

  public static TagResolver unparsed(final String key, final Object value) {
    return Placeholder.unparsed(key, String.valueOf(value));
  }

  /** m:ss, or h:mm:ss for an hour or more. */
  public static String time(final long millis) {
    final var total = Math.max(0, millis / 1000);
    final var hours = total / 3600;
    final var minutes = total % 3600 / 60;
    final var seconds = total % 60;
    return hours > 0 ? "%d:%02d:%02d".formatted(hours, minutes, seconds) : "%d:%02d".formatted(minutes, seconds);
  }

  public static String shorten(final String text, final int most) {
    return text.length() > most ? text.substring(0, most - 1) + "…" : text;
  }
}
