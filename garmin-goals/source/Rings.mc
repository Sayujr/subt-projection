import Toybox.Application;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.Math;
import Toybox.Time;

//! The numbers and how a ring is drawn; shared by the glance and the app.
(:glance)
module Rings {
    function main() as Dictionary? {
        var d = sample();
        return d != null ? d["g"] : Application.Storage.getValue("g");
    }

    //! Today's rings; null with a phone app that doesn't send them yet.
    function today() as Dictionary? {
        var d = sample();
        return d != null ? d["t"] : Application.Storage.getValue("t");
    }

    //! The message whose moment is now: [from minute, to minute, rank, words, colour, topic, minute from which it is said here]. Most messages have no seventh part.
    function soon() as Array? {
        var d = sample(); var l = d != null ? d["m"] : Application.Storage.getValue("m");
        if (l == null) { return null; }
        var t = Time.Gregorian.info(Time.now(), Time.FORMAT_SHORT); var now = t.hour * 60 + t.min;
        if (d == null && Application.Storage.getValue("d") != t.year * 10000 + t.month * 100 + t.day) { return null; }
        var best = null;
        for (var i = 0; i < l.size(); i++) { var q = l[i]; if (q.size() > 6 && now >= q[6] && now < q[1] && (best == null || q[2] < best[2])) { best = q; } }
        return best;
    }

    function mix(a as Number, b as Number, t as Float) as Number {
        var r = ((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t;
        var g = ((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t;
        var l = (a & 255) + ((b & 255) - (a & 255)) * t;
        return (r.toNumber() << 16) | (g.toNumber() << 8) | l.toNumber();
    }

    function dot(dc as Dc, cx, cy, r, deg, size) as Void {
        var a = Math.toRadians(deg - 90);
        dc.fillCircle(cx + r * Math.cos(a), cy + r * Math.sin(a), size);
    }

    //! From the top clockwise to [to] degrees, the colour running from [a] to [b], round ends.
    function sweep(dc as Dc, cx, cy, r, w, to, a as Number, b as Number, step) as Void {
        if (to <= 0) { return; }
        dc.setPenWidth(w);
        dc.setColor(a, Graphics.COLOR_TRANSPARENT);
        dot(dc, cx, cy, r, 0, w / 2.0);
        var n = Math.ceil(to / step.toFloat()).toNumber();
        for (var k = 0; k < n; k++) {
            dc.setColor(mix(a, b, (k + 0.5) / n), Graphics.COLOR_TRANSPARENT);
            // a little overlap hides the seams
            dc.drawArc(cx, cy, r, Graphics.ARC_CLOCKWISE, 90 - to * k / n + (k > 0 ? 0.6 : 0), 90 - to * (k + 1) / n);
        }
        dc.setColor(b, Graphics.COLOR_TRANSPARENT);
        dot(dc, cx, cy, r, to, w / 2.0);
    }

    //! One ring: [q] has f (filled) and o (second lap) in thousandths, a / b (colours), p (still planned), m (mark), d (wrong way), x (red lap).
    function ring(dc as Dc, cx, cy, r, w, q as Dictionary, step) as Void {
        if (q["d"] != null) {
            // the wrong way: thin red dots from the top backwards
            var n = (2 * Math.PI * r / (w * 0.6)).toNumber();
            if (n < 12) { n = 12; }
            if (n > 48) { n = 48; }
            var on = q["d"] * n / 1000;
            if (on < 1) { on = 1; }
            for (var i = 0; i < n; i++) {
                dc.setColor(i < on ? 0xFF4A46 : 0x5A4A20, Graphics.COLOR_TRANSPARENT);
                dot(dc, cx, cy, r, 360 - (i + 0.5) * 360 / n, i < on ? w * 0.17 : w * 0.09);
            }
            return;
        }
        var a = q["a"]; var b = q["b"]; var f = q["f"] / 1000.0;
        dc.setPenWidth(w);
        dc.setColor(mix(0, a, (q["p"] == 1 && f < 1) ? 0.45 : 0.22), Graphics.COLOR_TRANSPARENT);
        dc.drawCircle(cx, cy, r);
        var cap = Math.toDegrees(w / r.toFloat());
        if (f >= 1) {
            sweep(dc, cx, cy, r, w, 360, a, b, step);
            var o = 360 * q["o"] / 1000.0;
            dc.setColor(mix(a, 0, 0.55), Graphics.COLOR_TRANSPARENT);
            dot(dc, cx, cy, r, o + cap * 0.18, w / 2.0);
            if (o > 0) {
                if (q["x"] == 1) { sweep(dc, cx, cy, r, w, o, 0xD81E2C, 0xFF5A52, step); } else { sweep(dc, cx, cy, r, w, o, b, mix(b, 0xFFFFFF, 0.45), step); }
            } else { dc.setColor(b, Graphics.COLOR_TRANSPARENT); dot(dc, cx, cy, r, 0, w / 2.0); }
        } else if (f > 0) {
            // almost there keeps a clear gap, so only a closed ring looks closed
            var to = 360 * f;
            if (to > 360 - cap * 1.35) { to = 360 - cap * 1.35; }
            sweep(dc, cx, cy, r, w, to, a, b, step);
        }
        if (q["m"] != null) {
            var t = Math.toRadians(360 * q["m"] / 1000.0 - 90);
            dc.setPenWidth(w > 12 ? 3 : 2);
            dc.setColor(0xFFFFFF, Graphics.COLOR_TRANSPARENT);
            dc.drawLine(cx + (r - w * 0.6) * Math.cos(t), cy + (r - w * 0.6) * Math.sin(t), cx + (r + w * 0.6) * Math.cos(t), cy + (r + w * 0.6) * Math.sin(t));
        }
    }

    //! All rings one inside the other in a circle of radius [out]; returns the middle radius and width of each.
    function all(dc as Dc, cx, cy, out, l as Array, step) as Array {
        var k = 0.0;
        for (var i = 0; i < l.size(); i++) { k += (l[i]["d"] != null ? 0.45 : 1.0); }
        var gap = out * 0.018; if (gap < 1) { gap = 1; }
        var w = (out * 0.78 - gap * (l.size() - 1)) / k;
        if (w > out * 0.115) { w = out * 0.115; }
        var at = []; var r = out;
        for (var i = 0; i < l.size(); i++) {
            var t = l[i]["d"] != null ? 0.45 : 1.0;
            ring(dc, cx, cy, r - w * t / 2, w, l[i], step);
            at.add([r - w * t / 2, w * t]);
            r -= w * t + gap;
        }
        return at;
    }

    //! How old the numbers are: "14:05", "yesterday" or "3 days old"; [1] is true when that needs saying loudly.
    function age(at as Number) as Array {
        var t = Time.Gregorian.info(new Time.Moment(at), Time.FORMAT_SHORT);
        var days = (Time.today().value() - at + 86399) / 86400;
        if (at >= Time.today().value()) { return [t.hour.format("%02d") + ":" + t.min.format("%02d"), false]; }
        return [days <= 1 ? "yesterday" : days + " days old", true];
    }

    (:real) function sample() as Dictionary? { return null; }

    // Made-up numbers for the screenshots
    (:sample) function sample() as Dictionary? {
        return { "g" => { "at" => Time.now().value(), "t" => "This week", "n" => 1, "of" => 6, "r" => [
            { "l" => "Load", "w" => "Load 182", "v" => "182 / 401", "f" => 454, "o" => 0, "a" => 0xE3001B, "b" => 0xFF2F8E, "p" => 1, "m" => 620 },
            { "l" => "Steps", "w" => "Steps 9.9k", "v" => "avg 9.9k / 10k", "f" => 970, "o" => 0, "a" => 0x00B4E8, "b" => 0x00FFD0, "p" => 0 },
            { "l" => "SubT", "w" => "SubT 54 min", "v" => "54 / 45 min", "f" => 1000, "o" => 200, "a" => 0xFF4B00, "b" => 0xFFA500, "p" => 0 },
            { "l" => "Sleep", "w" => "Sleep 7h28", "v" => "avg 7h28 / 8h", "f" => 933, "o" => 0, "a" => 0x5A20FF, "b" => 0xB060FF, "p" => 0 },
            { "l" => "Food", "w" => "Food 4 of 7", "v" => "4 of 7 days", "f" => 571, "o" => 0, "a" => 0x35DC00, "b" => 0xB6FF00, "p" => 0 },
            { "l" => "Weight", "w" => "", "v" => "+250 g, goal -500 g", "f" => 0, "o" => 0, "a" => 0xFFB800, "b" => 0xFFF200, "p" => 0, "d" => 500 } ] },
          "s" => [
            [ { "l" => "Full week", "v" => "182 / 401", "f" => 454, "a" => 0xE39A10, "b" => 0xFFC445 }, { "l" => "Today", "v" => "0 / 55", "f" => 0, "a" => 0x1FA85A, "b" => 0x5CF09A } ],
            [], [ { "l" => "SubT", "v" => "54 / 45 min", "f" => 1000, "a" => 0xFF4B00, "b" => 0xFFA500 }, { "l" => "Easy", "v" => "28 min / 4h36", "f" => 101, "a" => 0x7AD800, "b" => 0xC8FF3A },
                  { "l" => "LT1", "v" => "3 / 44 min", "f" => 68, "a" => 0x10A8A0, "b" => 0x7FF5E8 }, { "l" => "SubT pace", "v" => "7:18 /mi", "f" => 460, "a" => 0x8A90A8, "b" => 0xFFFFFF } ],
            [], [], [] ],
          "t" => { "at" => Time.now().value(), "t" => "Today", "n" => 2, "of" => 6, "r" => [
            { "l" => "Load", "w" => "Load 55", "v" => "55 / 55", "f" => 1000, "o" => 0, "a" => 0xE3001B, "b" => 0xFF2F8E, "p" => 0 },
            { "l" => "Steps", "w" => "Steps 6.2k", "v" => "6.2k / 10k", "f" => 620, "o" => 0, "a" => 0x00B4E8, "b" => 0x00FFD0, "p" => 0 },
            { "l" => "SubT", "w" => "SubT 30 min", "v" => "30 / 30 min", "f" => 1000, "o" => 0, "a" => 0xFF4B00, "b" => 0xFFA500, "p" => 0 },
            { "l" => "Sleep", "w" => "Sleep 7h28", "v" => "7h28 / 8h", "f" => 933, "o" => 0, "a" => 0x5A20FF, "b" => 0xB060FF, "p" => 0 },
            { "l" => "Food", "w" => "Food", "v" => "not closed yet", "f" => 0, "o" => 0, "a" => 0x35DC00, "b" => 0xB6FF00, "p" => 0 },
            { "l" => "Weight", "w" => "", "v" => "+250 g, goal -500 g", "f" => 0, "o" => 0, "a" => 0xFFB800, "b" => 0xFFF200, "p" => 0, "d" => 500 } ] },
          "m" => [[0, 1440, 2, "Gym closes 22:00", 0xFF5A52, "gym", 0]] };
    }
}
