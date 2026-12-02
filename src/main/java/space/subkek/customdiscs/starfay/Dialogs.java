package space.subkek.customdiscs.starfay;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import space.subkek.customdiscs.CustomDiscs;

import java.time.Duration;
import java.util.List;
import java.util.function.BiConsumer;

/** Paper dialogs: buttons whose click runs once on the clicking player's thread. */
@SuppressWarnings("UnstableApiUsage")
public final class Dialogs {
  private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(15)).build();

  private Dialogs() {
  }

  public static ActionButton button(final Component label, @Nullable final Component tooltip, final int width,
                                    final BiConsumer<Player, DialogResponseView> click) {
    final var builder = ActionButton.builder(label).width(width).action(DialogAction.customClick((response, audience) -> {
      if (audience instanceof final Player player) {
        player.getScheduler().run(CustomDiscs.getPlugin(), task -> click.accept(player, response), null);
      }
    }, ONCE));
    if (tooltip != null) builder.tooltip(tooltip);
    return builder.build();
  }

  /** A button with its label and tooltip from the language file ({@code key} and {@code key-tip}). */
  public static ActionButton button(final String key, final BiConsumer<Player, DialogResponseView> click) {
    return button(Text.render(key), Text.render(key + "-tip"), 150, click);
  }

  public static void show(final Player player, final Component title, final List<DialogBody> body, final List<DialogInput> inputs,
                          final List<ActionButton> buttons, final int columns, final ActionButton exit) {
    final DialogType type = buttons.isEmpty()
      ? DialogType.notice(exit)
      : DialogType.multiAction(buttons).exitAction(exit).columns(columns).build();
    final var dialog = Dialog.create(factory -> factory.empty()
      .base(DialogBase.builder(title).canCloseWithEscape(true).body(body).inputs(inputs).build())
      .type(type));
    player.showDialog(dialog);
  }

  public static DialogBody text(final Component text) {
    return DialogBody.plainMessage(text, 300);
  }

  public static String typed(final DialogResponseView response, final String key, final int max) {
    final var raw = response.getText(key);
    if (raw == null) return "";
    final var clean = raw.replaceAll("\\p{Cntrl}", "").strip();
    return clean.length() > max ? clean.substring(0, max) : clean;
  }

  public static int number(final DialogResponseView response, final String key, final int fallback) {
    final var value = response.getFloat(key);
    return value == null ? fallback : Math.round(value);
  }

  public static String count(final int used, final int limit) {
    return used + "/" + (limit < 0 ? "∞" : Integer.toString(limit));
  }

  public static String left(final int used, final int limit) {
    return limit < 0 ? "∞" : Integer.toString(Math.max(0, limit - used));
  }
}
