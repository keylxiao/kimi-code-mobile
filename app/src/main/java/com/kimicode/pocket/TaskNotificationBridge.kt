package com.kimicode.pocket

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

class TaskNotificationBridge(private val notifier: TaskNotifier) {
    @JavascriptInterface
    fun onNotification(title: String, body: String) {
        notifier.show(title, body)
    }

    companion object {
        val INJECTION_SCRIPT = """
            (function () {
              'use strict';
              try {
                if (window.__kimiNativeNotifications) return;
                window.__kimiNativeNotifications = true;
                function NativeNotification(title, options) {
                  var opts = options || {};
                  this.title = String(title == null ? '' : title);
                  this.body = String(opts.body == null ? '' : opts.body);
                  this.tag = String(opts.tag == null ? '' : opts.tag);
                  this.icon = String(opts.icon == null ? '' : opts.icon);
                  this.onclick = null;
                  this.onclose = null;
                  this.onerror = null;
                  this.close = function () {};
                  this.addEventListener = function () {};
                  this.removeEventListener = function () {};
                  this.dispatchEvent = function () { return false; };
                  try {
                    window.KimiNotifications.onNotification(this.title, this.body);
                  } catch (_) {}
                }
                Object.defineProperty(NativeNotification, 'permission', {
                  configurable: false,
                  get: function () { return 'granted'; }
                });
                NativeNotification.requestPermission = function (callback) {
                  if (typeof callback === 'function') {
                    try { callback('granted'); } catch (_) {}
                  }
                  return Promise.resolve('granted');
                };
                window.Notification = NativeNotification;
              } catch (_) {}
            })();
        """.trimIndent()

        fun install(webView: WebView, bridge: TaskNotificationBridge): Boolean {
            webView.addJavascriptInterface(bridge, "KimiNotifications")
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
