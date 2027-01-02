import Toybox.ActivityMonitor;
import Toybox.Application;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;

//! Hours with a walk and minutes sat in a row, counted on the watch from its own steps.
(:background)
module Moves {
    const WALK = 100;      // steps that make an hour count, and that end a sit
    const AIM = 12;
    const HOURS = 16;

    function day() as Number { var t = Time.Gregorian.info(Time.now(), Time.FORMAT_SHORT); return t.year * 10000 + t.month * 100 + t.day; }

    //! Adds the steps since the last look to their hour. Called by the face each minute it shows and in the background every 5 minutes.
    //! "h" steps per hour, "m" / "n" last look (minute, steps), "q" minute of the last walk, "a" / "s" start of the walk being watched for, "b" Garmin's own level.
    function track() as Void {
        var info = ActivityMonitor.getInfo(); var st = info.steps;
        if (st == null) { return; }
        var c = System.getClockTime(); var now = c.hour * 60 + c.min; var d = day();
        var lv = info.moveBarLevel; if (lv == null) { lv = 0; }
        var s = Application.Storage.getValue("t");
        if (s == null || s["d"] != d) {
            var h = new [24]; for (var i = 0; i < 24; i++) { h[i] = 0; }
            s = { "d" => d, "m" => now, "n" => st, "h" => h, "q" => now, "a" => now, "s" => st, "b" => lv };
            // just after midnight the day's few steps belong to this hour; started later, earlier hours aren't known
            if (now < 15) { h[0] = st; }
        } else {
            if (now == s["m"] && st == s["n"]) { return; }
            add(s["h"], s["m"], now, st - s["n"]);
            if (st - s["s"] >= WALK) { s["q"] = now; s["a"] = now; s["s"] = st; }
            else if (now - s["a"] > 10) { s["a"] = s["m"]; s["s"] = s["n"]; }
            // Garmin's alert is the judge when it speaks: cleared means you moved, a level means you sat at least that long
            if (s["b"] > 0 && lv == 0) { s["q"] = now; }
            if (lv > 0 && now - s["q"] < 60 + 15 * (lv - 1)) { s["q"] = now - 60 - 15 * (lv - 1); }
            s["m"] = now; s["n"] = st; s["b"] = lv;
        }
        Application.Storage.setValue("t", s);
    }

    //! Shares [n] steps over the hours from minute [a] to minute [b], by time.
    function add(h as Array, a as Number, b as Number, n as Number) as Void {
        if (n <= 0) { return; }
        if (b <= a || a / 60 == b / 60) { h[b / 60] += n; return; }
        var left = n;
        for (var k = a / 60; k < b / 60; k++) {
            var end = (k + 1) * 60; var from = k * 60 > a ? k * 60 : a;
            var p = n * (end - from) / (b - a); h[k] += p; left -= p;
        }
        h[b / 60] += left;
    }

    //! The goal: 12 of 16, and the same share when some hours aren't judged.
    function aim(from as Number, no as Array) as Number {
        var n = 0; for (var i = 0; i < no.size(); i++) { if (no[i] >= from && no[i] < from + HOURS) { n++; } }
        var a = (AIM * (HOURS - n) * 2 + HOURS) / (HOURS * 2); return a < 1 ? 1 : a;
    }

    //! One state per waking hour from [from] on: 1 walked, 0 missed, 2 now, 3 to come, 4 not judged. [x]: hours that count for another reason, [no]: hours left out.
    function hours(h as Array, from as Number, now as Number, x as Array, no as Array) as Array {
        var out = new [HOURS];
        for (var i = 0; i < HOURS; i++) {
            var k = from + i;
            if (k > 23) { out[i] = 3; }
            else if (k * 60 > now) { out[i] = 3; }
            else if (h[k] >= WALK || x.indexOf(k) >= 0) { out[i] = 1; }
            else if (no.indexOf(k) >= 0) { out[i] = 4; }
            else { out[i] = k == now / 60 ? 2 : 0; }
        }
        return out;
    }
}
