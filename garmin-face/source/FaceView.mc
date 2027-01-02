import Toybox.Activity;
import Toybox.ActivityMonitor;
import Toybox.Application;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.UserProfile;
import Toybox.WatchUi;
import Toybox.Weather;

class FaceView extends WatchUi.WatchFace {
    // the colours of Garmin's own face this one follows: silver on slate, and yellow running to red
    const SILVER = 0xE4E8FA; const GOLD = 0xFFB24A; const RED = 0xF5402E; const OFF = 0x3A1C12; const SLATE = 0x32343F; const DEEP = 0x23242D;
    const AMBER = 0xFFB43A; const HOT = 0xFF5A52;
    var big; var mid; var small; var slot;
    var asleep as Boolean = false;
    var burn as Boolean = false;

    function initialize() { WatchFace.initialize(); }

    function onLayout(dc as Dc) as Void {
        big = WatchUi.loadResource(Rez.Fonts.Big); mid = WatchUi.loadResource(Rez.Fonts.Mid);
        small = WatchUi.loadResource(Rez.Fonts.Small); slot = WatchUi.loadResource(Rez.Fonts.Slot);
        var s = System.getDeviceSettings(); burn = (s has :requiresBurnInProtection) && s.requiresBurnInProtection;
    }
    function onEnterSleep() as Void { asleep = true; WatchUi.requestUpdate(); }
    function onExitSleep() as Void { asleep = false; WatchUi.requestUpdate(); }

    function onUpdate(dc as Dc) as Void {
        var s = Look.now();
        dc.clearClip(); dc.setColor(0xFFFFFF, 0); dc.clear(); dc.setAntiAlias(true);
        if ((asleep && burn) || s["dim"] == true) { dim(dc, s); return; }
        Draw.size(dc.getWidth(), 0);
        rings(dc, s, false);
        frame(dc);
        // steps, calories, battery
        Draw.text(dc, 262, 215, small, s["steps"].toString(), SILVER, Graphics.TEXT_JUSTIFY_RIGHT); shoe(dc);
        Draw.bar(dc, 330, 183, 30, 33, 17, s["stepsF"], GOLD, RED, OFF);
        Draw.text(dc, 226, 570, small, s["kcal"].toString(), SILVER, Graphics.TEXT_JUSTIFY_CENTER); flame(dc);
        for (var i = 0; i < 10; i++) { var a = 219 + i * 4.55; Draw.seg(dc, 369, 415, a, a + 3.7, i < s["kcalF"] * 10 - 0.01 ? Draw.mix(RED, GOLD, i / 9.0) : OFF); }
        Draw.text(dc, 708, 734, small, s["days"], SILVER, Graphics.TEXT_JUSTIFY_CENTER);
        Draw.bar(dc, 258, 703, 30, 34, 18, s["bat"], GOLD, RED, OFF);
        cell(dc, s["bat"]);
        // the week
        var w = "SMTWTFS";
        for (var i = 0; i < 7; i++) { Draw.text(dc, 333 + i * 53, 671, small, w.substring(i, i + 1), i == s["wd"] ? GOLD : SILVER, Graphics.TEXT_JUSTIFY_CENTER); }
        Draw.text(dc, 778, 670, small, s["day"].toString(), GOLD, Graphics.TEXT_JUSTIFY_CENTER);
        // the time
        Draw.text(dc, 220, 440, big, s["h"], SILVER, Graphics.TEXT_JUSTIFY_LEFT);
        minutes(dc, s["m"]);
        if (!asleep) { Draw.text(dc, 781, 468, mid, s["s"], GOLD, Graphics.TEXT_JUSTIFY_CENTER); }
        sky(dc, s);
        arc(dc, s);
        alert(dc, s["alert"], s["more"]);
    }

    function rings(dc as Dc, s as Dictionary, dim as Boolean) as Void {
        var W = dc.getWidth(); var w = W * 11 / 860.0; var g = W * 3 / 860.0; var l = s["rings"];
        for (var i = 0; i < l.size(); i++) { Draw.ring(dc, W / 2.0 - w / 2 - i * (w + g), w, l[i], dim); }
    }

    //! The dark panels and the thin lines behind the numbers.
    function frame(dc as Dc) as Void {
        Draw.poly(dc, [300, 74, 348, 56, 372, 128, 262, 128, 274, 92], 0x4A1A0A);
        Draw.poly(dc, [348, 56, 395, 44, 418, 42, 452, 128, 372, 128], 0x7A2412);
        Draw.poly(dc, [418, 42, 447, 40, 505, 43, 480, 128, 452, 128], 0x5C140E);
        Draw.poly(dc, [505, 43, 560, 52, 600, 66, 560, 128, 480, 128], 0x8C1E16);
        Draw.line(dc, [418, 42, 452, 128], 2, 0xE8803A); Draw.line(dc, [505, 43, 480, 128], 1, 0xC85A2C); Draw.line(dc, [348, 56, 372, 128], 1, 0x9A4A22);
        Draw.poly(dc, [497, 376, 786, 376, 776, 470, 744, 560, 690, 632, 298, 632], 0x22090A);
        Draw.poly(dc, [497, 376, 530, 376, 332, 632, 298, 632], 0x3E1E08);
        Draw.poly(dc, [118, 165, 360, 165, 312, 238, 96, 238], SLATE);
        Draw.line(dc, [200, 241, 605, 241, 519, 371], 1, 0xC86A34);
        Draw.line(dc, [780, 374, 495, 374, 257, 682], 1, 0xC86A34);
        Draw.poly(dc, [610, 246, 650, 207, 692, 197, 738, 216, 770, 260, 784, 312, 786, 364, 532, 364], DEEP);
        Draw.poly(dc, [118, 520, 338, 520, 222, 706, 178, 655, 142, 594], DEEP);
        Draw.poly(dc, [300, 632, 812, 632, 794, 678, 262, 678], DEEP);
        Draw.poly(dc, [580, 681, 800, 681, 764, 755, 538, 755], SLATE);
        Draw.ink(dc, SILVER); dc.setPenWidth(2);
        dc.drawRectangle(Draw.x(628), Draw.y(704), 38 * Draw.k, 27 * Draw.k); dc.fillRectangle(Draw.x(667), Draw.y(712), 2, 11 * Draw.k);
    }
    function shoe(dc as Dc) as Void {
        Draw.ink(dc, SILVER); var k = Draw.k;
        dc.fillEllipse(Draw.x(286), Draw.y(192), 5.5 * k, 11 * k); dc.fillCircle(Draw.x(287), Draw.y(210), 4.5 * k);
        dc.fillEllipse(Draw.x(304), Draw.y(198), 5.5 * k, 11 * k); dc.fillCircle(Draw.x(303), Draw.y(216), 4.5 * k);
    }
    function flame(dc as Dc) as Void {
        Draw.poly(dc, [228, 582, 236, 596, 246, 608, 249, 622, 246, 635, 238, 642, 227, 644, 214, 641, 206, 633, 204, 621, 208, 609, 213, 597, 219, 603, 221, 611, 226, 602], SILVER);
    }

    //! Gold at the top running to red: the same digits drawn in thin strips.
    function minutes(dc as Dc, t as String) as Void {
        var top = Draw.y(578) - Graphics.getFontAscent(big); var h = dc.getFontHeight(big); var n = 12;
        for (var i = 0; i < n; i++) {
            var a = (top + h * i / n).toNumber(); var b = (top + h * (i + 1) / n).toNumber(); var p = (i * 1.0 / n - 0.25) / 0.55;
            dc.setClip(Draw.x(480), a, 250 * Draw.k, b - a);
            Draw.text(dc, 484, 578, big, t, Draw.mix(GOLD, RED, p < 0 ? 0.0 : (p > 1 ? 1.0 : p)), Graphics.TEXT_JUSTIFY_LEFT);
        }
        dc.clearClip();
    }

    //! How full the watch is, inside the little battery.
    function cell(dc as Dc, f) as Void { Draw.ink(dc, f < 0.2 ? RED : SILVER); dc.fillRectangle(Draw.x(632), Draw.y(708), 30 * Draw.k * (f > 1 ? 1.0 : f), 19 * Draw.k); }

    function sky(dc as Dc, s as Dictionary) as Void {
        var k = Draw.k; var x = Draw.x(674); var y = Draw.y(270); var t = s["sky"];
        Draw.ink(dc, SILVER);
        if (t == 1) {
            dc.fillCircle(x, y, 13 * k); dc.setPenWidth(2);
            for (var i = 0; i < 8; i++) { var a = Toybox.Math.toRadians(i * 45); dc.drawLine(x + 18 * k * Toybox.Math.cos(a), y + 18 * k * Toybox.Math.sin(a), x + 26 * k * Toybox.Math.cos(a), y + 26 * k * Toybox.Math.sin(a)); }
        } else if (t == 0) { dc.fillCircle(x, y, 25 * k); Draw.ink(dc, DEEP); dc.fillCircle(x + 12 * k, y - 8 * k, 22 * k); }
        else {
            if (t == 2) {   // the sun behind the cloud
                dc.fillCircle(x + 15 * k, y - 14 * k, 9 * k); dc.setPenWidth(2);
                for (var i = 0; i < 5; i++) { var a = Toybox.Math.toRadians(-125 + i * 40); dc.drawLine(x + 15 * k + 13 * k * Toybox.Math.cos(a), y - 14 * k + 13 * k * Toybox.Math.sin(a), x + 15 * k + 19 * k * Toybox.Math.cos(a), y - 14 * k + 19 * k * Toybox.Math.sin(a)); }
                Draw.ink(dc, DEEP); dc.fillCircle(x + 5 * k, y - 4 * k, 18 * k); Draw.ink(dc, SILVER);
            }
            dc.fillCircle(x - 12 * k, y + 2 * k, 12 * k); dc.fillCircle(x + 5 * k, y - 6 * k, 16 * k); dc.fillCircle(x + 18 * k, y + 4 * k, 10 * k); dc.fillRectangle(x - 12 * k, y + 2 * k, 30 * k, 12 * k);
            if (t == 3) { dc.setPenWidth(2); for (var i = -1; i < 2; i++) { dc.drawLine(x + i * 12 * k + 4 * k, y + 18 * k, x + i * 12 * k - 2 * k, y + 29 * k); } }
        }
        if (s["temp"] != null) { Draw.text(dc, 676, 344, small, s["temp"], SILVER, Graphics.TEXT_JUSTIFY_CENTER); }
    }

    //! Right arc. Outside: one block per waking hour. Inside: minutes sat in a row, one long piece for the first hour, then 15 minutes each.
    function arc(dc as Dc, s as Dictionary) as Void {
        var A = 35.0; var SP = 47.4; var l = s["hours"]; var sit = s["sit"]; var n = l.size(); var w = SP / n;
        for (var i = 0; i < n; i++) {
            var a = A + i * w; var h = l[i]; var z = a + w - 0.75;
            if (h == 2) {
                Draw.seg(dc, 394, 415, a, z, 0x4A3210);
                var f = sit == null ? 0.0 : (sit > 60 ? 1.0 : sit / 60.0);
                if (f > 0.05) { Draw.seg(dc, 394, 394 + 21 * f, a, z, sit >= 60 ? HOT : AMBER); }
            } else { Draw.seg(dc, 394, 415, a, z, h == 1 ? Draw.mix(0xDCE3F0, 0xFFFFFF, i * 1.0 / n) : (h == 0 ? 0x3A4054 : 0x1B2230)); }
        }
        var b = SP * 0.48; var m = (SP - b) / 4;
        Draw.seg(dc, 366, 388, A, A + b - 0.8, 0x33260F);
        if (sit != null && sit > 1) { Draw.seg(dc, 366, 388, A, A + (b - 0.8) * (sit > 60 ? 1.0 : sit / 60.0), sit >= 60 ? HOT : AMBER); }
        for (var i = 0; i < 4; i++) { Draw.seg(dc, 366, 388, A + b + i * m, A + b + (i + 1) * m - 0.8, sit != null && sit >= 75 + i * 15 ? 0xFF3B30 : 0x33160F); }
    }

    function alert(dc as Dc, q, more as Boolean) as Void {
        if (q == null) { return; }
        var t = q[3]; var col = q[4]; var k = Draw.k;
        var w = dc.getTextWidthInPixels(t, slot) / k + 90 + (more ? 50 : 0); if (w < 230) { w = 230; }
        var c = 447;
        Draw.poly(dc, [c - w / 2 + 16, 768, c + w / 2 + 16, 768, c + w / 2 - 16, 822, c - w / 2 - 16, 822], Draw.mix(0, col, 0.24));
        Draw.line(dc, [c - w / 2 + 16, 768, c + w / 2 + 16, 768, c + w / 2 - 16, 822, c - w / 2 - 16, 822, c - w / 2 + 16, 768], 1, col);
        Draw.ink(dc, col); dc.fillCircle(Draw.x(c - w / 2 + 28), Draw.y(795), 9 * k);
        Draw.text(dc, c - w / 2 + 52, 809, slot, t, 0xFFFFFF, Graphics.TEXT_JUSTIFY_LEFT);
        if (more) { Draw.text(dc, c + w / 2 - 14, 809, slot, "+1", col, Graphics.TEXT_JUSTIFY_RIGHT); }
    }

    //! Always-on: few lit pixels, no seconds, and a small move every minute so nothing burns in.
    function dim(dc as Dc, s as Dictionary) as Void {
        var n = s["min"] % 4; Draw.size(dc.getWidth(), n < 2 ? n : 1 - n);
        rings(dc, s, true);
        Draw.text(dc, 220, 440, big, s["h"], 0x5A5D6A, Graphics.TEXT_JUSTIFY_LEFT);
        Draw.text(dc, 484, 578, big, s["m"], 0x7A3A20, Graphics.TEXT_JUSTIFY_LEFT);
        Draw.text(dc, 778, 670, small, s["day"].toString(), 0x7A5426, Graphics.TEXT_JUSTIFY_CENTER);
        if (s["alert"] != null && s["alert"][2] < 6) { Draw.text(dc, 447, 809, slot, s["alert"][3], 0x808080, Graphics.TEXT_JUSTIFY_CENTER); }
    }
}
