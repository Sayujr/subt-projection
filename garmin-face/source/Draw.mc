import Toybox.Graphics;
import Toybox.Lang;
import Toybox.Math;

//! The face was drawn on a 860 wide circle with its middle at 447, 452; everything inside the rings is a little smaller.
module Draw {
    var c as Float = 227.0;
    var k as Float = 0.417;
    var fix as Number = 0;

    function size(w as Number, shift as Number) as Void { c = w / 2.0; k = w / 860.0 * 0.79; fix = shift; }
    function x(v) { return c + (v - 447) * k + fix; }
    function y(v) { return c + (v - 452) * k + fix; }

    function mix(a as Number, b as Number, t) as Number {
        var r = ((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t;
        var g = ((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t;
        var l = (a & 255) + ((b & 255) - (a & 255)) * t;
        return (r.toNumber() << 16) | (g.toNumber() << 8) | l.toNumber();
    }
    function ink(dc as Graphics.Dc, col as Number) as Void { dc.setColor(col, Graphics.COLOR_TRANSPARENT); }

    //! A filled shape from x, y, x, y …
    function poly(dc as Graphics.Dc, p as Array, col as Number) as Void {
        var l = new [p.size() / 2];
        for (var i = 0; i < l.size(); i++) { l[i] = [x(p[i * 2]), y(p[i * 2 + 1])]; }
        ink(dc, col); dc.fillPolygon(l);
    }
    function line(dc as Graphics.Dc, p as Array, w, col as Number) as Void {
        ink(dc, col); dc.setPenWidth(w);
        for (var i = 0; i + 3 < p.size(); i += 2) { dc.drawLine(x(p[i]), y(p[i + 1]), x(p[i + 2]), y(p[i + 3])); }
    }
    //! Words standing on the line [v].
    function text(dc as Graphics.Dc, u, v, font, t as String, col as Number, just) as Void {
        ink(dc, col); dc.drawText(x(u), y(v) - Graphics.getFontAscent(font), font, t, just);
    }
    //! A piece of a band between two radii, from angle [a] to [z] (degrees, 0 at the top).
    function seg(dc as Graphics.Dc, r0, r1, a, z, col as Number) as Void {
        var n = Math.ceil((z - a) / 6.0).toNumber(); if (n < 1) { n = 1; }
        var l = new [(n + 1) * 2];
        for (var i = 0; i <= n; i++) {
            var q = Math.toRadians(a + (z - a) * i / n); var s = Math.sin(q); var o = Math.cos(q);
            l[i] = [x(447 + r1 * s), y(452 - r1 * o)];
            l[l.size() - 1 - i] = [x(447 + r0 * s), y(452 - r0 * o)];
        }
        ink(dc, col); dc.fillPolygon(l);
    }
    //! Ten leaning blocks, [f] of them lit.
    function bar(dc as Graphics.Dc, u, v, w, h, lean, f, from as Number, to as Number, off as Number) as Void {
        for (var i = 0; i < 10; i++) {
            var a = u + i * w;
            poly(dc, [a + lean, v, a + lean + w - 5, v, a + w - 5, v + h, a, v + h], i < f * 10 - 0.01 ? mix(from, to, i / 9.0) : off);
        }
    }

    function dot(dc as Graphics.Dc, r, deg, size) as Void {
        var a = Math.toRadians(deg - 90); dc.fillCircle(c + fix + r * Math.cos(a), c + fix + r * Math.sin(a), size);
    }
    //! One goal ring. [q]: [thousandths, colour, colour, wrong way in thousandths]. [dim]: the always-on look, a thin line only where it is filled.
    function ring(dc as Graphics.Dc, r, w, q as Array, dim as Boolean) as Void {
        var f = q[0] / 1000.0; if (f > 1) { f = 1.0; }
        var a = q[1]; var b = q[2]; var m = c + fix;
        if (dim) { a = mix(0, a, 0.5); b = mix(0, b, 0.5); w = 1.5; }
        else if (q.size() > 3 && q[3] > 0) {
            var on = (q[3] * 72 / 1000.0).toNumber(); if (on < 1) { on = 1; }
            for (var i = 0; i < 72; i++) { ink(dc, i < on ? 0xFF4A46 : 0x5A4A20); dot(dc, r, 360 - (i + 0.5) * 5, i < on ? w * 0.34 : w * 0.18); }
            return;
        } else { dc.setPenWidth(w); ink(dc, mix(0, a, 0.5)); dc.drawCircle(m, m, r); }
        if (f <= 0) { return; }
        var to = 360 * f; var cap = Math.toDegrees(w / r);
        if (f < 1 && to > 360 - cap * 2) { to = 360 - cap * 2; }   // only a closed ring looks closed
        dc.setPenWidth(w);
        var n = Math.ceil(to / 12).toNumber();
        for (var i = 0; i < n; i++) {
            ink(dc, mix(a, b, (i + 0.5) / n));
            dc.drawArc(m, m, r, Graphics.ARC_CLOCKWISE, 90 - to * i / n + (i > 0 ? 0.6 : 0), 90 - to * (i + 1) / n);
        }
        if (!dim) { ink(dc, a); dot(dc, r, 0, w / 2); ink(dc, b); dot(dc, r, to, w / 2); }
    }
}
