import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! One line in the glance list: the small rings, how many are closed, and the first goal, or a message just before it matters.
(:glance)
class GoalsGlance extends WatchUi.GlanceView {
    function initialize() { GlanceView.initialize(); }

    function onUpdate(dc as Dc) as Void {
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        dc.setAntiAlias(true);
        var h = dc.getHeight(); var g = Rings.main();
        var L = Graphics.TEXT_JUSTIFY_LEFT | Graphics.TEXT_JUSTIFY_VCENTER;
        if (g == null) {
            dc.drawText(0, h * 0.3, Graphics.FONT_GLANCE, "Goals", L);
            dc.setColor(0xAAB2C2, Graphics.COLOR_TRANSPARENT);
            dc.drawText(0, h * 0.7, Graphics.FONT_GLANCE, "Open the phone app", L);
            return;
        }
        var out = h * 0.4;
        Rings.all(dc, out + 1, h / 2.0, out, g["r"], 24);
        var x = out * 2 + 12; var room = dc.getWidth() - x - 4; var age = Rings.age(g["at"]);
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        dc.drawText(x, h * 0.3, Graphics.FONT_GLANCE, fit(dc, room, [g["n"] + " of " + g["of"] + " closed", g["n"] + " of " + g["of"]]), L);
        var q = Rings.soon();
        if (q != null) { dc.setColor(q[4], Graphics.COLOR_TRANSPARENT); dc.drawText(x, h * 0.7, Graphics.FONT_GLANCE, fit(dc, room, [q[3]]), L); return; }
        var r = g["r"][0];
        dc.setColor(age[1] ? 0xFFB43A : r["b"], Graphics.COLOR_TRANSPARENT);
        dc.drawText(x, h * 0.7, Graphics.FONT_GLANCE, age[1] ? age[0] : fit(dc, room, [r["l"] + " " + r["v"], r["v"], r["l"]]), L);
    }

    //! The first text that fits, else the last one.
    function fit(dc as Dc, room, l as Array) as String {
        for (var i = 0; i < l.size(); i++) { if (dc.getTextWidthInPixels(l[i], Graphics.FONT_GLANCE) <= room) { return l[i]; } }
        return l[l.size() - 1];
    }
}
