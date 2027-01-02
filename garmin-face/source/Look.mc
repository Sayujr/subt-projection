import Toybox.ActivityMonitor;
import Toybox.Application;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.UserProfile;
import Toybox.Weather;

//! Everything the face shows right now, from the watch itself and what the phone sent.
//! A message is [from minute, to minute, rank, words, colour, topic]; the lowest rank wins, "+1" only for another topic.
module Look {
    const NONE = [[0, 0xE3001B, 0xFF2F8E], [0, 0x00B4E8, 0x00FFD0], [0, 0xFF4B00, 0xFFA500], [0, 0x5A20FF, 0xB060FF], [0, 0x35DC00, 0xB6FF00], [0, 0xFFB800, 0xFFF200]];
    const SOFT = 0xE6ECF7;

    function pad(n as Number) as String { return n.format("%02d"); }
    function dur(m as Number) as String { return m < 60 ? m + " min" : (m / 60) + "h" + pad(m % 60); }

    //! What is worth saying at [now]: the phone's messages, a walk that is due, hours still to go. Returns [message or null, another topic waiting].
    function pick(now as Number, l as Array, done as Array, sit, hours as Array, from as Number, quiet as Boolean, aim as Number) as Array {
        var all = [];
        for (var i = 0; i < l.size(); i++) { var q = l[i]; if (now >= q[0] && now < q[1] && done.indexOf(q[5]) < 0) { all.add(q); } }
        if (!quiet && sit != null && sit >= 50) { all.add([0, 1440, 4, sit < 60 ? "Walk: " + (60 - sit) + " min left" : "Sat " + dur(sit), sit < 60 ? SOFT : 0xFF5A52, "walk"]); }
        if (!quiet && now >= 18 * 60) {
            var n = 0; var open = 0;
            for (var i = 0; i < hours.size(); i++) { if (hours[i] == 1) { n++; } else if (from + i <= 23 && (hours[i] == 2 || hours[i] == 3)) { open++; } }
            var need = aim - n;
            if (need > 0 && need <= open) { all.add([0, 1440, 5, need == 1 ? "1 hour to go" : need + " hours to go", SOFT, "walk"]); }
        }
        var best = null;
        for (var i = 0; i < all.size(); i++) { if (best == null || all[i][2] < best[2]) { best = all[i]; } }
        var more = false;
        for (var i = 0; i < all.size(); i++) { if (!all[i][5].equals(best[5])) { more = true; } }
        return [best, more];
    }

    //! Topics already done today and the hours a gym session or a ride fills, from the watch's own activities.
    function activities() as Array {
        var done = []; var hrs = [];
        try {
            var it = UserProfile.getUserActivityHistory(); var a = it.next(); var midnight = Time.today().value(); var n = 0;
            while (a != null && n < 60) {
                n++;
                if (a.startTime != null && a.duration != null) {
                    var t = a.startTime.value();
                    if (t < 1100000000) { t += 631065600; }   // some firmware counts from 1989-12-31
                    if (t >= midnight) {
                        var run = a.type == 1; var gym = a.type == 10 || a.type == 4;
                        if (run) { done.add("run"); }
                        if (gym) { done.add("gym"); }
                        if (gym || a.type == 2) { for (var h = (t - midnight) / 3600; h <= (t + a.duration.value() - midnight) / 3600 && h < 24; h++) { hrs.add(h); } }
                    }
                }
                a = it.next();
            }
        } catch (e) { }
        return [done, hrs];
    }

    function sky() as Array {
        var out = [null, null];
        try {
            var c = Weather.getCurrentConditions(); var h = System.getClockTime().hour; var night = h < 6 || h >= 19;
            if (c != null) {
                if (c.temperature != null) {
                    var t = c.temperature; if (System.getDeviceSettings().temperatureUnits == System.UNIT_STATUTE) { t = t * 9 / 5.0 + 32; }
                    out[1] = Toybox.Math.round(t).toNumber() + "°";
                }
                var w = c.condition;
                if (w == null || [0, 1, 22, 23, 40].indexOf(w) >= 0) { out[0] = night ? 0 : 1; }
                else { out[0] = [3, 6, 10, 11, 12, 14, 15, 24, 25, 26, 27, 28, 31, 45, 49].indexOf(w) >= 0 ? 3 : 2; }
            } else { out[0] = night ? 0 : 1; }
        } catch (e) { out[0] = 1; }
        return out;
    }

    (:real) function now() as Dictionary {
        Moves.track();
        var c = System.getClockTime(); var t = Time.Gregorian.info(Time.now(), Time.FORMAT_SHORT); var min = c.hour * 60 + c.min;
        var info = ActivityMonitor.getInfo(); var st = info.steps == null ? 0 : info.steps; var sys = System.getSystemStats();
        var f = Application.Storage.getValue("f"); if (f == null || f["d"] != Moves.day()) { f = null; }   // yesterday's numbers say nothing about today
        var goal = f != null && f["g"] != null ? f["g"] : info.stepGoal; if (goal == null || goal <= 0) { goal = 10000; }
        var sf = st * 1.0 / goal;
        // steps are the watch's own, so that ring is always live
        var rings = []; var src = f == null ? NONE : f["r"]; var at = f == null ? 1 : f["s"];
        for (var i = 0; i < src.size(); i++) { rings.add(i == at ? [(sf * 1000).toNumber(), src[i][1], src[i][2]] : src[i]); }
        var m = Application.Storage.getValue("t"); var act = activities();
        var from = f != null && f["w"] != null ? f["w"] : 6;
        var x = act[1]; if (f != null && f["x"] != null) { x = x.addAll(f["x"]); }
        var no = f != null && f["n"] != null ? f["n"] : [];
        var hours = m == null ? [] : Moves.hours(m["h"], from, min, x, no);
        // a sit starts at the earliest when you got up; hours on a flight, in the gym or on the bike aren't sitting
        var sit = null;
        if (m != null && min >= from * 60 && min < (from + Moves.HOURS) * 60 && no.indexOf(c.hour) < 0) {
            var q = m["q"]; if (q < from * 60) { q = from * 60; }
            for (var i = 0; i < x.size(); i++) { var e = (x[i] + 1) * 60; if (e > q) { q = e > min ? min : e; } }
            sit = min - q;
        }
        var p = pick(min, f != null && f["m"] != null ? f["m"] : [], act[0], sit, hours, from, f != null && f["q"] == 1, Moves.aim(from, no));
        var k = sky(); var cal = info.calories == null ? 0 : info.calories;
        return { "h" => pad(c.hour), "m" => pad(c.min), "s" => pad(c.sec), "min" => min, "day" => t.day, "wd" => t.day_of_week - 1, "steps" => st, "stepsF" => sf, "kcal" => cal, "kcalF" => cal / usual(),
            "bat" => sys.battery / 100.0, "days" => (sys has :batteryInDays && sys.batteryInDays != null) ? sys.batteryInDays.toNumber() + "d" : sys.battery.toNumber() + "%",
            "sky" => k[0], "temp" => k[1], "rings" => rings, "hours" => hours, "sit" => sit, "alert" => p[0], "more" => p[1] };
    }

    //! Your average calories of the last days: a full arc is a usual day.
    function usual() as Float {
        var l = ActivityMonitor.getHistory(); var n = 0; var s = 0.0;
        for (var i = 0; i < l.size(); i++) { if (l[i].calories != null && l[i].calories > 0) { s += l[i].calories; n++; } }
        return n == 0 ? 2500.0 : s / n;
    }

    // Made-up moments for the screenshots, a new one every 8 seconds
    (:sample) var t0 = null;
    (:sample) function now() as Dictionary {
        var ms = System.getTimer(); if (t0 == null) { t0 = ms; }
        var i = ((ms - t0) / 8000) % 4;
        var min = [8 * 60, 14 * 60 + 50, 20 * 60 + 15, 14 * 60 + 50][i]; var H = [7, 7, 7, 7][i];
        var st = [1210, 5480, 11300, 5480][i]; var F = [[0, 0, 0, 930, 0, 0], [0, 0, 0, 930, 300, 0], [1000, 0, 1000, 930, 800, 0], [0, 0, 0, 930, 300, 0]][i];
        var h = new [24]; for (var k = 0; k < 24; k++) { h[k] = [7, 8, 9, 11, 13, 16, 17, 18, 19].indexOf(k) >= 0 && k <= min / 60 ? 400 : 20; }
        var hours = Moves.hours(h, H, min, [], []); var sit = [5, 50, 15, 50][i];
        var l = [[0, 1440, 6, "Today: SubT 3×10", 0x8A93A6, "run"], [990, 1320, 2, "Gym closes 22:00", 0xFF5A52, "gym"]];
        var p = pick(min, l, i == 2 ? ["run"] : [], sit, hours, H, false, Moves.AIM); var r = [];
        for (var k = 0; k < 6; k++) { r.add(k == 1 ? [st / 10, NONE[1][1], NONE[1][2]] : (k == 5 ? [0, NONE[5][1], NONE[5][2], i == 2 ? 400 : 0] : [F[k], NONE[k][1], NONE[k][2]])); }
        return { "h" => pad(min / 60), "m" => pad(min % 60), "s" => "43", "min" => min, "day" => 12, "wd" => 2, "steps" => st, "stepsF" => st / 10000.0, "kcal" => [520, 1480, 2230, 1480][i], "kcalF" => [0.2, 0.55, 0.85, 0.55][i],
            "bat" => 0.7, "days" => "5d", "sky" => [1, 2, 0, 1][i], "temp" => "6°", "rings" => r, "hours" => hours, "sit" => sit, "alert" => p[0], "more" => p[1], "dim" => i == 3 };
    }
}
