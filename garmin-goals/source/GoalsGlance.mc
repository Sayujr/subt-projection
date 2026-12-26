import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! One line in the glance list: the small rings, how many are closed, and the first goal.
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
        var out = h / 2.0 - 2;
        Rings.all(dc, out + 2, h / 2.0, out, g["r"], 24);
        var x = h + 12; var age = Rings.age(g["at"]);
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        dc.drawText(x, h * 0.3, Graphics.FONT_GLANCE, g["n"] + " of " + g["of"] + " closed", L);
        dc.setColor(age[1] ? 0xFFB43A : g["r"][0]["b"], Graphics.COLOR_TRANSPARENT);
        dc.drawText(x, h * 0.7, Graphics.FONT_GLANCE, age[1] ? age[0] : g["r"][0]["l"] + " " + g["r"][0]["v"], L);
    }
}
