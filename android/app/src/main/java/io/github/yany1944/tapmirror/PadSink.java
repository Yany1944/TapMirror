package io.github.yany1944.tapmirror;

/** Sends what a touchpad does to the PC. Shared by the touchpad, the screen view and full screen. */
final class PadSink {
    private PadSink() {}

    static TouchpadView.Sink of(Remote r) {
        return new TouchpadView.Sink() {
            @Override
            public void move(int dx, int dy) {
                r.fire("MOVE", "dx", Integer.toString(dx), "dy", Integer.toString(dy));
            }

            @Override
            public void scroll(int dy, int dx) {
                r.fire("SCROLL", "dy", Integer.toString(dy), "dx", Integer.toString(dx));
            }

            @Override
            public void zoom(int delta) {
                r.fire("ZOOM", "d", Integer.toString(delta));
            }

            @Override
            public void button(String b, String state) {
                r.fire("BTN", "b", b, "s", state);
                // a lost "up" would leave the button held on the PC; an extra one does nothing
                if (state.equals("up")) r.fire("BTN", "b", b, "s", state);
            }

            @Override
            public void key(String k, String mods) {
                r.ordered("KEY", "k", k, "mods", mods);
            }

            @Override
            public void hold(String k, boolean down) {
                r.fire("KEYS", "k", k, "s", down ? "down" : "up");
                if (!down) r.fire("KEYS", "k", k, "s", "up");
            }
        };
    }
}
