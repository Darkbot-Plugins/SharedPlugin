package dev.shared.fix3dll.utils;

import java.util.Map;
import java.util.Optional;

import com.github.manolo8.darkbot.core.IDarkBotAPI;
import com.github.manolo8.darkbot.core.MemoryAPI;
import com.github.manolo8.darkbot.core.objects.SpriteObject;
import com.github.manolo8.darkbot.core.objects.swf.FlashMap;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.game.other.Point;

/**
 * Locates the icons of the game's feature menu, the bars of square buttons that open windows.
 *
 * <p>Some windows, e.g. Trinity Trials, are only created when they are opened for the first time
 * after logging in. Until then the game has no window object that could be shown, so the only
 * way to open them is a click on their menu icon. The icons cannot be clicked at fixed spots:
 * the bars can be dragged around, and the icons on a bar change with events.
 *
 * <p>The position is put together from the nested display objects: the bar, its list, the
 * list's scroll container and the button. Each of them is read with DarkBot's
 * {@link SpriteObject}, which knows how the game stores positions.
 */
public final class FeatureMenu {
    private static final String MEDIATOR_NAME = "FeaturesMenuMediator";
    /** Offset from an icon's corner to its middle; icons are squares of about 36 pixels. */
    private static final int ICON_CENTER = 18;

    // Field offsets within the game objects; object inspectors usually show them in decimal.
    private static final int MENU_BARS = 0x50;
    private static final int MENU_BUTTONS = 0x70;
    private static final int ITEM_VISIBLE = 0x20;
    private static final int ITEM_ID = 0x28;
    private static final int ITEM_BAR_ID = 0x30;
    private static final int BAR_INFO_ID = 0x20;
    private static final int VIEW = 0xA8;
    private static final int BAR_LIST = 0xC8;
    private static final int LIST_CONTAINER = 0xE8;

    private final MemoryAPI memory;
    private final GameFacade facade;
    /** Menu buttons mapped to what they open. */
    private final FlashMap<Long, Long> buttons = FlashMap.of(Long.class, Long.class);
    /** Menu bars mapped to their description. */
    private final FlashMap<Long, Long> bars = FlashMap.of(Long.class, Long.class);
    /** Reused to read display object positions. */
    private final SpriteObject sprite = new SpriteObject();

    /**
     * @param api    source of the game memory
     * @param facade finds the mediator the menu is managed by
     */
    public FeatureMenu(final PluginAPI api, final GameFacade facade) {
        this.memory = api.requireAPI(IDarkBotAPI.class);
        this.facade = facade;
    }

    /**
     * @param featureId the id of the window the icon opens, e.g. {@code trinityTrials}
     * @return the middle of the icon in screen coordinates, or empty if the menu shows no such
     *         icon, for example because the feature is not available right now
     */
    public Optional<Point> iconOf(final String featureId) {
        long menu = this.facade.mediator(MEDIATOR_NAME);
        if (menu == 0) {
            return Optional.empty();
        }
        this.buttons.update(this.memory.readAtom(menu, MENU_BUTTONS));
        for (Map.Entry<Long, Long> button : this.buttons.entrySet()) {
            long item = button.getValue();
            if (featureId.equals(this.memory.readString(item, ITEM_ID)) && this.memory.readBoolean(item, ITEM_VISIBLE)) {
                long bar = this.barOf(menu, this.memory.readString(item, ITEM_BAR_ID));
                return bar == 0 ? Optional.empty() : this.iconCenter(button.getKey(), bar);
            }
        }
        return Optional.empty();
    }

    /**
     * @return the address of the bar with the given id, or zero if there is none
     */
    private long barOf(final long menu, final String barId) {
        this.bars.update(this.memory.readAtom(menu, MENU_BARS));
        for (Map.Entry<Long, Long> bar : this.bars.entrySet()) {
            if (barId.equals(this.memory.readString(bar.getValue(), BAR_INFO_ID))) {
                return bar.getKey();
            }
        }
        return 0;
    }

    /**
     * Adds up the positions of the display objects the icon is nested in.
     */
    private Optional<Point> iconCenter(final long button, final long bar) {
        long list = this.memory.readAtom(bar, BAR_LIST);
        long[] nesting = {
                this.memory.readAtom(bar, VIEW),
                this.memory.readAtom(list, VIEW),
                this.memory.readAtom(list, LIST_CONTAINER),
                this.memory.readAtom(button, VIEW)
        };
        int x = ICON_CENTER;
        int y = ICON_CENTER;
        for (long displayObject : nesting) {
            if (displayObject == 0) {
                return Optional.empty();
            }
            this.sprite.update(displayObject);
            this.sprite.update();
            x += this.sprite.x();
            y += this.sprite.y();
        }
        return Optional.of(Point.of(x, y));
    }
}
