package com.kimicode.pocket

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.kimicode.pocket.databinding.ActivityPairingBinding
import com.kimicode.pocket.databinding.ActivityRemoteBinding
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var pairingStore: PairingStore
    private lateinit var taskNotifier: TaskNotifier
    private var pairingBinding: ActivityPairingBinding? = null
    private var remoteBinding: ActivityRemoteBinding? = null
    private var activeRemoteUrl: String? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var loginDialog: Dialog? = null
    private var loginWebView: WebView? = null
    private var isClosingLogin = false
    private var connectionFailed = false
    private var documentStartScripts = false
    private var qrDecodeDialog: AlertDialog? = null
    private var updateDialog: AlertDialog? = null
    private var pendingInstallFile: File? = null
    @Volatile private var downloadCancelled = false
    @Volatile private var updateCheckInFlight = false
    private val qrDecodeExecutor = Executors.newSingleThreadExecutor()
    private val updateExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val barcodeLauncher = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let(::confirmPairing)
    }

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let(::decodeQrFromGallery)
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                this,
                "未开启通知权限，任务完成时不会弹出手机通知",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairingStore = PairingStore(this)
        taskNotifier = TaskNotifier(this)
        taskNotifier.createChannel()
        WebView.setWebContentsDebuggingEnabled(false)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (loginDialog?.isShowing == true) {
                    completeLoginAndReturn()
                    return
                }
                val webView = remoteBinding?.remoteWebView
                if (webView?.canGoBack() == true) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        val savedUrl = pairingStore.getUrl()
        if (savedUrl != null) {
            showRemote(savedUrl)
        } else {
            showPairing()
        }
        requestNotificationPermission()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun checkForUpdates() {
        if (updateCheckInFlight) {
            Toast.makeText(this, "正在检查更新，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        updateCheckInFlight = true
        Toast.makeText(this, "正在检查 GitHub 最新版本…", Toast.LENGTH_SHORT).show()
        updateExecutor.execute {
            var failure: Exception? = null
            val release = try {
                ReleaseApi.fetchLatestRelease()
            } catch (error: Exception) {
                failure = error
                null
            }
            mainHandler.post {
                updateCheckInFlight = false
                if (isFinishing || isDestroyed) return@post
                if (release == null) {
                    showUpdateCheckError(failure)
                    return@post
                }
                val currentVersion = BuildConfig.VERSION_NAME.removeSuffix("-debug")
                if (ReleaseChecker.isNewer(currentVersion, release.version)) {
                    showUpdateDialog(release)
                } else {
                    updateDialog = AlertDialog.Builder(this)
                        .setTitle("当前已是最新版本")
                        .setMessage("当前版本 $currentVersion\nGitHub 最新版本 ${release.version}")
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }
    }

    private fun showUpdateCheckError(error: Exception?) {
        val reason = error?.message?.take(200).orEmpty().ifBlank {
            "没有找到可用的 Release 或 app-release.apk 附件"
        }
        updateDialog = AlertDialog.Builder(this)
            .setTitle("检查更新失败")
            .setMessage("请检查网络后重试。\n\n$reason")
            .setNegativeButton("取消", null)
            .setPositiveButton("重试") { _, _ -> checkForUpdates() }
            .show()
    }

    private fun showUpdateDialog(release: AppRelease) {
        if (updateDialog?.isShowing == true) return
        val notes = release.notes.trim().take(4000).ifBlank { "修复问题并改进使用体验。" }
        updateDialog = AlertDialog.Builder(this)
            .setTitle("发现新版本 ${release.version}")
            .setMessage("当前版本 ${BuildConfig.VERSION_NAME}\n\n$notes")
            .setNegativeButton("以后再说", null)
            .setPositiveButton("下载更新") { _, _ -> startUpdateDownload(release) }
            .show()
    }

    private fun startUpdateDownload(release: AppRelease) {
        downloadCancelled = false
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        val progressText = TextView(this).apply {
            text = "正在连接 GitHub…"
            textSize = 14f
            setPadding(0, 24, 0, 0)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(progress)
            addView(progressText)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("正在下载 ${release.version}")
            .setView(content)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ -> downloadCancelled = true }
            .show()
        updateDialog = dialog

        updateExecutor.execute {
            try {
                val apk = ReleaseApi.downloadApk(
                    release = release,
                    directory = File(cacheDir, "updates"),
                    isCancelled = { downloadCancelled },
                    onProgress = { downloaded, total ->
                        mainHandler.post {
                            if (!dialog.isShowing) return@post
                            if (total > 0) {
                                val percent = (downloaded * 100 / total).toInt().coerceIn(0, 100)
                                progress.isIndeterminate = false
                                progress.progress = percent
                                progressText.text = "$percent%  ·  ${formatBytes(downloaded)} / ${formatBytes(total)}"
                            } else {
                                progressText.text = "已下载 ${formatBytes(downloaded)}"
                            }
                        }
                    }
                )
                mainHandler.post {
                    dialog.dismiss()
                    if (!downloadCancelled && !isFinishing && !isDestroyed) {
                        installDownloadedApk(apk)
                    }
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dialog.dismiss()
                    if (!downloadCancelled && !isFinishing && !isDestroyed) {
                        showDownloadError(release, error)
                    }
                }
            }
        }
    }

    private fun showDownloadError(release: AppRelease, error: Exception) {
        val reason = error.message?.take(200).orEmpty()
        updateDialog = AlertDialog.Builder(this)
            .setTitle("更新下载失败")
            .setMessage("请检查网络后重试，也可以改用浏览器下载。\n\n$reason")
            .setNegativeButton("取消", null)
            .setNeutralButton("浏览器下载") { _, _ -> openExternal(Uri.parse(release.apkUrl)) }
            .setPositiveButton("重试") { _, _ -> startUpdateDownload(release) }
            .show()
    }

    private fun installDownloadedApk(apk: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = apk
            Toast.makeText(this, "请允许 KimiCode 安装应用，返回后继续更新", Toast.LENGTH_LONG).show()
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "请先在系统设置中允许安装未知应用", Toast.LENGTH_LONG).show()
            }
            return
        }
        pendingInstallFile = null
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "没有可用的安装器，请改用浏览器下载", Toast.LENGTH_LONG).show()
        }
    }

    private fun formatBytes(bytes: Long): String {
        return String.format(Locale.CHINA, "%.1f MB", bytes / 1024.0 / 1024.0)
    }

    override fun onResume() {
        super.onResume()
        remoteBinding?.remoteWebView?.onResume()
        loginWebView?.onResume()
        pendingInstallFile?.takeIf { packageManager.canRequestPackageInstalls() }?.let {
            installDownloadedApk(it)
        }
    }

    override fun onPause() {
        loginWebView?.onPause()
        remoteBinding?.remoteWebView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        qrDecodeDialog?.dismiss()
        qrDecodeDialog = null
        updateDialog?.dismiss()
        updateDialog = null
        qrDecodeExecutor.shutdownNow()
        updateExecutor.shutdownNow()
        destroyRemoteView()
        super.onDestroy()
    }

    private fun showPairing() {
        destroyRemoteView()
        activeRemoteUrl = null
        val binding = ActivityPairingBinding.inflate(layoutInflater)
        pairingBinding = binding
        setContentView(binding.root)
        binding.scanButton.setOnClickListener { startScan() }
        binding.galleryButton.setOnClickListener { startGalleryScan() }
        binding.pasteButton.setOnClickListener { showPasteDialog() }
    }

    private fun startScan() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(listOf("QR_CODE"))
            setPrompt("将桌面端二维码放入取景框")
            setBeepEnabled(false)
            setBarcodeImageEnabled(false)
            setOrientationLocked(true)
        }
        barcodeLauncher.launch(options)
    }

    private fun startGalleryScan() {
        val request = PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
            .build()
        galleryLauncher.launch(request)
    }

    private fun decodeQrFromGallery(uri: Uri) {
        if (qrDecodeDialog?.isShowing == true) return
        qrDecodeDialog = AlertDialog.Builder(this)
            .setTitle("正在识别二维码")
            .setMessage("正在读取所选图片，请稍候…")
            .setCancelable(false)
            .create()
            .also { it.show() }

        qrDecodeExecutor.execute {
            val result = try {
                GalleryQrDecoder.decode(contentResolver, uri)
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                qrDecodeDialog?.dismiss()
                qrDecodeDialog = null
                if (result.isNullOrBlank()) {
                    AlertDialog.Builder(this)
                        .setTitle("没有识别到二维码")
                        .setMessage("请选择清晰、完整且未被裁切的桌面端二维码图片，也可以改用相机扫描或粘贴配对链接。")
                        .setPositiveButton("知道了", null)
                        .show()
                } else {
                    confirmPairing(result)
                }
            }
        }
    }

    private fun showPasteDialog() {
        val input = EditText(this).apply {
            hint = "https://…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(false)
            minLines = 2
            maxLines = 4
        }
        val container = FrameLayout(this).apply {
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("粘贴配对链接")
            .setMessage("请粘贴 Kimi Code 桌面端生成的远程控制链接。")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("下一步") { _, _ -> confirmPairing(input.text.toString()) }
            .show()
    }

    private fun confirmPairing(rawUrl: String) {
        val url = PairingValidator.normalize(rawUrl)
        val host = PairingValidator.displayHost(rawUrl)
        if (url == null || host == null) {
            AlertDialog.Builder(this)
                .setTitle("无法识别配对信息")
                .setMessage("请扫描桌面端二维码，或输入完整的 HTTPS 远程控制链接。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("连接这台桌面端？")
            .setMessage("连接地址：$host\n\n请确认二维码或链接来自你的 Kimi Code Desktop。")
            .setNegativeButton("取消", null)
            .setPositiveButton("保存并连接") { _, _ ->
                pairingStore.saveUrl(url)
                showRemote(url)
            }
            .show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showRemote(url: String) {
        destroyRemoteView()
        pairingBinding = null
        activeRemoteUrl = url
        connectionFailed = false
        val binding = ActivityRemoteBinding.inflate(layoutInflater)
        remoteBinding = binding
        setContentView(binding.root)

        binding.retryButton.setOnClickListener { reloadRemote() }

        val webView = binding.remoteWebView
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            setSupportZoom(false)
            builtInZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        }
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        val notificationScriptsInstalled = TaskNotificationBridge.install(
            webView,
            TaskNotificationBridge(taskNotifier)
        )
        val settingsScriptsInstalled = SettingsUpdateBridge.install(
            webView,
            SettingsUpdateBridge {
                mainHandler.post { checkForUpdates() }
            }
        )
        documentStartScripts = notificationScriptsInstalled && settingsScriptsInstalled

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                if (uri.scheme.equals("https", ignoreCase = true)) return false
                if (uri.scheme.equals("http", ignoreCase = true)) {
                    Toast.makeText(this@MainActivity, "已拦截不安全的 HTTP 链接", Toast.LENGTH_SHORT).show()
                    return true
                }
                return openExternal(uri)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                connectionFailed = false
                binding.errorView.visibility = View.GONE
                binding.loadingProgress.visibility = View.VISIBLE
                if (!documentStartScripts) {
                    TaskNotificationBridge.inject(view)
                    SettingsUpdateBridge.inject(view)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                binding.loadingProgress.visibility = View.GONE
                TaskNotificationBridge.inject(view)
                SettingsUpdateBridge.inject(view)
                if (connectionFailed) return
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    showConnectionError("页面加载失败。请确认电脑端在线，然后重试。")
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                if (request.isForMainFrame && errorResponse.statusCode >= 400) {
                    showConnectionError("远程服务返回 ${errorResponse.statusCode}。请检查电脑端状态，或点「重新连接」重试。")
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                handler.cancel()
                showConnectionError("安全证书校验失败，已停止连接。请确认配对链接来自官方桌面端。")
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message
            ): Boolean {
                openLoginWindow(resultMsg)
                return true
            }

            override fun onCloseWindow(window: WebView) {
                completeLoginAndReturn()
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (newProgress >= 100) {
                    binding.loadingProgress.visibility = View.GONE
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    fileChooserLauncher.launch(fileChooserParams.createIntent())
                    true
                } catch (_: ActivityNotFoundException) {
                    filePathCallback = null
                    Toast.makeText(this@MainActivity, "没有可用的文件选择器", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }

        webView.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openLoginWindow(resultMsg: android.os.Message) {
        closeLoginWindow()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.WHITE)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(android.graphics.Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (60 * resources.displayMetrics.density).toInt()
            )
            val padding = (18 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
        }
        val title = TextView(this).apply {
            text = "登录 Kimi"
            textSize = 18f
            setTextColor(android.graphics.Color.rgb(23, 25, 31))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val doneButton = TextView(this).apply {
            text = "完成并返回"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(49, 87, 213))
            setPadding(24, 24, 0, 24)
            setOnClickListener { completeLoginAndReturn() }
        }
        topBar.addView(title)
        topBar.addView(doneButton)
        root.addView(topBar)

        val childWebView = WebView(this)
        childWebView.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        )
        childWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
            // 登录页依赖移动端 viewport；不开启时会按桌面宽度排版后被挤进手机屏幕。
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = false
            displayZoomControls = false
        }
        childWebView.setBackgroundColor(android.graphics.Color.WHITE)
        CookieManager.getInstance().setAcceptThirdPartyCookies(childWebView, true)
        childWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val scheme = request.url.scheme.orEmpty()
                if (scheme.equals("https", ignoreCase = true)) return false
                if (scheme.equals("http", ignoreCase = true)) {
                    Toast.makeText(this@MainActivity, "已拦截不安全的 HTTP 链接", Toast.LENGTH_SHORT).show()
                    return true
                }
                // 某些 OAuth 流程以自定义 scheme 作为完成信号。
                completeLoginAndReturn()
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                checkLoginCompletion(view)
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                handler.cancel()
                Toast.makeText(this@MainActivity, "登录页安全证书校验失败", Toast.LENGTH_SHORT).show()
            }
        }
        childWebView.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView) {
                completeLoginAndReturn()
            }
        }
        root.addView(childWebView)

        val dialog = Dialog(this, android.R.style.Theme_Material_Light_NoActionBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        loginDialog = dialog
        loginWebView = childWebView

        dialog.show()
        dialog.window?.apply {
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            statusBarColor = android.graphics.Color.WHITE
            navigationBarColor = android.graphics.Color.WHITE
            decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        // 弹窗是全屏的，标题栏与「完成并返回」会压到状态栏图标下面，这里按系统栏高度让出空间。
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // 等弹窗完成布局后再让页面开始加载，避免登录页按 0×0 尺寸排版。
        childWebView.post {
            if (loginWebView !== childWebView || !dialog.isShowing) return@post
            val transport = resultMsg.obj as WebView.WebViewTransport
            transport.webView = childWebView
            resultMsg.sendToTarget()
        }
    }

    private fun checkLoginCompletion(view: WebView) {
        view.evaluateJavascript(
            "(function(){return document.body ? document.body.innerText : '';})();"
        ) { text ->
            if (LoginFlow.isCompletionPageText(text)) {
                view.post { completeLoginAndReturn() }
            }
        }
    }

    private fun completeLoginAndReturn() {
        if (isClosingLogin) return
        CookieManager.getInstance().flush()
        closeLoginWindow()
        val binding = remoteBinding ?: return
        val url = activeRemoteUrl ?: return
        connectionFailed = false
        binding.errorView.visibility = View.GONE
        binding.loadingProgress.visibility = View.VISIBLE
        binding.remoteWebView.clearHistory()
        binding.remoteWebView.loadUrl(url)
    }

    private fun closeLoginWindow() {
        if (isClosingLogin) return
        isClosingLogin = true
        loginDialog?.setOnDismissListener(null)
        loginDialog?.dismiss()
        loginDialog = null
        loginWebView?.apply {
            stopLoading()
            webChromeClient = null
            webViewClient = WebViewClient()
            loadUrl("about:blank")
            removeAllViews()
            destroy()
        }
        loginWebView = null
        isClosingLogin = false
    }

    private fun openExternal(uri: Uri): Boolean {
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (_: ActivityNotFoundException) {
            true
        }
    }

    private fun reloadRemote() {
        val binding = remoteBinding ?: return
        val url = activeRemoteUrl ?: return
        connectionFailed = false
        binding.errorView.visibility = View.GONE
        binding.loadingProgress.visibility = View.VISIBLE
        if (binding.remoteWebView.url.isNullOrBlank()) {
            binding.remoteWebView.loadUrl(url)
        } else {
            binding.remoteWebView.reload()
        }
    }

    private fun showConnectionError(message: String) {
        val binding = remoteBinding ?: return
        connectionFailed = true
        binding.loadingProgress.visibility = View.GONE
        binding.errorMessage.text = message
        binding.errorView.visibility = View.VISIBLE
    }

    private fun destroyRemoteView() {
        closeLoginWindow()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        remoteBinding?.remoteWebView?.apply {
            stopLoading()
            removeJavascriptInterface("KimiNotifications")
            removeJavascriptInterface("KimiAndroidUpdate")
            webChromeClient = null
            webViewClient = WebViewClient()
            loadUrl("about:blank")
            clearHistory()
            removeAllViews()
            destroy()
        }
        remoteBinding = null
    }

}
