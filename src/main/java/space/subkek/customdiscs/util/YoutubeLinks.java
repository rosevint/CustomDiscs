package space.subkek.customdiscs.util;

import org.jetbrains.annotations.Nullable;

import java.util.regex.Pattern;

/**
 * YouTube links in every form players paste (watch, youtu.be, shorts, live, embed, music and mobile hosts), reduced to the
 * video alone: playlist, radio and time parameters are dropped, so a link copied from a mix still plays that one song.
 */
public final class YoutubeLinks {
  private static final Pattern WATCH = Pattern.compile(
    "^https?://(?:www\\.|m\\.|music\\.)?youtube\\.com/watch\\?(?:[^#]*&)?v=([A-Za-z0-9_-]{11})(?:[&#].*)?$");
  private static final Pattern PATH = Pattern.compile(
    "^https?://(?:www\\.|m\\.|music\\.)?youtube\\.com/(?:shorts|live|embed)/([A-Za-z0-9_-]{11})(?:[?&#/].*)?$");
  private static final Pattern SHORT = Pattern.compile("^https?://youtu\\.be/([A-Za-z0-9_-]{11})(?:[?&#/].*)?$");

  private YoutubeLinks() {
  }

  /** The video id of a YouTube link, or null when it is not one. */
  public static @Nullable String videoId(@Nullable final String url) {
    if (url == null) return null;
    final var link = url.strip();
    for (final var pattern : new Pattern[]{WATCH, PATH, SHORT}) {
      final var matcher = pattern.matcher(link);
      if (matcher.matches()) return matcher.group(1);
    }
    return null;
  }

  /** The plain watch link of a YouTube link, or null when it is not one. */
  public static @Nullable String normalize(@Nullable final String url) {
    final var id = videoId(url);
    return id == null ? null : "https://www.youtube.com/watch?v=" + id;
  }
}
