import Toybox.Application;
import Toybox.Background;
import Toybox.Communications;
import Toybox.Lang;
import Toybox.System;
import Toybox.WatchUi;

//! Keeps what the phone sent last. "g": the week's big rings, "s": the rings inside each, "t": today's rings, "m": the day's messages and "d" the day they are for.
(:background, :glance)
module Store {
    function take(data) as Void {
        if (!(data instanceof Dictionary) || data["g"] == null) { return; }
        Application.Storage.setValue("g", data["g"]);
        Application.Storage.setValue("s", data["s"]);
        var k = ["t", "m", "d"];
        for (var i = 0; i < k.size(); i++) { if (data[k[i]] != null) { Application.Storage.setValue(k[i], data[k[i]]); } else { Application.Storage.deleteValue(k[i]); } }
    }
}

(:background)
class GoalsApp extends Application.AppBase {
    function initialize() { AppBase.initialize(); }

    //! New numbers are taken in the background too, so the glance is up to date without opening the app.
    function onStart(state as Dictionary?) as Void {
        if (Background has :registerForPhoneAppMessageEvent) { Background.registerForPhoneAppMessageEvent(); }
    }

    function getInitialView() {
        var v = new RingsView();
        return [v, new RingsDelegate(v)];
    }

    // left out of the screenshot build, so the simulator starts in the app itself
    (:glance, :real)
    function getGlanceView() { return [new GoalsGlance()]; }

    function getServiceDelegate() { return [new GoalsService()]; }

    function onBackgroundData(data) as Void { WatchUi.requestUpdate(); }
}

(:background)
class GoalsService extends System.ServiceDelegate {
    function initialize() { ServiceDelegate.initialize(); }
    function onPhoneAppMessage(msg as Communications.PhoneAppMessage) as Void {
        Store.take(msg.data);
        Background.exit(true);
    }
}
