package com.timidlly.openair.core;

/** The hands and eyes. The app does this with Android's accessibility service; the tests use a pretend phone. */
public interface ScreenDriver {
    /** False when the person has not switched on accessibility for OpenAir. */
    boolean ready();

    Screen read();

    /** Waits until the screen has been still for a moment, or the time is up. */
    void settle(int maxMs);

    /**
     * Presses an element from the last read. Returns null when done, or why not. It must check that the same
     * element is still there, because the person may have taken a while to say yes.
     */
    String press(Screen.Element element, boolean hold);

    String pressAt(int x, int y, boolean hold);

    String type(Screen.Element element, String text, boolean replace);

    /** The keyboard's own Enter, Search or Send key for the focused field. */
    String enter(Screen.Element element);

    String scroll(Screen.Element element, String direction);

    String swipe(int x1, int y1, int x2, int y2, int ms);

    /**
     * Moves one finger along x, y, x, y and so on, or several fingers at the same time, each in its own array.
     */
    String fingers(java.util.List<int[]> ways, int ms);

    /** Two quick taps on one point, close enough together for an app to take them as one double tap. */
    String doubleTap(int x, int y);

    /** back, home, recents, notifications, quick_settings, lock. */
    String global(String key);

    /** A picture of the screen, no longer than maxSide on its long edge, or null. */
    Tool.Image picture(int maxSide);

    /** Draws on top of the screen without pressing anything. shape: box, circle, arrow, clear. */
    void show(String shape, int left, int top, int right, int bottom, String label);
}
