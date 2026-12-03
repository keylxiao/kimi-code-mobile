package com.kimicode.pocket

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

class SettingsUpdateBridge(private val onCheck: () -> Unit) {
    @JavascriptInterface
    fun checkNow() {
        onCheck()
    }

    companion object {
        val INJECTION_SCRIPT = """
            (function () {
              'use strict';
              try {
                if (window.__kimiAndroidUpdatePatch) return;
                window.__kimiAndroidUpdatePatch = true;
                function containsVersionText(value) {
                  var text = String(value || '').toLowerCase();
                  return text.indexOf('服务端版本') >= 0 || text.indexOf('server version') >= 0;
                }
                function isVersionLabel(value) {
                  var text = String(value || '').trim().toLowerCase();
                  return text.indexOf('服务端版本') === 0 || text.indexOf('server version') === 0;
                }
                function installButton() {
                  if (document.getElementById('kimi-android-update-row')) return;
                  var walker = document.createTreeWalker(
                    document.body,
                    NodeFilter.SHOW_TEXT,
                    null,
                    false
                  );
                  var node;
                  while ((node = walker.nextNode())) {
                    var text = node.nodeValue.trim();
                    if (!isVersionLabel(text)) continue;
                    var label = node.parentElement;
                    if (!label) return;
                    var row = label;
                    var candidate = label.parentElement;
                    var depth = 0;
                    while (candidate && depth < 3) {
                      var content = (candidate.textContent || '').replace(/\s+/g, ' ').trim();
                      if (content.length > text.length && content.length <= text.length + 100 &&
                          isVersionLabel(content)) {
                        row = candidate;
                        break;
                      }
                      candidate = candidate.parentElement;
                      depth++;
                    }
                    if (row.tagName === 'DT' && row.nextElementSibling &&
                        row.nextElementSibling.tagName === 'DD') {
                      row = row.nextElementSibling;
                    }
                    if (!row.parentNode) return;
                    var container = document.createElement('div');
                    container.id = 'kimi-android-update-row';
                    container.style.margin = '12px 0';
                    var button = document.createElement('button');
                    button.type = 'button';
                    button.textContent = '检查应用更新';
                    button.style.padding = '10px 16px';
                    button.style.border = '0';
                    button.style.borderRadius = '8px';
                    button.style.background = '#3157d5';
                    button.style.color = '#ffffff';
                    button.style.fontSize = '14px';
                    button.style.cursor = 'pointer';
                    button.addEventListener('click', function (event) {
                      event.preventDefault();
                      event.stopPropagation();
                      try { window.KimiAndroidUpdate.checkNow(); } catch (_) {}
                    });
                    container.appendChild(button);
                    row.parentNode.insertBefore(container, row.nextSibling);
                    return;
                  }
                }
                function start() {
                  installButton();
                  var observer = new MutationObserver(function (records) {
                    if (document.getElementById('kimi-android-update-row')) return;
                    for (var i = 0; i < records.length; i++) {
                      if (records[i].type === 'characterData' &&
                          containsVersionText(records[i].target.nodeValue)) {
                        installButton();
                        return;
                      }
                      var added = records[i].addedNodes;
                      for (var j = 0; j < added.length; j++) {
                        if (added[j].nodeType !== 1 && added[j].nodeType !== 3) continue;
                        if (containsVersionText(added[j].textContent || added[j].nodeValue)) {
                          installButton();
                          return;
                        }
                      }
                    }
                  });
                  observer.observe(document.body, {
                    childList: true,
                    subtree: true,
                    characterData: true
                  });
                }
                if (document.body) {
                  start();
                } else {
                  document.addEventListener('DOMContentLoaded', start, { once: true });
                }
              } catch (_) {}
            })();
        """.trimIndent()

        fun install(webView: WebView, bridge: SettingsUpdateBridge): Boolean {
            webView.addJavascriptInterface(bridge, "KimiAndroidUpdate")
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                return false
            }
            WebViewCompat.addDocumentStartJavaScript(webView, INJECTION_SCRIPT, setOf("*"))
            return true
        }

        fun inject(webView: WebView) {
            webView.evaluateJavascript(INJECTION_SCRIPT, null)
        }
    }
}
