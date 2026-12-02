package com.cinemamod.mcef.adblock;

import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.handler.CefResourceRequestHandler;
import org.cef.handler.CefResourceRequestHandlerAdapter;
import org.cef.misc.BoolRef;
import org.cef.network.CefRequest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AdBlock integrado para MCEF (1.20.1 Forge).
 *
 * - Bloquea peticiones por dominio (con subdominios) y por fragmentos de URL.
 * - Carga listas extra desde  config/mcef/adblock/hosts.txt  (formato hosts, dominio plano o ||dominio^).
 * - Oculta banners comunes con CSS inyectado (injectCosmetic).
 *
 * Uso:
 *   AdBlocker.INSTANCE.load(FMLPaths.CONFIGDIR.get().resolve("mcef"));   // al iniciar el mod
 *   cefClient.addRequestHandler(AdBlocker.INSTANCE);                     // donde se crea el CefClient
 *   AdBlocker.INSTANCE.injectCosmetic(browser);                          // en onLoadEnd (opcional)
 */
public class AdBlocker extends CefRequestHandlerAdapter {

    public static final AdBlocker INSTANCE = new AdBlocker();

    private static final String[] DEFAULT_DOMAINS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
            "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com", "criteo.net",
            "pubmatic.com", "rubiconproject.com", "openx.net", "casalemedia.com", "advertising.com",
            "amazon-adsystem.com", "moatads.com", "scorecardresearch.com", "popads.net", "popcash.net",
            "propellerads.com", "exoclick.com", "adsterra.com", "mgid.com", "revcontent.com",
            "smartadserver.com", "33across.com", "bidswitch.net", "contextweb.com", "yieldmo.com",
            "teads.tv", "zedo.com", "adform.net", "serving-sys.com", "adcolony.com", "ad.gt",
            "onetag-sys.com", "sharethrough.com", "media.net", "lijit.com", "sovrn.com"
    };

    private static final String[] URL_PATTERNS = {
            "/pagead/", "/adserver/", "/banner_ads/", "/doubleclick/", "/adframe.", "/ads/show"
    };

    private static final String COSMETIC_CSS =
            "ins.adsbygoogle,[id^='google_ads'],[id^='div-gpt-ad'],[class*='ad-banner'],"
            + "[class*='adsbox'],[class*='advert'],iframe[src*='doubleclick'],"
            + "iframe[src*='googlesyndication'],a[href*='doubleclick.net']"
            + "{display:none!important;visibility:hidden!important}";

    private final Set<String> domains = ConcurrentHashMap.newKeySet();
    private final List<String> patterns = new CopyOnWriteArrayList<>();
    private final AtomicLong blockedCount = new AtomicLong();
    private volatile boolean enabled = true;
    private volatile boolean cosmetic = true;

    private final CefResourceRequestHandler resourceHandler = new CefResourceRequestHandlerAdapter() {
        @Override
        public boolean onBeforeResourceLoad(CefBrowser browser, CefFrame frame, CefRequest request) {
            if (shouldBlock(request)) {
                blockedCount.incrementAndGet();
                return true; // true = cancelar la petición
            }
            return false;
        }
    };

    private AdBlocker() {
        for (String d : DEFAULT_DOMAINS) domains.add(d);
        for (String p : URL_PATTERNS) patterns.add(p);
    }

    // ---------------------------------------------------------------- API pública

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isEnabled() { return enabled; }
    public void setCosmetic(boolean cosmetic) { this.cosmetic = cosmetic; }
    public long getBlockedCount() { return blockedCount.get(); }

    /** Carga (y crea si no existe) config/mcef/adblock/hosts.txt. */
    public void load(Path mcefConfigDir) {
        Path dir = mcefConfigDir.resolve("adblock");
        Path file = dir.resolve("hosts.txt");
        try {
            Files.createDirectories(dir);
            if (!Files.exists(file)) {
                String header = "# Lista de bloqueo de MCEF AdBlock\n"
                        + "# Una entrada por linea: dominio, '0.0.0.0 dominio' o '||dominio^'\n"
                        + "# Las lineas que empiezan con # son comentarios.\n";
                Files.writeString(file, header, StandardCharsets.UTF_8);
            }
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                parseLine(line);
            }
        } catch (IOException e) {
            System.err.println("[MCEF-AdBlock] No se pudo leer la lista: " + e.getMessage());
        }
    }

    /** Inyecta CSS para ocultar banners que no se pudieron bloquear por red. */
    public void injectCosmetic(CefBrowser browser) {
        if (!enabled || !cosmetic || browser == null) return;
        String js = "(function(){try{var s=document.createElement('style');"
                + "s.setAttribute('data-mcef-adblock','1');"
                + "s.textContent=\"" + COSMETIC_CSS.replace("\"", "\\\"") + "\";"
                + "(document.head||document.documentElement).appendChild(s);}catch(e){}})();";
        browser.executeJavaScript(js, browser.getURL(), 0);
    }

    // ---------------------------------------------------------------- JCEF

    @Override
    public CefResourceRequestHandler getResourceRequestHandler(CefBrowser browser, CefFrame frame,
                                                               CefRequest request, boolean isNavigation,
                                                               boolean isDownload, String requestInitiator,
                                                               BoolRef disableDefaultHandling) {
        return enabled ? resourceHandler : null;
    }

    /** Ctrl+clic / clic central / abrir en otra pestaña: se cancela. */
    @Override
    public boolean onOpenURLFromTab(CefBrowser browser, CefFrame frame, String targetUrl, boolean userGesture) {
        return enabled;
    }

    // ---------------------------------------------------------------- lógica

    private boolean shouldBlock(CefRequest request) {
        if (!enabled) return false;

        // Nunca bloquear la pagina principal ni navegaciones del usuario.
        CefRequest.ResourceType type = request.getResourceType();
        if (type == CefRequest.ResourceType.RT_MAIN_FRAME) return false;

        String url = request.getURL();
        if (url == null) return false;
        String lower = url.toLowerCase();
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) return false; // mod://, data:, etc.

        String host;
        try {
            host = new URI(url).getHost();
        } catch (Exception e) {
            return false;
        }
        if (host != null && matchesDomain(host.toLowerCase())) return true;

        for (String p : patterns) {
            if (lower.contains(p)) return true;
        }
        return false;
    }

    /** a.b.c.com -> prueba a.b.c.com, b.c.com y c.com. */
    private boolean matchesDomain(String host) {
        String h = host;
        while (true) {
            if (domains.contains(h)) return true;
            int dot = h.indexOf('.');
            if (dot < 0 || h.indexOf('.', dot + 1) < 0 && dot == h.lastIndexOf('.')) {
                return domains.contains(h);
            }
            h = h.substring(dot + 1);
            if (h.indexOf('.') < 0) return false; // no probar solo el TLD
        }
    }

    private void parseLine(String raw) {
        String line = raw.trim();
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) return;

        if (line.startsWith("||")) {                       // ||dominio^
            line = line.substring(2);
            int end = line.indexOf('^');
            if (end >= 0) line = line.substring(0, end);
        } else {                                           // "0.0.0.0 dominio" o "dominio"
            String[] parts = line.split("\\s+");
            line = parts[parts.length - 1];
            if (parts.length == 2 && (parts[0].equals("0.0.0.0") || parts[0].equals("127.0.0.1"))) {
                line = parts[1];
            }
        }
        line = line.toLowerCase();
        if (line.equals("localhost") || line.indexOf('.') < 0 || line.contains("/")) return;
        domains.add(line);
    }
}
