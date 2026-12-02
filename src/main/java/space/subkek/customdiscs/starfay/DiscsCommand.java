package space.subkek.customdiscs.starfay;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import space.subkek.customdiscs.CustomDiscs;

import java.util.function.Predicate;

/**
 * /discs: the disc studio, or in the party world the party jukebox; {@code mine}, {@code admin [search]}, and the party
 * jukebox's staff commands ({@code party setjukebox|add|skip|clear|status}, the console too).
 */
public final class DiscsCommand {
  private DiscsCommand() {
  }

  private static Predicate<CommandSourceStack> needs(final String node) {
    return source -> source.getSender().isOp() || source.getSender().hasPermission(node);
  }

  public static void register(final Commands commands) {
    final var plugin = CustomDiscs.getPlugin();
    final var party = Commands.literal("party").requires(needs(DiscStudio.ADMIN))
      .then(Commands.literal("setjukebox")
        .executes(c -> {
          plugin.getPartyJukebox().setJukebox(c.getSource().getSender(), null);
          return Command.SINGLE_SUCCESS;
        })
        .then(Commands.argument("world", io.papermc.paper.command.brigadier.argument.ArgumentTypes.world())
          .then(Commands.argument("x", IntegerArgumentType.integer())
            .then(Commands.argument("y", IntegerArgumentType.integer())
              .then(Commands.argument("z", IntegerArgumentType.integer())
                .executes(DiscsCommand::setJukeboxAt))))))
      .then(Commands.literal("add").then(Commands.argument("url", StringArgumentType.greedyString())
        .executes(c -> {
          plugin.getPartyJukebox().add(c.getSource().getSender(), StringArgumentType.getString(c, "url"));
          return Command.SINGLE_SUCCESS;
        })))
      .then(Commands.literal("skip").executes(c -> {
        plugin.getPartyJukebox().skipCommand(c.getSource().getSender());
        return Command.SINGLE_SUCCESS;
      }))
      .then(Commands.literal("clear").executes(c -> {
        plugin.getPartyJukebox().clearCommand(c.getSource().getSender());
        return Command.SINGLE_SUCCESS;
      }))
      .then(Commands.literal("status").executes(c -> {
        plugin.getPartyJukebox().status(c.getSource().getSender());
        return Command.SINGLE_SUCCESS;
      }));

    final var node = Commands.literal("discs").requires(needs(DiscStudio.USE))
      .executes(c -> onPlayer(c.getSource().getSender(), player -> {
        if (plugin.getPartyJukebox().inParty(player)) plugin.getPartyJukebox().open(player, "");
        else plugin.getDiscStudio().open(player);
      }))
      .then(Commands.literal("mine").executes(c -> onPlayer(c.getSource().getSender(), player -> {
        plugin.getDiscStudio().sweep(player);
        plugin.getDiscStudio().manager().mine(player);
      })))
      .then(Commands.literal("admin").requires(needs(DiscStudio.ADMIN))
        .executes(c -> onPlayer(c.getSource().getSender(), player -> plugin.getDiscStudio().manager().admin(player, DiscManager.View.FIRST)))
        .then(Commands.argument("search", StringArgumentType.greedyString())
          .executes(c -> {
            final var search = StringArgumentType.getString(c, "search").strip();
            return onPlayer(c.getSource().getSender(), player -> plugin.getDiscStudio().manager().admin(player, new DiscManager.View(search, false, 0)));
          })))
      .then(party);
    commands.register(node.build(), "Record music discs, or ask for songs at the party jukebox");
  }

  private static int setJukeboxAt(final CommandContext<CommandSourceStack> c) {
    final var sender = c.getSource().getSender();
    final var world = c.getArgument("world", org.bukkit.World.class);
    final var at = new Location(world, IntegerArgumentType.getInteger(c, "x"), IntegerArgumentType.getInteger(c, "y"), IntegerArgumentType.getInteger(c, "z"));
    CustomDiscs.getPlugin().getFoliaLib().getScheduler().runAtLocation(at, task -> CustomDiscs.getPlugin().getPartyJukebox().setJukebox(sender, at));
    return Command.SINGLE_SUCCESS;
  }

  private static int onPlayer(final CommandSender sender, final java.util.function.Consumer<Player> action) {
    if (!(sender instanceof final Player player)) {
      Text.send(sender, "discs.players-only");
      return 0;
    }
    player.getScheduler().run(CustomDiscs.getPlugin(), task -> action.accept(player), null);
    return Command.SINGLE_SUCCESS;
  }
}
