package com.cinemamod.mcef.adblock;

import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLifeSpanHandlerAdapter;

/**
 * Cancela cualquier ventana emergente o pestaña nueva
 * (window.open, target="_blank", clics que abren otra pagina).
 *
 * Registro:  cefClient.addLifeSpanHandler(PopupBlocker.INSTANCE);
 */
public class PopupBlocker extends CefLifeSpanHandlerAdapter {

    public static final PopupBlocker INSTANCE = new PopupBlocker();

    private volatile boolean enabled = true;
    private volatile long blocked = 0;

    private PopupBlocker() {}

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getBlockedCount() { return blocked; }

    /** true = cancelar el popup. */
    @Override
    public boolean onBeforePopup(CefBrowser browser, CefFrame frame, String targetUrl, String targetFrameName) {
        if (!enabled) return false;
        blocked++;
        return true;
    }
}
