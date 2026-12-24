// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.*
import android.database.MatrixCursor
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import helium314.keyboard.latin.utils.InputTypeUtils
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.Executors

private const val MIME = "image/gif"
private const val LIMIT = 8 * 1024 * 1024
private val worker = Executors.newSingleThreadExecutor()
private val namePattern = Regex("[a-f0-9]{64}\\.gif")
private fun Context.library() = File(noBackupFilesDir, "orbit-gifs")
private fun Context.notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
private fun Context.available() = getSystemService(UserManager::class.java)?.isUserUnlocked == true &&
    getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false

// No directory access, writes, or grants beyond the one selected file.
class OrbitGifProvider : ContentProvider() {
    override fun onCreate() = true
    private fun file(uri: Uri): File {
        val name = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        if (!namePattern.matches(name)) throw FileNotFoundException()
        return File(requireNotNull(context).library(), name)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = MIME
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val gif = file(uri)
        val fields = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            .filter { projection == null || it in projection }.toTypedArray()
        return MatrixCursor(fields).apply {
            if (gif.isFile) addRow(fields.map { if (it == OpenableColumns.SIZE) gif.length() else "reaction.gif" })
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

private fun decode(file: File) = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
    val size = info.size
    require(info.mimeType == MIME && size.width in 1..2048 && size.height in 1..2048)
    val factor = minOf(1f, 256f / maxOf(size.width, size.height))
    decoder.setTargetSize(maxOf(1, (size.width * factor).toInt()), maxOf(1, (size.height * factor).toInt()))
}

class GifImportActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!available()) return finish()
        if (state == null) {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = MIME
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
            try { startActivityForResult(pick, 1) }
            catch (_: ActivityNotFoundException) { notice("No file picker available"); finish() }
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (result != RESULT_OK || data == null) return finish()
        val clip = data.clipData
        val uris = if (clip == null) listOfNotNull(data.data)
            else List(minOf(clip.itemCount, 32)) { clip.getItemAt(it).uri }
        setContentView(TextView(this).apply { gravity = Gravity.CENTER; text = "Saving GIFs offline…" })
        worker.execute {
            val saved = uris.count { uri -> runCatching { save(uri) }.isSuccess }
            runOnUiThread {
                notice("$saved of ${uris.size} available offline • Open GIF again to browse")
                finish()
            }
        }
    }

    private fun save(uri: Uri) {
        require(uri.scheme == "content")
        val dir = library().apply { mkdirs() }
        val tmp = File.createTempFile("incoming", ".tmp", dir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(16384)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= LIMIT)
                        hash.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                }
            }
            decode(tmp)
            val dest = File(dir, hash.digest().joinToString("") { "%02x".format(it) } + ".gif")
            if (dest.exists()) return
            val files = requireNotNull(dir.listFiles())
            require(files.size <= 100 && files.sumOf { it.length() } <= 128L * 1024 * 1024)
            check(tmp.renameTo(dest))
        } finally { tmp.delete() }
    }
}

object OrbitGifs {
    fun picker(ime: LatinIME, token: IBinder): AlertDialog? {
        val editor = ime.currentInputEditorInfo ?: return null
        if (!ime.available() || InputTypeUtils.isPasswordInputType(editor.inputType) ||
            InputTypeUtils.isVisiblePasswordInputType(editor.inputType)) return null
        val accepts = EditorInfoCompat.getContentMimeTypes(editor).any { ClipDescription.compareMimeTypes(MIME, it) }
        val density = ime.resources.displayMetrics.density
        val grid = GridView(ime).apply {
            numColumns = 3
            setRecyclerListener { view ->
                ((view as? ImageView)?.drawable as? Animatable)?.stop()
                view.tag = null
            }
        }
        val dialog = AlertDialog.Builder(ime)
            .setTitle("Offline GIFs")
            .setMessage(if (accepts) "Tap to insert • Hold to remove" else "This field doesn’t accept GIFs. You can still manage your library.")
            .setView(grid)
            .setNegativeButton("Close", null)
            .setPositiveButton("Add GIFs") { _, _ ->
                ime.startActivity(Intent(ime, GifImportActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.create()
        dialog.window?.apply {
            attributes = attributes.apply {
                this.token = token
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        dialog.setOnShowListener {
            grid.layoutParams = grid.layoutParams.apply {
                height = minOf((240 * density).toInt(), ime.resources.displayMetrics.heightPixels / 3)
            }
            val files = ime.library().listFiles()?.filter { namePattern.matches(it.name) }
                ?.sortedByDescending { it.lastModified() }.orEmpty()
            if (files.isEmpty()) dialog.setMessage("Choose local GIFs to start your collection. Up to 8 MiB per GIF.")
            val items = files.toMutableList()
            grid.adapter = object : BaseAdapter() {
                override fun getCount() = items.size
                override fun getItem(position: Int) = items[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val file = items[position]
                    val tile = (convertView as? ImageView ?: ImageView(ime)).apply {
                        layoutParams = AbsListView.LayoutParams(-1, (100 * density).toInt())
                        contentDescription = "GIF ${position+1}"
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(6, 6, 6, 6)
                        (drawable as? Animatable)?.stop()
                        setImageDrawable(null)
                        tag = file
                        setOnLongClickListener {
                            if (file.delete()) {
                                items.remove(file)
                                notifyDataSetChanged()
                                ime.notice("Removed from Orbit")
                            }
                            true
                        }
                        setOnClickListener {
                            if (!accepts || ime.currentInputEditorInfo !== editor || !ime.available()) return@setOnClickListener
                            val connection = ime.currentInputConnection ?: return@setOnClickListener
                            val uri = Uri.Builder().scheme("content").authority(ime.packageName + ".orbitgifs").appendPath(file.name).build()
                            val content = InputContentInfoCompat(uri, ClipDescription("Reaction", arrayOf(MIME)), null)
                            val sent = runCatching { InputConnectionCompat.commitContent(connection, editor, content,
                                InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null) }.getOrDefault(false)
                            if (sent) dialog.dismiss() else ime.notice("This app declined the GIF")
                        }
                    }
                    worker.execute {
                        val image = runCatching { decode(file) }.getOrNull() ?: return@execute
                        ime.mainExecutor.execute {
                            if (dialog.isShowing && tile.tag == file && tile.isAttachedToWindow) {
                                tile.setImageDrawable(image)
                                (image as? Animatable)?.start()
                            }
                        }
                    }
                    return tile
                }
            }
        }
        return dialog
    }
}
