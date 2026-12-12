package com.dsh.plugin.runtimeweb

/** JS-скрипты и проверки origin для [WebIslandContainer]. */
internal object WebIslandScripts {
    const val TAG = "DshWebIsland"
    const val MAX_BRIDGE_MESSAGE_CHARS = 256 * 1024
    const val BRIDGE_INIT_MESSAGE = "__dsh_bridge_init__"

    /**
     * Минимальная обёртка в главном фрейме: принимает перенесённый `MessagePort` из
     * `WebView.postWebMessage(..., allowedOrigin)` и предоставляет совместимый `window.DshNativeBridge.postMessage`.
     */
    const val BRIDGE_SHIM = """
        (() => {
          if (window.__dshBridgeInstalled) return;
          window.__dshBridgeInstalled = true;
          let bridgePort = null;
          const queue = [];
          window.DshNativeBridge = {
            postMessage(msg) {
              const text = String(msg);
              if (bridgePort) {
                bridgePort.postMessage(text);
              } else if (queue.length < 32) {
                queue.push(text);
              }
            }
          };
          window.addEventListener('message', function onInit(ev) {
            if (ev.data === '__dsh_bridge_init__' && ev.ports && ev.ports.length > 0) {
              bridgePort = ev.ports[0];
              window.removeEventListener('message', onInit);
              while (queue.length > 0) {
                bridgePort.postMessage(queue.shift());
              }
            }
          });
        })();
    """

    /** Удалить `?token=` / `auth=` / `access_token=` из URL через `history.replaceState` и запретить Referer. */
    const val SCRUB_TOKEN_SCRIPT = """
        (() => {
          try {
            if (document.head && !document.querySelector('meta[name="referrer"]')) {
              const meta = document.createElement('meta');
              meta.name = 'referrer';
              meta.content = 'no-referrer';
              document.head.appendChild(meta);
            }
            const u = new URL(window.location.href);
            let changed = false;
            for (const key of ['token', 'auth', 'access_token']) {
              if (u.searchParams.has(key)) {
                u.searchParams.delete(key);
                changed = true;
              }
            }
            if (changed && window.history && typeof window.history.replaceState === 'function') {
              const clean = u.pathname + (u.search ? u.search : '') + (u.hash ? u.hash : '');
              window.history.replaceState(window.history.state, '', clean);
            }
          } catch (e) {}
        })();
    """

    internal val TOKEN_QUERY = Regex("""([?&](?:token|auth|access_token)=)[^&#\s]*""", RegexOption.IGNORE_CASE)

    /** Стереть значения `token=` и подобных параметров в URL и тексте: пропуск запуска в журнал не попадает. */
    fun redactToken(text: String?): String = text?.let { TOKEN_QUERY.replace(it, "$1***") }.orEmpty()

    /**
     * Проверить высоту вьюпорта: `height: 100vh` должна давать ненулевое значение.
     * Возвращает `ok` / `broken:<значение>`.
     */
    const val VIEWPORT_PROBE = """
        (() => {
          try {
            const probe = document.createElement('div')
            probe.style.cssText = 'position:absolute;top:0;left:0;width:1px;height:100vh;pointer-events:none'
            document.body.appendChild(probe)
            const height = probe.getBoundingClientRect().height
            probe.remove()
            return height > 0 ? 'ok' : ('broken:' + height)
          } catch (e) { return 'broken:error' }
        })()
    """

    /**
     * Прочитать текст ошибки со страницы запуска веб-клиента и отдать хосту.
     */
    const val BOOT_FAILURE_PROBE = """
        (() => {
          try {
            const el = document.querySelector('[class*="failed"], [class*="failedTitle"]')
            if (!el) return null
            const text = (el.textContent || '').replace(/\s+/g, ' ').trim()
            return text.length > 0 ? text.slice(0, 240) : null
          } catch (e) { return null }
        })()
    """
}

/**
 * Строгий origin (`scheme://host:port`), если [url] совпадает с разрешённым адресом и портом Host; иначе `null`.
 * Используется для проверки `targetOrigin` при `WebView.postWebMessage` и очистки `?token=`.
 */
internal fun allowedOriginFor(url: String?, allowedHost: String?, allowedPort: Int): String? {
    if (url.isNullOrBlank() || allowedHost.isNullOrBlank() || allowedPort !in 1..65535) return null
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
    if (uri.host != allowedHost || port != allowedPort) return null
    return "$scheme://$allowedHost:$allowedPort"
}

/**
 * Можно ли веб-части плагина загрузить [url]: только http(s) на адрес и порт Host; `data:` и `blob:` — локальные
 * данные страницы. Порт 0 (Host не запущен) не разрешает ничего.
 */
internal fun subresourceAllowed(url: String, allowedHost: String?, allowedPort: Int): Boolean {
    val lower = url.lowercase()
    if (lower.startsWith("data:") || lower.startsWith("blob:")) return true
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return false
    val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
    return allowedPort > 0 && uri.host != null && uri.host == allowedHost && port == allowedPort
}
