import Toybox.Application;
import Toybox.Communications;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.Math;
import Toybox.System;
import Toybox.WatchUi;

//! Today's rings, today's numbers, the week's rings, then the rings inside each of the week's goals as bars.
class RingsView extends WatchUi.View {
    var page as Number = 0;
    var bands as Array = [];

    function initialize() { View.initialize(); }

    function onShow() as Void {
        // while the app is open, new numbers show at once
        Communications.registerForPhoneAppMessages(method(:onPhone));
        // the phone's Devices page shows how full the watch is now
        if (Rings.sample() != null) { return; }   // no phone in the simulator
        try { Communications.transmit({ "bat" => System.getSystemStats().battery.toNumber() }, null, new Sent()); } catch (e) { }
    }
    function onHide() as Void { Communications.registerForPhoneAppMessages(null); }
    function onPhone(msg as Communications.PhoneAppMessage) as Void { Store.take(msg.data); WatchUi.requestUpdate(); }

    //! How many pages come before the week's rings.
    function week() as Number { return Rings.today() == null ? 0 : 2; }
    function pages() as Number { var g = Rings.main(); return g == null ? 1 : week() + g["r"].size() + 1; }
    function subs(i as Number) as Array {
        var d = Rings.sample(); var s = d != null ? d["s"] : Application.Storage.getValue("s");
        return (s != null && i < s.size() && s[i] != null) ? s[i] : [];
    }

    function font(size) { return Graphics.getVectorFont({ :face => ["RobotoCondensedBold", "RobotoRegular", "RobotoCondensedRegular"], :size => size.toNumber() }); }
    //! The biggest text size that fits [room].
    function text(dc as Dc, x, y, size, t as String, col, just, room) as Void {
        var f = font(size);
        if (f == null) { f = Graphics.FONT_XTINY; }
        else { while (size > 14 && dc.getTextWidthInPixels(t, f) > room) { size -= 2; f = font(size); } }
        dc.setColor(col, Graphics.COLOR_TRANSPARENT);
        dc.drawText(x, y, f, t, just | Graphics.TEXT_JUSTIFY_VCENTER);
    }

    function onUpdate(dc as Dc) as Void {
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK); dc.clear(); dc.setAntiAlias(true);
        var w = dc.getWidth(); var c = w / 2.0; var g = Rings.main(); var J = Graphics.TEXT_JUSTIFY_CENTER;
        if (g == null) {
            text(dc, c, c - w * 0.08, w * 0.09, "Goals", 0xFFFFFF, J, w * 0.8);
            text(dc, c, c + w * 0.04, w * 0.055, "Open Goals in Training Today", 0xAAB2C2, J, w * 0.8);
            text(dc, c, c + w * 0.11, w * 0.055, "on your phone once", 0xAAB2C2, J, w * 0.8);
            return;
        }
        if (page >= pages()) { page = 0; }
        var k = week(); var age;
        if (page > k) {
            var q = g["r"][page - k - 1];
            detail(dc, w, q["l"], q["v"], q["b"], subs(page - k - 1).size() == 0 ? [q] : subs(page - k - 1)); return;
        }
        if (page < k) { g = Rings.today(); }
        if (page == 1 && k == 2) {
            age = Rings.age(g["at"]);
            detail(dc, w, age[1] ? age[0] : "Today", g["n"] + " of " + g["of"] + " closed", age[1] ? 0xFFB43A : 0xFFFFFF, g["r"]); return;
        }
        var l = g["r"];
        bands = Rings.all(dc, c, c, c - 3, l, 10);
        for (var i = 0; i < l.size(); i++) {
            var t = l[i]["w"]; var r = bands[i][0]; var b = bands[i][1];
            if (t == null || t.equals("") || l[i]["d"] != null) { continue; }
            var f = font(b * 0.72);
            if (f == null || !(dc has :drawRadialText)) { break; }
            // dark words where the ring is bright and filled, light ones on the dark track
            var from = Math.toDegrees(b * 0.75 / r); var len = Math.toDegrees(dc.getTextWidthInPixels(t, f) / r);
            var full = l[i]["f"] * 0.36; var lit = Rings.mix(l[i]["a"], l[i]["b"], 0.15);
            var dark = full >= from + len * 0.6 && (((lit >> 16) & 255) * 299 + ((lit >> 8) & 255) * 587 + (lit & 255) * 114) / 1000 > 125;
            dc.setColor(dark ? 0x10151E : 0xFFFFFF, Graphics.COLOR_TRANSPARENT);
            dc.drawRadialText(c, c, f, t, Graphics.TEXT_JUSTIFY_LEFT | Graphics.TEXT_JUSTIFY_VCENTER, 90 - from, r, Graphics.RADIAL_TEXT_DIRECTION_CLOCKWISE);
        }
        var last = bands[bands.size() - 1]; var hole = last[0] - last[1] / 2;
        age = Rings.age(g["at"]);
        text(dc, c, c - hole * 0.52, hole * 0.34, page < k ? "Today" : "This week", 0xC6CEDC, J, hole * 1.5);
        text(dc, c, c, hole * 0.6, g["n"] + " of " + g["of"], 0xFFFFFF, J, hole * 1.8);
        text(dc, c, c + hole * 0.5, hole * 0.32, age[0], age[1] ? 0xFFB43A : 0x9AA3B5, J, hole * 1.5);
    }

    function detail(dc as Dc, w, head as String, sub as String, col, rows as Array) as Void {
        var c = w / 2.0; var J = Graphics.TEXT_JUSTIFY_CENTER;
        text(dc, c, w * 0.15, w * 0.085, head, col, J, w * 0.5);
        text(dc, c, w * 0.235, w * 0.06, sub, 0xFFFFFF, J, w * 0.66);
        var n = rows.size() > 7 ? 7 : rows.size();
        var top = w * (n > 5 ? 0.325 : 0.34); var step = w * (n > 6 ? 0.08 : (n > 5 ? 0.093 : (n > 4 ? 0.105 : 0.13))); var x0 = w * 0.14; var x1 = w * 0.86;
        if (n < 4) { top += (4 - n) * step * 0.4; }
        for (var i = 0; i < n; i++) {
            var r = rows[i]; var y = top + i * step;
            // the circle narrows towards the bottom
            var half = Math.sqrt(c * c - (y + step * 0.5 - c) * (y + step * 0.5 - c)) - w * 0.05;
            if (half < c - x0) { x0 = c - half; x1 = c + half; }
            text(dc, x0, y, w * 0.056, r["l"], r["b"], Graphics.TEXT_JUSTIFY_LEFT, (x1 - x0) * 0.42);
            text(dc, x1, y, w * 0.056, r["v"], 0xFFFFFF, Graphics.TEXT_JUSTIFY_RIGHT, (x1 - x0) * 0.55);
            var by = y + step * 0.36; var h = w * 0.018;
            dc.setColor(Rings.mix(0, r["a"], 0.25), Graphics.COLOR_TRANSPARENT);
            dc.fillRoundedRectangle(x0, by, x1 - x0, h, h / 2);
            var f = r["f"] > 1000 ? 1000 : r["f"];
            if (r["d"] != null) { dc.setColor(0xFF4A46, Graphics.COLOR_TRANSPARENT); f = r["d"]; } else { dc.setColor(r["b"], Graphics.COLOR_TRANSPARENT); }
            if (f > 0) { var len = (x1 - x0) * f / 1000.0; if (len < h) { len = h; } dc.fillRoundedRectangle(x0, by, len, h, h / 2); }
        }
        text(dc, c, w * 0.93, w * 0.045, page + " / " + (pages() - 1), 0x6B7386, J, w * 0.3);
    }
}

//! Up / down or a swipe: next page. Tap the day's rings: its numbers; a ring of the week: its page. Back: the rings it came from, then today, then out.
class RingsDelegate extends WatchUi.BehaviorDelegate {
    var v as RingsView;
    function initialize(view as RingsView) { BehaviorDelegate.initialize(); v = view; }
    function go(p as Number) as Boolean { v.page = p; WatchUi.requestUpdate(); return true; }
    function onNextPage() as Boolean { return go((v.page + 1) % v.pages()); }
    function onPreviousPage() as Boolean { return go((v.page + v.pages() - 1) % v.pages()); }
    function onSelect() as Boolean { return go((v.page + 1) % v.pages()); }
    function onBack() as Boolean { if (v.page == 0) { return false; } return go(v.page > v.week() ? v.week() : 0); }
    function onTap(e as WatchUi.ClickEvent) as Boolean {
        var k = v.week();
        if (v.page < k) { return go(1 - v.page); }
        if (v.page > k) { return go(k); }
        var c = System.getDeviceSettings().screenWidth / 2.0; var p = e.getCoordinates();
        var d = Math.sqrt((p[0] - c) * (p[0] - c) + (p[1] - c) * (p[1] - c));
        var best = -1; var off = 9999.0;
        for (var i = 0; i < v.bands.size(); i++) { var x = (v.bands[i][0] - d).abs(); if (x < off) { off = x; best = i; } }
        return best < 0 ? false : go(k + best + 1);
    }
}

//! Nothing to do either way: the phone asks for nothing and the next opening sends it again.
class Sent extends Communications.ConnectionListener {
    function initialize() { ConnectionListener.initialize(); }
    function onComplete() { }
    function onError() { }
}
