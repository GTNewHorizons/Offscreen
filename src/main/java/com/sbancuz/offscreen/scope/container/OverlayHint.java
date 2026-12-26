package com.sbancuz.offscreen.scope.container;

import java.util.Locale;

public enum OverlayHint {

    PINNED,
    NO_PARK_SLOT,
    PARK_FAILED,
    CANNOT_REOPEN,
    NOT_REOPENED,
    HELD_ITEM_LEFT,
    REFRESH_WOULD_LOSE;

    public final String translationKey = "offscreen.container.hint." + name().toLowerCase(Locale.ROOT);
}
