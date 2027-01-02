import Toybox.Application;
import Toybox.Background;
import Toybox.Communications;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.WatchUi;

//! What the phone sent last: "d" the day it is for (yyyymmdd), "r" rings, "m" the day's messages with their times, and a few day facts.
(:background)
module Phone {
    function take(data) as Void {
        if (!(data instanceof Dictionary) || data["r"] == null) { return; }
        Application.Storage.setValue("f", data);
    }
}

(:background)
class FaceApp extends Application.AppBase {
    function initialize() { AppBase.initialize(); }

    function getInitialView() {
        // new numbers from the phone, and the steps every 5 minutes, so the hours count while the screen is off
        if (Background has :registerForPhoneAppMessageEvent) {
            try { Background.registerForPhoneAppMessageEvent(); } catch (e) { System.println("phone messages not available: " + e.getErrorMessage()); }
        }
        try { Background.registerForTemporalEvent(new Time.Duration(5 * 60)); } catch (e) { System.println("background not available: " + e.getErrorMessage()); }
        return [new FaceView()];
    }

    function getServiceDelegate() { return [new FaceService()]; }

    function onBackgroundData(data) as Void { WatchUi.requestUpdate(); }
}

(:background)
class FaceService extends System.ServiceDelegate {
    function initialize() { ServiceDelegate.initialize(); }
    function onPhoneAppMessage(msg as Communications.PhoneAppMessage) as Void {
        Phone.take(msg.data);
        Background.exit(true);
    }
    function onTemporalEvent() as Void {
        Moves.track();
        Background.exit(true);
    }
}
