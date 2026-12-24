package app.dezoomify.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var prefs: Prefs

    private lateinit var folderText: TextView
    private lateinit var folderStats: TextView
    private lateinit var urlField: EditText
    private lateinit var downloadButton: Button
    private lateinit var clearButton: Button
    private lateinit var statusCard: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusBar: ProgressBar
    private lateinit var historyText: TextView

    /** A link waiting for the user to pick a destination folder. */
    private var pendingUrl: String? = null

    private val listener: (DownloadState) -> Unit = { render(it) }
    private var lastFinished = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        CliEnvironment.caBundle(this)
        // Interrupted downloads keep their tiles for a few days so they can resume.
        thread { CliEnvironment.cleanCaches(this, 3L * 24 * 60 * 60 * 1000) }
        setContentView(buildUi())
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        DownloadBus.addListener(listener)
        render(DownloadBus.state)
        refreshFolder()
    }

    override fun onPause() {
        DownloadBus.removeListener(listener)
        super.onPause()
    }

    /** Android only lets the focused app read the clipboard, so look when focus arrives. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkClipboard()
    }

    private fun checkClipboard() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip ?: return
        if (clip.itemCount == 0) return
        val url = UrlUtils.extract(clip.getItemAt(0).coerceToText(this)?.toString()) ?: return
        if (url == prefs.lastClipUrl) return
        prefs.lastClipUrl = url
        urlField.setText(url)
        if (prefs.autoDownload) {
            toast("Link detectado, baixando…")
            startDownload(url)
        } else {
            toast("Link detectado. Toque em Baixar.")
        }
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val url = UrlUtils.extract(intent.getStringExtra(Intent.EXTRA_TEXT)) ?: return toast("Nenhum link encontrado")
        intent.action = null
        prefs.lastClipUrl = url
        urlField.setText(url)
        startDownload(url)
    }

    private fun startDownload(url: String) {
        if (prefs.treeUri == null) {
            pendingUrl = url
            toast("Primeiro escolha a pasta onde salvar")
            pickFolder()
            return
        }
        DownloadService.start(this, url)
    }

    // ---- folder -----------------------------------------------------------------------------

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        )
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_FOLDER)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FOLDER || resultCode != RESULT_OK) {
            pendingUrl = null
            return
        }
        val tree = data?.data ?: return
        contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        prefs.treeUri = tree
        refreshFolder()
        pendingUrl?.let { startDownload(it) }
        pendingUrl = null
    }

    private fun targetDir(): DocumentFile? = prefs.treeUri?.let { Storage.targetDir(this, it) }

    private fun refreshFolder() {
        val tree = prefs.treeUri
        if (tree == null) {
            folderText.text = "Nenhuma pasta escolhida"
            folderStats.text = "Toque em “Escolher pasta” para começar."
            clearButton.isEnabled = false
            return
        }
        folderText.text = Storage.describe(tree)
        folderStats.text = "Calculando…"
        thread {
            val dir = targetDir()
            val stats = dir?.let(Storage::stats)
            runOnUiThread {
                if (stats == null) {
                    folderStats.text = "Sem acesso à pasta. Escolha-a de novo."
                    clearButton.isEnabled = false
                } else {
                    folderStats.text =
                        if (stats.files == 0) "Pasta vazia" else "${stats.files} arquivo(s) · ${DownloadService.formatSize(stats.bytes)}"
                    clearButton.isEnabled = stats.files > 0
                }
            }
        }
    }

    private fun confirmClear() {
        if (DownloadBus.state.phase != Phase.IDLE) return toast("Espere o download terminar")
        thread {
            val dir = targetDir()
            val stats = dir?.let(Storage::stats)
            runOnUiThread {
                if (dir == null || stats == null) return@runOnUiThread toast("Sem acesso à pasta")
                AlertDialog.Builder(this)
                    .setTitle("Limpar pasta?")
                    .setMessage(
                        "Vai apagar ${stats.files} arquivo(s) (${DownloadService.formatSize(stats.bytes)}) de " +
                            "“${Storage.describe(prefs.treeUri!!)}” e também o cache temporário do app. " +
                            "Isso não pode ser desfeito."
                    )
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Apagar tudo") { _, _ -> clearNow(dir) }
                    .show()
            }
        }
    }

    private fun clearNow(dir: DocumentFile) {
        clearButton.isEnabled = false
        thread {
            val failed = Storage.clear(dir)
            CliEnvironment.cleanCaches(this, 0)
            runOnUiThread {
                toast(if (failed == 0) "Pasta limpa" else "$failed item(ns) não puderam ser apagados")
                refreshFolder()
            }
        }
    }

    // ---- rendering --------------------------------------------------------------------------

    private fun render(state: DownloadState) {
        val busy = state.phase != Phase.IDLE
        statusCard.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) {
            val queued = if (state.queued > 0) "  (+${state.queued} na fila)" else ""
            val percent = if (state.percent >= 0) " · ${state.percent}%" else ""
            statusText.text = "${state.message}$percent$queued\n${state.url.orEmpty()}"
            statusBar.isIndeterminate = state.percent < 0
            if (state.percent >= 0) statusBar.progress = state.percent
        }
        downloadButton.isEnabled = true
        historyText.text = state.history.joinToString("\n\n").ifEmpty { "Nada baixado ainda nesta sessão." }
        if (state.finished != lastFinished) {
            lastFinished = state.finished
            refreshFolder()
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ---- views ------------------------------------------------------------------------------

    private fun dp(value: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun label(text: String, size: Float = 14f, bold: Boolean = false, color: Int = INK) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun card(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(16))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.parseColor("#E2D6C8"))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(12) }
        children.forEach { addView(it) }
    }

    private fun button(text: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            setTextColor(if (primary || danger) Color.WHITE else ACCENT)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                when {
                    danger -> setColor(Color.parseColor("#B3261E"))
                    primary -> setColor(ACCENT)
                    else -> { setColor(Color.TRANSPARENT); setStroke(dp(1), ACCENT) }
                }
            }
            setOnClickListener { onClick() }
        }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }
        root.addView(label("Dezoomify", 26f, bold = true, color = ACCENT))
        root.addView(label("Copie o link de uma imagem com zoom e abra o app: ele baixa e comprime sozinho.", 14f).apply {
            setPadding(0, dp(4), 0, dp(16))
        })

        // Folder
        folderText = label("", 16f, bold = true)
        folderStats = label("", 13f, color = Color.GRAY)
        val clear = button("Limpar pasta", danger = true) { confirmClear() }.also { clearButton = it }
        root.addView(
            card(
                label("PASTA DE DESTINO", 11f, bold = true, color = Color.GRAY),
                folderText, folderStats,
                row(button("Escolher pasta") { pickFolder() }, clear),
            )
        )

        // Link
        urlField = EditText(this).apply {
            hint = "https://…"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        downloadButton = button("Baixar", primary = true) {
            val url = UrlUtils.extract(urlField.text.toString())
            if (url == null) toast("Cole um link válido (https://…)") else {
                prefs.lastClipUrl = url
                startDownload(url)
            }
        }
        val paste = button("Colar") {
            val text = getSystemService(ClipboardManager::class.java).primaryClip
                ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            urlField.setText(UrlUtils.extract(text) ?: text.orEmpty())
        }
        root.addView(
            card(label("LINK DA IMAGEM", 11f, bold = true, color = Color.GRAY), urlField, row(paste, downloadButton))
        )

        // Progress
        statusText = label("", 14f)
        statusBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        statusCard = card(statusText, statusBar, button("Cancelar") { DownloadService.cancel(this) }).apply {
            visibility = View.GONE
        }
        root.addView(statusCard)

        // Quality
        val group = RadioGroup(this)
        Quality.values().forEach { quality ->
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = "${quality.label}\n${quality.hint}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                isChecked = quality == prefs.quality
                setOnClickListener { prefs.quality = quality }
            })
        }
        val resolutionGroup = RadioGroup(this)
        Resolution.values().forEach { resolution ->
            resolutionGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = resolution.label
                isChecked = resolution == prefs.resolution
                setOnClickListener { prefs.resolution = resolution }
            })
        }
        val auto = Switch(this).apply {
            text = "Baixar sozinho ao abrir o app com um link copiado"
            isChecked = prefs.autoDownload
            setOnCheckedChangeListener { _, checked -> prefs.autoDownload = checked }
        }
        root.addView(card(label("QUALIDADE / COMPRESSÃO", 11f, bold = true, color = Color.GRAY), group))
        root.addView(
            card(
                label("RESOLUÇÃO MÁXIMA", 11f, bold = true, color = Color.GRAY),
                resolutionGroup,
                label(
                    "A memória do app fica abaixo de 1 GB em qualquer tamanho. Imagens gigantes usam o armazenamento " +
                        "do celular como área de trabalho (cerca de 4 bytes por pixel) e demoram mais; " +
                        "um limite menor deixa tudo mais rápido e leve.",
                    12f, color = Color.GRAY,
                ),
            )
        )
        root.addView(card(auto))

        historyText = label("", 13f)
        root.addView(card(label("HISTÓRICO", 11f, bold = true, color = Color.GRAY), historyText))

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F6F1EA"))
            isFillViewport = true
            addView(root)
        }
    }

    private fun row(vararg buttons: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, 0)
        buttons.forEachIndexed { index, button ->
            addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
    }

    companion object {
        private const val REQUEST_FOLDER = 42
        private val ACCENT = Color.parseColor("#8A4B2A")
        private val INK = Color.parseColor("#2B2118")
    }
}
