package space.subkek.customdiscs.util;

import lombok.Getter;
import org.bukkit.command.CommandSender;
import space.subkek.customdiscs.CustomDiscs;
import space.subkek.customdiscs.file.CDConfig;

import java.util.function.Function;

/** The remote sources a disc may play. Only YouTube. */
@Getter
public enum RemoteServices {
  YOUTUBE("youtube", CDConfig::getRemoteCustomModelDataYoutube);

  private final String id;
  private final Function<CDConfig, Integer> modelDataProvider;

  RemoteServices(final String id, final Function<CDConfig, Integer> modelDataProvider) {
    this.id = id;
    this.modelDataProvider = modelDataProvider;
  }

  public static RemoteServices fromUrl(final String url) {
    return YoutubeLinks.videoId(url) != null ? YOUTUBE : null;
  }

  public int getCustomModelData() {
    return this.modelDataProvider.apply(CustomDiscs.getPlugin().getCDConfig());
  }

  public boolean hasPermission(final CommandSender sender) {
    return sender.hasPermission("customdiscs.create.remote.%s".formatted(this.id));
  }
}
