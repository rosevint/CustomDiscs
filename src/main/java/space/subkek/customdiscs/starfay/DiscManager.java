package space.subkek.customdiscs.starfay;

import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The dialogs that manage the discs of {@link DiscStudio}: "Mis discos", a player's own discs, and {@code /discs admin}, every disc
 * with who recorded it, its song and when, searched by player, name or link, a page at a time. Each disc opens to its details
 * and can be deleted, by its creator or with {@value DiscStudio#ADMIN}; the admin also reads the disc in hand, from before the
 * registry too.
 *
 * <p>Folia: everything runs on the viewer's thread; the registry is in memory.
 */
@SuppressWarnings("UnstableApiUsage")
final class DiscManager {
    private static final int PAGE = 40;
    private static final int SEARCH = 48;
    private static final int LABEL = 22;

    /** What the admin list shows: a search (player, name or link), whether deleted discs too, and which page. */
    record View(String search, boolean deleted, int page) {
        static final View FIRST = new View("", false, 0);
    }

    private final DiscStudio discs;

    DiscManager(DiscStudio discs) {
        this.discs = discs;
    }

    private static boolean admin(Player player) {
        return DiscStudio.granted(player, DiscStudio.ADMIN);
    }

    private ActionButton back(Consumer<Player> back) {
        return Dialogs.button(Text.render("discs.back"), null, 150, (p, r) -> back.accept(p));
    }

    // --- Mis discos ---

    void mine(Player player) {
        List<Disc> own = discs.registry().all().stream().filter(disc -> disc.active() && disc.creator().equals(player.getUniqueId())).toList();
        List<DialogBody> body = new ArrayList<>();
        body.add(Dialogs.text(Text.render(own.isEmpty() ? "discs.mine-none" : "discs.mine-body")));
        body.add(Dialogs.text(Text.render("discs.slots", discs.count(player))));
        int older = discs.older(player);
        if (older > 0) body.add(Dialogs.text(Text.render("discs.mine-older", Placeholder.unparsed("amount", Integer.toString(older)))));
        List<ActionButton> buttons = new ArrayList<>();
        for (Disc disc : own.stream().limit(PAGE * 2L).toList()) buttons.add(entry(disc, false, p -> details(p, disc, this::mine)));
        Dialogs.show(player, Text.render("discs.mine-title"), body, List.of(), buttons, 2, back(p -> discs.open(p, "", "")));
    }

    // --- /discs admin ---

    void admin(Player player, View view) {
        if (!admin(player)) {
            Text.send(player, "discs.no-access");
            return;
        }
        List<Disc> all = discs.registry().all();
        long active = all.stream().filter(Disc::active).count();
        long players = all.stream().filter(Disc::active).map(Disc::creator).distinct().count();
        String search = view.search().toLowerCase(Locale.ROOT);
        List<Disc> found = all.stream()
            .filter(disc -> view.deleted() || disc.active())
            .filter(disc -> search.isEmpty() || disc.creatorName().toLowerCase(Locale.ROOT).contains(search)
                || disc.name().toLowerCase(Locale.ROOT).contains(search) || disc.source().toLowerCase(Locale.ROOT).contains(search))
            .toList();
        int pages = Math.max(1, (found.size() + PAGE - 1) / PAGE);
        int page = Math.clamp(view.page(), 0, pages - 1);
        View shown = new View(view.search(), view.deleted(), page);

        List<DialogBody> body = new ArrayList<>();
        body.add(Dialogs.text(Text.render("discs.admin-body", Placeholder.unparsed("active", Long.toString(active)),
            Placeholder.unparsed("deleted", Long.toString(all.size() - active)), Placeholder.unparsed("players", Long.toString(players)))));
        body.add(Dialogs.text(found.isEmpty()
            ? Text.render("discs.admin-none")
            : Text.render("discs.admin-page", Placeholder.unparsed("page", Integer.toString(page + 1)), Placeholder.unparsed("pages", Integer.toString(pages)),
                Placeholder.unparsed("found", Integer.toString(found.size())))));
        List<DialogInput> inputs = List.of(
            DialogInput.text("search", Text.render("discs.admin-search-label")).width(300).initial(view.search()).maxLength(SEARCH).build(),
            DialogInput.bool("deleted", Text.render("discs.admin-deleted-label")).initial(view.deleted()).build());
        List<ActionButton> buttons = new ArrayList<>();
        buttons.add(Dialogs.button("discs.admin-search", (p, r) -> admin(p, typed(r, 0))));
        buttons.add(Dialogs.button("discs.admin-hand", (p, r) -> hand(p, shown)));
        if (page > 0) buttons.add(Dialogs.button("discs.admin-previous", (p, r) -> admin(p, typed(r, page - 1))));
        if (page < pages - 1) buttons.add(Dialogs.button("discs.admin-next", (p, r) -> admin(p, typed(r, page + 1))));
        for (Disc disc : found.subList(page * PAGE, Math.min(found.size(), (page + 1) * PAGE))) {
            buttons.add(entry(disc, true, p -> details(p, disc, q -> admin(q, shown))));
        }
        Dialogs.show(player, Text.render("discs.admin-title"), body, inputs, buttons, 2, discs.close());
    }

    private static View typed(DialogResponseView response, int page) {
        return new View(Dialogs.typed(response, "search", SEARCH), Boolean.TRUE.equals(response.getBoolean("deleted")), page);
    }

    /** A disc as a button: its name, and its creator when the list is everyone's; its song on hover. */
    private ActionButton entry(Disc disc, boolean creator, Consumer<Player> click) {
        TagResolver resolvers = TagResolver.resolver(Placeholder.unparsed("name", shorten(disc.name(), LABEL)), Placeholder.unparsed("player", disc.creatorName()));
        String key = !disc.active() ? "discs.entry-deleted" : creator ? "discs.entry" : "discs.entry-own";
        return Dialogs.button(Text.render(key, resolvers), Component.text(shorten(disc.source(), 80)), 150, (p, r) -> click.accept(p));
    }

    private static String shorten(String text, int most) {
        return text.length() > most ? text.substring(0, most - 1) + "…" : text;
    }

    // --- One disc ---

    private void details(Player player, Disc shown, Consumer<Player> back) {
        Disc disc = discs.registry().get(shown.id());
        if (disc == null) disc = shown;
        boolean own = disc.creator().equals(player.getUniqueId());
        boolean admin = admin(player);
        if (!own && !admin) return;
        TagResolver named = Placeholder.unparsed("name", disc.name());
        List<DialogBody> body = new ArrayList<>();
        body.add(Dialogs.text(Text.render("discs.disc-creator", Text.unparsed("player", disc.creatorName()))));
        body.add(Dialogs.text(Text.render("discs.disc-song", kind(disc.kind()), Placeholder.component("song", song(disc.kind(), disc.source())))));
        body.add(Dialogs.text(Text.render("discs.disc-date", Placeholder.unparsed("date", date(disc.created())))));
        if (!disc.active()) {
            body.add(Dialogs.text(Text.render("discs.disc-deleted", Placeholder.unparsed("by", String.valueOf(disc.deletedBy())),
                Placeholder.unparsed("date", date(disc.deleted())))));
        }
        if (admin) body.add(Dialogs.text(Text.render("discs.disc-id", Placeholder.unparsed("id", disc.id().toString()))));
        List<ActionButton> buttons = new ArrayList<>();
        Disc chosen = disc;
        if (disc.active()) buttons.add(Dialogs.button("discs.delete", (p, r) -> confirm(p, chosen, back)));
        if (admin) {
            buttons.add(Dialogs.button(Text.render("discs.by-creator", Placeholder.unparsed("player", disc.creatorName())), null, 150,
                (p, r) -> admin(p, new View(chosen.creatorName(), true, 0))));
        }
        Dialogs.show(player, Text.render("discs.disc-title", named), body, List.of(), buttons, 2, back(back));
    }

    private void confirm(Player player, Disc disc, Consumer<Player> back) {
        TagResolver resolvers = TagResolver.resolver(Placeholder.unparsed("name", disc.name()), Text.unparsed("player", disc.creatorName()));
        List<ActionButton> buttons = List.of(Dialogs.button(Text.render("discs.delete-confirm"), null, 150, (p, r) -> {
            if (!disc.creator().equals(p.getUniqueId()) && !admin(p)) return;
            discs.delete(p, disc);
            back.accept(p);
        }));
        Dialogs.show(player, Text.render("discs.delete-title"), List.of(Dialogs.text(Text.render("discs.delete-body", resolvers))), List.of(), buttons, 1,
            back(p -> details(p, disc, back)));
    }

    /** For the admin: the disc in hand, from the registry, or what the item itself says when it is older than the registry. */
    private void hand(Player player, View view) {
        if (!admin(player)) return;
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (!DiscStudio.recorded(hand)) {
            Text.send(player, "discs.not-recorded");
            admin(player, view);
            return;
        }
        Disc known = discs.registry().get(discs.discId(hand));
        if (known != null) {
            details(player, known, p -> admin(p, view));
            return;
        }
        UUID by = discs.recordedBy(hand);
        String creator = by == null ? null : discs.plugin().getServer().getOfflinePlayer(by).getName();
        DiscStudio.Song song = DiscStudio.song(hand);
        List<DialogBody> body = new ArrayList<>();
        body.add(Dialogs.text(Text.render("discs.hand-older")));
        body.add(Dialogs.text(creator == null
            ? Text.render("discs.disc-unknown")
            : Text.render("discs.disc-creator", Text.unparsed("player", creator))));
        if (song != null) {
            body.add(Dialogs.text(Text.render("discs.disc-song", kind(song.kind()), Placeholder.component("song", song(song.kind(), song.source())))));
        }
        List<ActionButton> buttons = List.of(Dialogs.button("discs.recycle", (p, r) -> discs.recycle(p)));
        Dialogs.show(player, Text.render("discs.disc-title", Placeholder.unparsed("name", DiscStudio.plainName(hand))), body, List.of(), buttons, 1,
            back(p -> admin(p, view)));
    }

    private TagResolver kind(String kind) {
        return Placeholder.component("kind", Text.render(kind.equals(Disc.LOCAL) ? "discs.kind-local" : "discs.kind-remote"));
    }

    /** A link opens on click; a server file is its name. */
    private Component song(String kind, String source) {
        Component shown = Component.text(shorten(source, 70));
        if (kind.equals(Disc.REMOTE) && (source.startsWith("https://") || source.startsWith("http://"))) {
            return shown.clickEvent(ClickEvent.openUrl(source)).hoverEvent(HoverEvent.showText(Text.render("discs.open-link")));
        }
        return shown;
    }

    private String date(long millis) {
        return DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(discs.plugin().getCDConfig().getStudioZone()).format(Instant.ofEpochMilli(millis));
    }

}
